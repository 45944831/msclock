#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.9 熄屏/亮屏状态机：熄屏停止高频绘制、服务存活；亮屏恢复帧回调并补校。"""
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import reset_state
import test_ui as U
import deep_test as D

R = []
sh = U.sh


def rec(name, ok, detail="", warn=False):
    R.append((name, "WARN" if warn else ("PASS" if ok else "FAIL"), detail))
    print(("[WARN] " if warn else ("[PASS] " if ok else "[FAIL] ")) + name + "  " + detail,
          flush=True)


def log_lines():
    return sh(["shell", "logcat", "-d", "-s", "MSClock:D"])


def main():
    print("[S] 熄屏/亮屏状态机", flush=True)
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    sh(["shell", "am", "start", "-n", "com.wb.msclock/.MainActivity"])
    time.sleep(2)
    # 启动悬浮钟
    sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.CMD",
        "-n", "com.wb.msclock/.CmdReceiver", "--receiver-include-background",
        "--es", "cmd", "start"])
    # 等首轮全量校时结束后再清空日志，避免把「熄屏前发起、期间完成」的一轮误判为熄屏期间新启动
    time.sleep(10)
    sh(["shell", "logcat", "-c"])
    before = log_lines()
    alive_before = "com.wb.msclock/.FloatingClockService" in sh(["shell", "dumpsys", "activity", "services"])
    rec("S00 悬浮钟服务已启动", alive_before)
    if not alive_before:
        return 1

    # 熄屏：物理按键 26，等待系统进入睡眠
    sh(["shell", "input", "keyevent", "26"])
    time.sleep(1)
    awake = "mWakefulness=Awake" in sh(["shell", "dumpsys", "power"])
    rec("S01 屏幕已熄灭", not awake)

    time.sleep(6)
    during = log_lines()
    new_during = [x for x in during.splitlines() if x and x not in before.splitlines()]
    # 熄屏期间不应出现新的校时轮次（快校定时器被挂起）；融合/drift 日志也不应刷新
    sync_words = ("startSync", "[ACCURACY]", "校时快:", "drift 更新")
    new_sync = [x for x in new_during if any(w in x for w in sync_words)]
    rec("S02 熄屏期间无新校时轮次", not new_sync, "; ".join(new_sync[:2]))

    alive_off = "com.wb.msclock/.FloatingClockService" in sh(["shell", "dumpsys", "activity", "services"])
    destroyed = "服务 onDestroy" in during
    rec("S03 熄屏后服务仍存活", alive_off and not destroyed,
        "alive=%s destroyed=%s" % (alive_off, destroyed))

    # 亮屏并解锁
    reset_state.wake()
    time.sleep(5)
    after = log_lines()
    new_after = [x for x in after.splitlines() if x and x not in during.splitlines()]
    resumed = any(any(w in x for w in ("startSync", "[ACCURACY]", "校时快:")) for x in new_after)
    rec("S04 亮屏后恢复校时/补帧", resumed, "; ".join(new_after[-2:]))

    visible = D._overlay_block(sh(["shell", "dumpsys", "window", "windows"]))
    rec("S05 亮屏后悬浮窗恢复可见", bool(visible) and "isVisible=true" in visible)
    passed = sum(1 for r in R if r[1] == "PASS")
    print("[S] %d/%d PASS" % (passed, len(R)), flush=True)
    return 0 if all(r[1] == "PASS" for r in R) else 1


if __name__ == "__main__":
    sys.exit(main())
