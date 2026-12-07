# -*- coding: utf-8 -*-
"""多指捏合缩放测试（P0 缺口补齐）。

现有全部用例只用 adb input tap/swipe（单指），四大手势中「双指捏合缩放」零覆盖。
本脚本用 sendevent 直接往 /dev/input 注入两指事件，模拟捏合放大/缩小，
通过悬浮窗 frame 宽高变化判定缩放是否生效。

前提：触摸设备 /dev/input/event2（4320×9600 触摸坐标 ↔ 1080×2400 屏幕，ratio=4）。
若机型不同，脚本会自动从 getevent -il 探测，找不到则跳过（WARN）而非 FAIL。
"""
import re
import subprocess
import sys
import time

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import reset_state
from deep_test import overlay_frame, overlay_rect, service_running, sh, btn_top, ensure_overlay

R = []
TOUCH_DEV = None
TOUCH_MAX_X, TOUCH_MAX_Y = 4320.0, 9600.0
SCREEN_W, SCREEN_H = 1080.0, 2400.0


def rec(name, ok, note="", warn=False):
    tag = "[WARN] " if warn else ("[PASS] " if ok else "[FAIL] ")
    print(tag + name + "  " + note, flush=True)
    if not warn:
        R.append((name, bool(ok)))


def sendevent_writable():
    """检测 sendevent 是否真能写触摸节点（SELinux Enforcing 时 shell 常被拒）。"""
    r = subprocess.run(["adb", "shell", "sendevent", "/dev/input/event2", "0", "0", "0"],
                       capture_output=True, text=True, timeout=10)
    return r.returncode == 0 and "Permission denied" not in r.stderr


def detect_touch():
    global TOUCH_DEV, TOUCH_MAX_X, TOUCH_MAX_Y
    out = subprocess.run(["adb", "shell", "getevent", "-il"],
                         capture_output=True, text=True, timeout=10).stdout
    block, cur = None, None
    for line in out.splitlines():
        m = re.search(r"add device \d+: (/dev/input/\S+)", line)
        if m:
            cur = m.group(1)
        if "ABS_MT_POSITION_X" in line and cur:
            TOUCH_DEV = cur
        if TOUCH_DEV and cur == TOUCH_DEV and "ABS_MT_POSITION_X" in line:
            mm = re.search(r"max (\d+)", line)
            if mm:
                TOUCH_MAX_X = float(mm.group(1))
        if TOUCH_DEV and cur == TOUCH_DEV and "ABS_MT_POSITION_Y" in line:
            mm = re.search(r"max (\d+)", line)
            if mm:
                TOUCH_MAX_Y = float(mm.group(1))
    if TOUCH_DEV:
        sz = subprocess.run(["adb", "shell", "wm", "size"],
                            capture_output=True, text=True, timeout=10).stdout
        m = re.search(r"(\d+)x(\d+)", sz)
        if m:
            global SCREEN_W, SCREEN_H
            SCREEN_W, SCREEN_H = float(m.group(1)), float(m.group(2))
        print("触摸设备=%s 触摸范围=%.0fx%.0f 屏幕=%.0fx%.0f" %
              (TOUCH_DEV, TOUCH_MAX_X, TOUCH_MAX_Y, SCREEN_W, SCREEN_H), flush=True)
    return TOUCH_DEV is not None


def ev(code, value):
    """sendevent 一次性写一个事件：type=3(ABS) 用 3，type=1(KEY) 用 1"""
    subprocess.run(["adb", "shell", "sendevent", TOUCH_DEV, str(code[0]),
                    str(code[1]), str(value)], capture_output=True, timeout=10)


ABS_SLOT = (3, 0x2f)
ABS_X = (3, 0x35)
ABS_Y = (3, 0x36)
ABS_TRACK = (3, 0x39)
BTN_TOUCH = (1, 0x14a)
SYN = (0, 0)


def to_touch(px, py):
    return int(px / SCREEN_W * TOUCH_MAX_X), int(py / SCREEN_H * TOUCH_MAX_Y)


