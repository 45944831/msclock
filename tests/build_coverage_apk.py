#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""构建 JaCoCo offline 插桩 APK（仅测试用，不交付、不入库产物）。

流程：aapt2 link（注入 CoverageDumpReceiver）→ javac → JaCoCo instrument
→ 合入 JaCoCo runtime classes → d8 → zipalign → apksigner。
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SDK = os.environ.get("ANDROID_SDK", "/d/SDK")
BT = os.path.join(SDK, "build-tools", "34.0.0")
PLATFORM = os.path.join(SDK, "platforms", "android-34", "android.jar")
JACOCO = os.path.join(os.environ.get("TEMP", "/tmp"), "msclock-cov")
AGENT_JAR = os.path.join(JACOCO, "jacocoagent.jar")
CLI_JAR = os.path.join(JACOCO, "jacococli.jar")
OUT_APK = os.path.join(os.path.dirname(ROOT), "msclock-coverage.apk")


def native(p):
    m = re.match(r"^/([a-zA-Z])/(.*)$", p)
    return m.group(1).upper() + ":/" + m.group(2) if m else p


def run(cmd, **kw):
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=kw.pop("timeout", 180), **kw)
    if p.returncode != 0:
        raise RuntimeError("%s failed: %s" % (cmd[0], (p.stdout + p.stderr)[-600:]))
    return p


def build(workdir):
    exe = ".exe" if os.path.exists(native(os.path.join(BT, "aapt2.exe"))) else ""
    aapt2 = native(os.path.join(BT, "aapt2" + exe))
    zipalign = native(os.path.join(BT, "zipalign" + exe))
    java = os.environ.get("JAVA_HOME")
    javac = native(os.path.join(java, "bin", "javac")) if java else "javac"
    java_bin = native(os.path.join(java, "bin", "java")) if java else "java"

    gen = os.path.join(workdir, "gen")
    classes = os.path.join(workdir, "classes")
    instrumented = os.path.join(workdir, "instrumented")
    dexdir = os.path.join(workdir, "dex")
    for d in (gen, classes, instrumented, dexdir):
        os.makedirs(d, exist_ok=True)

    # 注入 receiver 声明
    manifest = os.path.join(workdir, "AndroidManifest.xml")
    with open(os.path.join(ROOT, "AndroidManifest.xml"), encoding="utf-8") as f:
        content = f.read()
    inject = ('<receiver android:name=".CoverageDumpReceiver" android:exported="true" '
              'android:permission="android.permission.DUMP">'
              '<intent-filter><action android:name="com.wb.msclock.action.COVERAGE_DUMP"/>'
              '</intent-filter></receiver>')
    content = re.sub(r"<application(\s)",
                     r'<application android:name=".CoverageApp"\1', content, count=1)
    content = content.replace("</application>", inject + "</application>")
    with open(manifest, "w", encoding="utf-8") as f:
        f.write(content)

    run([aapt2, "compile", "--dir", os.path.join(ROOT, "res"),
         "-o", os.path.join(workdir, "res.zip")])
    run([aapt2, "link", "-o", os.path.join(workdir, "base.apk"),
         "-I", native(PLATFORM), "--manifest", manifest, "--java", gen,
         "--min-sdk-version", "26", "--target-sdk-version", "33",
         "--version-code", "5", "--version-name", "1.5-coverage",
         os.path.join(workdir, "res.zip")])

    sources = []
    for root, _, files in os.walk(os.path.join(ROOT, "src")):
        sources += [os.path.join(root, f) for f in files if f.endswith(".java")]
    for root, _, files in os.walk(gen):
        sources += [os.path.join(root, f) for f in files if f.endswith(".java")]
    sources.append(os.path.join(HERE, "android", "CoverageDumpReceiver.java"))
    sources.append(os.path.join(HERE, "android", "CoverageApp.java"))
    run([javac, "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-classpath", native(PLATFORM), "-d", classes] + sources)

    # 测试辅助类不能插桩：CoverageApp 加载即触发 $jacocoInit()，会在它设置
    # destfile 系统属性之前用默认 /jacoco.exec 初始化 Agent（Android 根目录只读）
    noinstr = os.path.join(workdir, "noinstr")
    os.makedirs(noinstr, exist_ok=True)
    for name in ("CoverageApp.class", "CoverageDumpReceiver.class"):
        src = os.path.join(classes, "com", "wb", "msclock", name)
        dst = os.path.join(noinstr, "com", "wb", "msclock", name)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        if os.path.exists(src):
            shutil.move(src, dst)

    # JaCoCo offline instrument
    run([java_bin, "-jar", native(CLI_JAR), "instrument", classes,
         "--dest", instrumented, "--quiet"])
    for root, _, files in os.walk(noinstr):
        for f in files:
            if f.endswith(".class"):
                src = os.path.join(root, f)
                dst = os.path.join(instrumented, os.path.relpath(src, noinstr))
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                shutil.copy2(src, dst)
    # 合入 JaCoCo runtime（反射依赖 internal 包名）
    with zipfile.ZipFile(native(AGENT_JAR)) as z:
        for name in z.namelist():
            # IAgent 接口在 org/jacoco/agent/rt/ 下（不在 internal_* 子包），漏掉会导致
            # Agent 类定义被 D8 丢弃，运行时 Offline.getRuntimeData 抛 ClassNotFoundException
            if name.startswith("org/jacoco/agent/rt/") and name.endswith(".class"):
                dst = os.path.join(instrumented, name.replace("/", os.sep))
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                with open(dst, "wb") as f:
                    f.write(z.read(name))

    classfiles = []
    for root, _, files in os.walk(instrumented):
        classfiles += [os.path.join(root, f) for f in files if f.endswith(".class")]
    run([java_bin, "-cp", native(os.path.join(BT, "lib", "d8.jar")),
         "com.android.tools.r8.D8", "--lib", native(PLATFORM),
         "--min-api", "26", "--output", dexdir] + classfiles)

    apk = os.path.join(workdir, "unsigned.apk")
    shutil.copy2(os.path.join(workdir, "base.apk"), apk)
    with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(apk + ".tmp", "w", zipfile.ZIP_DEFLATED) as zout:
        for it in zin.infolist():
            zout.writestr(it, zin.read(it.filename))
        zout.write(os.path.join(dexdir, "classes.dex"), "classes.dex")
    os.replace(apk + ".tmp", apk)
    run([zipalign, "-f", "4", apk, os.path.join(workdir, "aligned.apk")])
    run([java_bin, "-jar", native(os.path.join(BT, "lib", "apksigner.jar")), "sign",
         "--ks", native(os.path.join(ROOT, "debug.keystore")), "--ks-key-alias", "clock",
         "--ks-pass", "pass:android", "--key-pass", "pass:android",
         "--out", OUT_APK, os.path.join(workdir, "aligned.apk")])
    run([java_bin, "-jar", native(os.path.join(BT, "lib", "apksigner.jar")),
         "verify", OUT_APK])
    print("插桩 APK: %s (%d bytes)" % (OUT_APK, os.path.getsize(OUT_APK)))
    return OUT_APK


def main():
    if not os.path.exists(native(AGENT_JAR)) or not os.path.exists(native(CLI_JAR)):
        print("缺少 JaCoCo 工具，请先下载到 %s" % JACOCO, file=sys.stderr)
        return 2
    tmp = tempfile.mkdtemp(prefix="msclock-covapk-")
    try:
        build(tmp)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
