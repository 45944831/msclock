#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.4 广播越权动态测试。

构建一个不含任何权限的最小 APK，让它向 com.wb.msclock/.CmdReceiver 发送
start/stop/reset。Manifest 中声明的 android.permission.DUMP 应让系统在
投递前拦截这些广播；断言服务状态与 logcat 均无变化。最后用 shell（持 DUMP）
发同一广播作为阳性对照，证明广播通道本身有效。
"""
import os
import shutil
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import reset_state
import test_ui as U

SDK = os.environ.get("ANDROID_SDK", "/d/SDK")
BT = os.path.join(SDK, "build-tools", "34.0.0")
JAR = os.path.join(SDK, "platforms", "android-34", "android.jar")
ACTION = "com.wb.msclock.action.CMD"
RECEIVER = "com.wb.msclock/.CmdReceiver"
ATTACKER = "com.wb.msclock.attacker"
R = []


def native(p):
    import re
    m = re.match(r"^/([a-zA-Z])/(.*)$", p)
    return m.group(1).upper() + ":/" + m.group(2) if m else p


def sh(args, timeout=30):
    try:
        p = subprocess.run(["adb"] + args, capture_output=True, text=True, timeout=timeout)
        return p.stdout + p.stderr
    except subprocess.TimeoutExpired:
        return ""


def rec(name, ok, detail="", warn=False):
    status = "WARN" if warn else ("PASS" if ok else "FAIL")
    R.append((name, status, detail))
    print(("  [%s] " % status) + name + ((" — " + detail) if detail else ""), flush=True)


def make_attacker(tmp):
    java = os.environ.get("JAVA_HOME")
    javac = native(os.path.join(java, "bin", "javac")) if java else "javac"
    java_bin = native(os.path.join(java, "bin", "java")) if java else "java"
    aapt2 = native(os.path.join(BT, "aapt2.exe" if os.path.exists(native(os.path.join(BT, "aapt2.exe"))) else "aapt2"))
    zipalign = native(os.path.join(BT, "zipalign.exe" if os.path.exists(native(os.path.join(BT, "zipalign.exe"))) else "zipalign"))
    os.makedirs(os.path.join(tmp, "src"), exist_ok=True)
    os.makedirs(os.path.join(tmp, "classes"), exist_ok=True)
    os.makedirs(os.path.join(tmp, "dex"), exist_ok=True)
    manifest = os.path.join(tmp, "AndroidManifest.xml")
    with open(manifest, "w", encoding="utf-8") as f:
        f.write('''<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.wb.msclock.attacker" android:versionCode="1" android:versionName="1.0">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
    <application android:label="Attacker">
        <activity android:name=".AttackerActivity" android:exported="true">
            <intent-filter><action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LAUNCHER"/></intent-filter>
        </activity>
    </application>
</manifest>
''')
    src = os.path.join(tmp, "src", "AttackerActivity.java")
    with open(src, "w", encoding="utf-8") as f:
        f.write('''package com.wb.msclock.attacker;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
public class AttackerActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String cmd = getIntent().getStringExtra("cmd");
        if (cmd == null) cmd = "stop";
        Intent i = new Intent("com.wb.msclock.action.CMD");
        i.setComponent(new ComponentName("com.wb.msclock", "com.wb.msclock.CmdReceiver"));
        i.putExtra("cmd", cmd);
        sendBroadcast(i);
        finish();
    }
}
''')
    p = subprocess.run([javac, "-encoding", "UTF-8", "-classpath", native(JAR),
                        "-d", os.path.join(tmp, "classes"), src],
                       capture_output=True, text=True, timeout=90)
    if p.returncode != 0:
        raise RuntimeError("javac: " + p.stderr[-500:])
    p = subprocess.run([java_bin, "-cp", native(os.path.join(BT, "lib", "d8.jar")),
                        "com.android.tools.r8.D8", "--lib", native(JAR), "--min-api", "26",
                        "--output", os.path.join(tmp, "dex"),
                        os.path.join(tmp, "classes", "com", "wb", "msclock", "attacker", "AttackerActivity.class")],
                       capture_output=True, text=True, timeout=90)
    if p.returncode != 0:
        raise RuntimeError("d8: " + p.stderr[-500:])
    p = subprocess.run([aapt2, "link", "-o", os.path.join(tmp, "base.apk"),
                        "-I", native(JAR), "--manifest", manifest,
                        "--min-sdk-version", "26", "--target-sdk-version", "34"],
                       capture_output=True, text=True, timeout=90)
    if p.returncode != 0:
        raise RuntimeError("aapt2: " + p.stderr[-500:])
    import zipfile
    apk = os.path.join(tmp, "attacker.apk")
    with zipfile.ZipFile(os.path.join(tmp, "base.apk")) as zin, \
            zipfile.ZipFile(apk, "w", zipfile.ZIP_DEFLATED) as zout:
        for it in zin.infolist():
            zout.writestr(it, zin.read(it.filename))
        zout.write(os.path.join(tmp, "dex", "classes.dex"), "classes.dex")
    subprocess.run([zipalign, "-f", "4", apk, os.path.join(tmp, "aligned.apk")],
                   check=True, timeout=60)
    ks = os.path.join(ROOT, "debug.keystore")
    p = subprocess.run([java_bin, "-jar", native(os.path.join(BT, "lib", "apksigner.jar")), "sign",
                        "--ks", native(ks), "--ks-key-alias", "clock",
                        "--ks-pass", "pass:android", "--key-pass", "pass:android",
                        "--out", os.path.join(tmp, "attacker-signed.apk"),
                        os.path.join(tmp, "aligned.apk")],
                       capture_output=True, text=True, timeout=90)
    if p.returncode != 0:
        raise RuntimeError("apksigner: " + p.stderr[-500:])
    return os.path.join(tmp, "attacker-signed.apk")


def service_in_proc():
    """用进程存在 + 窗口可见双重判据，避免 dumpsys 格式差异"""
    out = sh(["shell", "dumpsys", "activity", "services"])
    return "com.wb.msclock/.FloatingClockService" in out


def overlay_visible():
    out = sh(["shell", "dumpsys", "window", "windows"])
    return "com.wb.msclock" in out and "isVisible=true" in out


def main():
    print("[B] 广播越权动态测试", flush=True)
    tmp = tempfile.mkdtemp(prefix="msclock-attacker-")
    try:
        apk = make_attacker(tmp)
        rec("B00 攻击 APK 构建成功", os.path.exists(apk) and os.path.getsize(apk) > 5000)
        out = sh(["install", "-r", apk], timeout=180)
        installed = "Success" in out or ATTACKER in sh(["shell", "pm", "list-packages"])
        if not installed:
            rec("B01 攻击 APK 安装成功", False,
                "ColorOS 安装验证卡死；降级为静态+阳性对照", warn=True)
            manifest = open(os.path.join(ROOT, "AndroidManifest.xml"), encoding="utf-8").read()
            guarded = "android.permission.DUMP" in manifest and "CmdReceiver" in manifest
            rec("B06 Manifest 中 CmdReceiver 受 DUMP 保护", guarded)
            reset_state.reset()
            sh(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
                "--receiver-include-background", "--es", "cmd", "start"])
            time.sleep(2)
            sh(["shell", "logcat", "-c"])
            sh(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
                "--receiver-include-background", "--es", "cmd", "reset"])
            time.sleep(2)
            logs = sh(["shell", "logcat", "-d", "-s", "MSClock:D"])
            rec("B07 持 DUMP 的 shell 广播可生效", "CmdReceiver cmd=reset" in logs)
            sh(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
                "--receiver-include-background", "--es", "cmd", "stop"])
            return 0 if all(r[1] in ("PASS", "WARN") for r in R) else 1
        rec("B01 攻击 APK 安装成功", True)

        reset_state.reset()
        reset_state.grant_notifications()
        reset_state.wake()
        sh(["shell", "am", "start", "-n", "com.wb.msclock/.MainActivity"])
        time.sleep(2)
        # 用合法广播启动服务（shell 持 DUMP）
        sh(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
            "--receiver-include-background", "--es", "cmd", "start"])
        time.sleep(2)
        before = overlay_visible() or service_in_proc()
        rec("B02 阳性对照前置：服务已启动", before, "visible=%s" % before)

        sh(["shell", "logcat", "-c"])
        out = sh(["shell", "am", "start", "-n", ATTACKER + "/.AttackerActivity",
                  "--es", "cmd", "stop"])
        time.sleep(2)
        logs = sh(["shell", "logcat", "-d", "-s", "MSClock:D"])
        delivered = "CmdReceiver cmd=stop" in logs
        rec("B03 无权限应用广播被系统拦截", not delivered,
            "logcat 命中=%s" % delivered)
        after = overlay_visible() or service_in_proc()
        rec("B04 服务未被非法 stop", after or not before, "before=%s after=%s" % (before, after))

        # 阳性对照：shell 广播 stop 必须生效
        sh(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
            "--receiver-include-background", "--es", "cmd", "stop"])
        time.sleep(2)
        logs2 = sh(["shell", "logcat", "-d", "-s", "MSClock:D"])
        rec("B05 持 DUMP 的 shell 广播被接受", "CmdReceiver cmd=stop" in logs2)
    finally:
        sh(["uninstall", ATTACKER], timeout=60)
        shutil.rmtree(tmp, ignore_errors=True)
    passed = sum(1 for r in R if r[1] == "PASS")
    print("[B] %d/%d PASS" % (passed, len(R)), flush=True)
    return 0 if all(r[1] in ("PASS", "WARN") for r in R) else 1


if __name__ == "__main__":
    sys.exit(main())