def two_finger(width_start, width_end, center=(540, 500)):
    """两指从 width_start 宽捏到 width_end 宽（像素距离），模拟缩放。
    width>0 张开（放大），width 变小即捏合（缩小），由手势方向决定。"""
    cx, cy = center
    steps = 8
    for s in range(steps + 1):
        w = width_start + (width_end - width_start) * s / steps
        half = w / 2.0
        points = [(cx - half, cy), (cx + half, cy)]
        for slot, (px, py) in enumerate(points):
            tx, ty = to_touch(px, py)
            ev(ABS_SLOT, slot)
            if s == 0:
                ev(ABS_TRACK, slot + 1)      # 分配 tracking id
            ev(ABS_X, tx)
            ev(ABS_Y, ty)
            if s == 0:
                # 两指必须分两个 SYN_REPORT 落下：第一指产生 ACTION_DOWN，
                # 第二指产生 ACTION_POINTER_DOWN（应用据此进入捏合模式）。
                ev(BTN_TOUCH, 1)
                ev(SYN, 0)
                time.sleep(0.08)
        if s > 0:
            ev(SYN, 0)
        time.sleep(0.05)
    # 抬起两指
    for slot in (0, 1):
        ev(ABS_SLOT, slot)
        ev(ABS_TRACK, -1)                    # 释放
    ev(BTN_TOUCH, 0)
    ev(SYN, 0)
    time.sleep(0.3)


def main():
    awake = reset_state.KeepAwake()
    awake.start()
    try:
        _main()
    finally:
        awake.stop()


def _main():
    if not detect_touch():
        rec("G00 触摸设备探测", False, "未找到 ABS_MT 触摸设备，跳过缩放测试")
        finish()
        return
    rec("G00 触摸设备探测", True, TOUCH_DEV)

    # 关键前置：sendevent 必须对触摸节点可写。SELinux Enforcing 的设备上
    # shell 常被拒（Permission denied），此时多指事件根本发不出去，
    # 应明确跳过而非产生假 FAIL。
    if not sendevent_writable():
        print("[WARN] G00b sendevent 无触摸节点写权限（SELinux 限制），跳过捏合测试——"
              "此项非应用缺陷，需在已 root 或已放行 shell 的设备上验证", flush=True)
        finish()
        return
    rec("G00b sendevent 可写", True)

    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    sh(["shell", "am", "start", "-n", "com.wb.msclock/.MainActivity"])
    time.sleep(3)
    # 动态定位主按钮并开启悬浮钟（复用 deep_test 的 ensure_overlay，处理权限引导页）
    ok = ensure_overlay(tries=3)
    time.sleep(2)
    if not (ok and service_running()):
        rec("G01 前置悬浮钟开启", False, "ensure_overlay=%s svc=%s" % (ok, service_running()))
        finish()
        return
    f0 = overlay_frame()
    rec("G01 前置悬浮钟开启", f0 is not None, "frame=%s" % (f0,))

    # 直接用悬浮窗当前位置作为捏合中心（初始在屏幕中部，两指可落在窗口上）
    r1 = overlay_rect()
    cx = (r1[0] + r1[2]) // 2 if r1 else 540
    cy = (r1[1] + r1[3]) // 2 if r1 else 539
    print("捏合中心=(%d,%d) 窗口=%s" % (cx, cy, r1), flush=True)

    # 捏合缩小：两指从宽 400px 收到 120px
    before = overlay_frame()
    two_finger(400, 120, center=(cx, cy))
    after = overlay_frame()
    shrunk = before and after and after[0] < before[0] - 20
    rec("G02 双指捏合缩小生效", shrunk, "%s -> %s" % (before, after))

    # 张开放大：两指从 120px 张到 400px
    b2 = overlay_frame()
    two_finger(120, 400, center=(cx, cy))
    a2 = overlay_frame()
    grown = b2 and a2 and a2[0] > b2[0] + 20
    rec("G03 双指张开放大生效", grown, "%s -> %s" % (b2, a2))

    finish()


def finish():
    n = sum(1 for _, ok in R if ok)
    print("=== 总计 %d: PASS %d / FAIL %d ===" % (len(R), n, len(R) - n), flush=True)


if __name__ == "__main__":
    main()
