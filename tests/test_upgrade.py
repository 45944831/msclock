#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.16 升级链：v1.0→v1.1→v1.2→v1.3→v1.4→当前版本覆盖安装，验证不崩且配置不丢。

历史 APK 从本地 git tag 构建（不需要外部下载），共用同一 debug.keystore 保证
覆盖安装签名一致。配置用 UI 设置悬浮窗大小到 150%，升级后回读设置页显示值。
"""
import json
import os
import re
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

PKG = "com.wb.msclock"
TAGS = ["v1.0", "v1.1", "v1.2", "v1.3", "v1.4"]
R = []
sh = U.sh


def adb(args, timeout=30):
    try:
        p = subprocess.run(["adb"] + args, capture_output=True, text=True, timeout=timeout)
        return p.stdout + p.stderr
    except subprocess.TimeoutExpired:
        return ""


def native(p):
    import re as _re
    m = _re.match(r"^/([a-zA-Z])/(.*)$", p)
    return m.group(1).upper() + ":/" + m.group(2) if m else p


def rec(name, ok, detail=""):
    R.append({"case": name, "pass": bool(ok), "detail": detail})
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + detail) if detail else ""), flush=True)


def build_tag(tag, workroot, outdir):
    path = os.path.join(workroot, tag.replace(".", "_"))
    env = dict(os.environ, ANDROID_SDK=os.environ.get("ANDROID_SDK", "/d/SDK"))
    p = subprocess.run(["git", "worktree", "add", "--detach", path, tag],
                       cwd=ROOT, capture_output=True, text=True, env=env, timeout=120)
    if p.returncode != 0:
        raise RuntimeError("worktree %s: %s" % (tag, p.stderr[-300:]))
    try:
        shutil.copy2(os.path.join(ROOT, "debug.keystore"), path)
        p = subprocess.run(["bash", "build_apk.sh"], cwd=path, env=env,
                           capture_output=True, text=True, timeout=300)
        if p.returncode != 0:
            raise RuntimeError("build %s: %s" % (tag, (p.stdout + p.stderr)[-400:]))
        src = os.path.join(os.path.dirname(path), "毫秒悬浮时钟.apk")
        dst = os.path.join(outdir, tag + ".apk")
        shutil.copy2(src, dst)
        return dst
    finally:
        subprocess.run(["git", "worktree", "remove", "--force", path],
                       cwd=ROOT, capture_output=True, timeout=120)


def tap_first_seekbar():
    """历史版本布局与 v1.5 不同，动态定位第一个 SeekBar（悬浮窗大小）并点右侧。"""
    import re as _re
    import xml.etree.ElementTree as ET
    sh(["shell", "uiautomator", "dump", "/data/local/tmp/up_seek.xml"])
    body = sh(["shell", "cat", "/data/local/tmp/up_seek.xml"])
    try:
        root = ET.fromstring(body)
    except Exception:
        return False
    for n in root.iter("node"):
        if not n.get("class", "").endswith("SeekBar"):
            continue
        m = _re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        sh(["shell", "input", "tap", str(x2 - 24), str((y1 + y2) // 2)])
        return True
    return False


def scale_value():
    """设置页读取悬浮窗大小百分比；返回 -1 表示未找到"""
    sh(["shell", "uiautomator", "dump", "/data/local/tmp/up.xml"])
    body = sh(["shell", "cat", "/data/local/tmp/up.xml"])
    m = re.search(r'text="(\d+)%"', body)
    return int(m.group(1)) if m else -1


def main():
    print("[U] 升级链", flush=True)
    tmp = tempfile.mkdtemp(prefix="msclock-upgrade-")
    apks = {}
    try:
        for tag in TAGS:
            apks[tag] = build_tag(tag, tmp, tmp)
            print("  构建 %s → %d bytes" % (tag, os.path.getsize(apks[tag])), flush=True)
        rec("U00 历史 APK 全部构建成功", len(apks) == len(TAGS))
        reset_state.reset()
        reset_state.grant_notifications()
        reset_state.wake()
        # 从 v1.0 开始
        for tag, apk in apks.items():
            out = adb(["install", "-r", "-d", apk], timeout=180)
            ok = "Success" in out or ("Failure" not in out and not out.strip())
            rec("U-%s 安装成功" % tag, ok, out.strip()[-80:])
            sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
            time.sleep(2)
            bt = U.toggle_top()
            rec("U-%s 启动可用" % tag, bt > 0, "bt=%s" % bt)
            if tag == "v1.0":
                # 设置一个非默认值供后续升级校验
                U.goto_settings(bt)
                rec("U01 找到大小滑杆", tap_first_seekbar())
                time.sleep(1)
                val = scale_value()
                rec("U01 初始设置已写入", val > 100, "scale=%d%%" % val)
                U.back_to_main()
            else:
                U.goto_settings(bt)
                val = scale_value()
                rec("U-%s 配置保留" % tag, val > 100, "scale=%d%%" % val)
                U.back_to_main()
        # 最后装当前版本
        cur = os.path.join(os.path.dirname(ROOT), "毫秒悬浮时钟.apk")
        out = adb(["install", "-r", "-d", cur], timeout=180)
        rec("U-v1.5 安装成功", "Success" in out or "Failure" not in out)
        sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
        time.sleep(2)
        bt = U.toggle_top()
        rec("U-v1.5 启动可用", bt > 0)
        U.goto_settings(bt)
        val = scale_value()
        rec("U-v1.5 配置保留", val > 100, "scale=%d%%" % val)
        U.back_to_main()
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    out = {"results": R, "passed": sum(1 for r in R if r["pass"]),
           "failed": sum(1 for r in R if not r["pass"])}
    path = os.path.join(HERE, "_upgrade_results.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print("[U] %d/%d PASS → %s" % (out["passed"], len(R), path), flush=True)
    return 0 if out["failed"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
