#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""可复现构建检查：同一源码连续构建两次，比对 SHA256 与签名证书指纹。

独立运行：python tests/test_repro_build.py
集成：run_all.py 的 R01 套件、CI 的 repro-build job。
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(os.path.dirname(ROOT), "毫秒悬浮时钟.apk")
SDK = os.environ.get("ANDROID_SDK", "/d/SDK")
BT = os.path.join(SDK, "build-tools", "34.0.0")
JAR = os.path.join(BT, "lib", "apksigner.jar")


def native_path(p):
    """Git Bash 的 /d/SDK 需转为 Windows 原生路径供 Python subprocess 调用"""
    m = re.match(r"^/([a-zA-Z])/(.*)$", p)
    return m.group(1).upper() + ":/" + m.group(2) if m else p


JAR = native_path(JAR)

results = []


def rec(name, ok, detail=""):
    results.append({"case": name, "pass": bool(ok), "detail": str(detail)})
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + str(detail)) if detail else ""),
          flush=True)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def content_digest(path):
    """忽略 ZIP 条目时间戳的规范化摘要：签名时刻会写入 META-INF，
    文件级 SHA256 必然变化；内容级摘要才是源码可复现性的判据。"""
    import zipfile
    h = hashlib.sha256()
    with zipfile.ZipFile(path) as z:
        for info in sorted(z.infolist(), key=lambda i: i.filename):
            h.update(info.filename.encode("utf-8"))
            h.update(b"\x00")
            h.update(z.read(info.filename))
    return h.hexdigest()


def build(tmpdir, tag):
    env = dict(os.environ, ANDROID_SDK=SDK)
    p = subprocess.run(["bash", "build_apk.sh"], cwd=ROOT, env=env,
                       capture_output=True, text=True, timeout=300)
    if p.returncode != 0:
        raise RuntimeError("build_apk.sh 失败: " + p.stdout[-500:] + p.stderr[-500:])
    target = os.path.join(tmpdir, "build-%s.apk" % tag)
    shutil.copy2(APK, target)
    return target


def signer_fingerprint(apk):
    java = os.environ.get("JAVA_HOME")
    java_bin = native_path(os.path.join(java, "bin", "java")) if java else "java"
    p = subprocess.run([java_bin, "-jar", JAR, "verify", "--print-certs", apk],
                       capture_output=True, text=True, timeout=60)
    if p.returncode != 0:
        return "verify failed: " + p.stderr[-200:]
    # 取证书 SHA-256 摘要行（apksigner 输出形如 "SHA-256: aa:bb:..."）
    lines = [x.strip() for x in (p.stdout + p.stderr).splitlines() if "SHA-256" in x]
    return lines[0] if lines else (p.stdout + p.stderr).strip()[:200]


def main():
    tmpdir = tempfile.mkdtemp(prefix="msclock-repro-")
    try:
        print("[R] 可复现构建", flush=True)
        a = build(tmpdir, "a")
        b = build(tmpdir, "b")
        ha, hb = content_digest(a), content_digest(b)
        print("[INFO] 文件级 SHA256（签名时间戳不同，仅供参考）: %s / %s"
              % (sha256(a)[:16], sha256(b)[:16]), flush=True)
        rec("R01 两次构建内容级摘要一致", ha == hb, "%s vs %s" % (ha[:16], hb[:16]))
        rec("R02 产物非空且已签名", os.path.getsize(a) > 50000
            and "SHA-256" in signer_fingerprint(a),
            "%d bytes" % os.path.getsize(a))
        fa, fb = signer_fingerprint(a), signer_fingerprint(b)
        rec("R03 两次签名证书指纹一致", fa == fb and "failed" not in fa, fa[:60])
        out = {
            "content_digest_a": ha,
            "content_digest_b": hb,
            "file_sha256_a": sha256(a),
            "file_sha256_b": sha256(b),
            "note": "文件级 SHA256 因签名时间戳不同必然变化；内容级摘要用于判定源码可复现性",
            "signer_fingerprint": fa,
            "results": results,
            "passed": sum(1 for r in results if r["pass"]),
            "failed": sum(1 for r in results if not r["pass"]),
        }
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)
    path = os.path.join(ROOT, "tests", "_repro_results.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print("[R] %d/%d PASS → %s" % (out["passed"], out["passed"] + out["failed"], path),
          flush=True)
    return 0 if out["failed"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
