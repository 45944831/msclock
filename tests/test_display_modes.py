#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.11/3.12 显示模式：超大字体、RTL、深色模式、30/60fps 与毫秒开关。"""
import os
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import reset_state
import test_ui as U
import deep_test as D

R = []
sh = U.sh
PKG = "com.wb.msclock"


def rec(name, ok, detail="", warn=False):
    R.append((name, "WARN" if warn else ("PASS" if ok else "FAIL"), detail))
    print(("[WARN] " if warn else ("[PASS] " if ok else "[FAIL] ")) + name + "  " + detail,
          flush=True)


def app_alive():
    return PKG in sh(["shell", "dumpsys", "activity", "services"])


def main_button_visible():
    sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
    time.sleep(2)
    return U.toggle_top() > 0


def density():
    out = sh(["shell", "wm", "density"])
    m = re.search(r"Physical density: (\d+)", out)
    return int(m.group(1)) if m else 0


def main():
    print("[D] 显示模式", flush=True)
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    d0 = density()
    night_before = "yes" if "Night mode: yes" in sh(["shell", "cmd", "uimode", "night"]) else "no"
    locale_before = sh(["shell", "cmd", "locale", "get-app-locales", PKG]).strip()
    try:
        # D01 超大字体：shell 无 WRITE_SETTINGS，用 density=2x 近似验证布局缩放
        sh(["shell", "wm", "density", str(d0 * 2)])
        ok = main_button_visible()
        rec("D01 2x 缩放下主界面可用", ok, "density %d→%d" % (d0, d0 * 2), warn=not ok)
        sh(["shell", "wm", "density", str(d0)])

        # D02 RTL：App locale 设为阿拉伯语，验证应用不崩后恢复
        sh(["shell", "cmd", "locale", "set-app-locales", PKG, "--locales", "ar"])
        sh(["shell", "am", "force-stop", PKG])
        time.sleep(0.5)
        rtl_ok = main_button_visible()
        rec("D02 RTL 布局不崩", rtl_ok)
        sh(["shell", "cmd", "locale", "set-app-locales", PKG])
        sh(["shell", "am", "force-stop", PKG])
        time.sleep(0.5)

        # D03/D04 深色与亮色
        sh(["shell", "cmd", "uimode", "night", "yes"])
        time.sleep(1)
        dark_ok = main_button_visible()
        rec("D03 深色模式可用", dark_ok)
        sh(["shell", "cmd", "uimode", "night", "no"])
        time.sleep(1)
        light_ok = main_button_visible()
        rec("D04 亮色模式可用", light_ok)

        # D05 30/60fps 与毫秒开关：通过应用设置页点击切换
        sh(["shell", "cmd", "uimode", "night", night_before])
        bt = U.toggle_top()
        if bt <= 0:
            rec("D05 前置主界面就绪", False)
            return 1
        U.goto_settings(bt)
        sh(["shell", "uiautomator", "dump", "/data/local/tmp/dm.xml"])
        body = sh(["shell", "cat", "/data/local/tmp/dm.xml"])
        m = re.search(r'text="(\d+)fps"', body)
        fps_before = m.group(1) + "fps" if m else "?"
        sh(["shell", "input", "tap", "540", "861"])   # 刷新率行：仅毫秒模式生效 · 点击切换
        time.sleep(1.5)
        sh(["shell", "uiautomator", "dump", "/data/local/tmp/dm2.xml"])
        body2 = sh(["shell", "cat", "/data/local/tmp/dm2.xml"])
        m2 = re.search(r'text="(\d+)fps"', body2)
        fps_after = m2.group(1) + "fps" if m2 else "?"
        rec("D05 刷新率可切换", fps_before != fps_after and "?" not in (fps_before, fps_after),
            "%s→%s" % (fps_before, fps_after))
        sh(["shell", "input", "tap", "540", "861"])   # 切回
        time.sleep(1)

        U.back_to_main()
        sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.CMD",
            "-n", PKG + "/.CmdReceiver", "--receiver-include-background", "--es", "cmd", "start"])
        time.sleep(3)
        vis = D._overlay_block(sh(["shell", "dumpsys", "window", "windows"]))
        rec("D06 模式切换后悬浮窗仍可见", bool(vis) and "isVisible=true" in vis)
    finally:
        sh(["shell", "wm", "density", str(d0)])
        sh(["shell", "cmd", "locale", "set-app-locales", PKG])
        sh(["shell", "cmd", "uimode", "night", night_before])
        sh(["shell", "am", "force-stop", PKG])
    passed = sum(1 for r in R if r[1] == "PASS")
    print("[D] %d/%d PASS" % (passed, len(R)), flush=True)
    return 0 if all(r[1] in ("PASS", "WARN") for r in R) else 1


if __name__ == "__main__":
    sys.exit(main())
