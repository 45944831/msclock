# -*- coding: utf-8 -*-
"""测试状态隔离：把应用恢复到干净基线。

背景：pm clear 在 ColorOS 上会让 package manager 卡死（install/uninstall 挂起），
不能作为套件间的 reset 手段。改用应用自带的 CmdReceiver reset 命令：
通过 DUMP 权限保护的广播清空 SharedPreferences 并停止服务，再用 force-stop
确保进程重启后重新加载默认值。

用法：
    import reset_state
    reset_state.reset()          # 完整隔离（广播 + force-stop）
    reset_state.reset(quick=True)  # 仅 force-stop（套件内轻量复位）
"""
import subprocess
import time

PKG = "com.wb.msclock"
ACTION = "com.wb.msclock.action.CMD"
RECEIVER = PKG + "/.CmdReceiver"


def _run(args, timeout=15):
    try:
        subprocess.run(["adb"] + args, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        pass


def broadcast(cmd):
    """向 CmdReceiver 发命令（shell 持有 DUMP 权限，静态 receiver 会被唤醒）"""
    _run(["shell", "am", "broadcast", "-a", ACTION, "-n", RECEIVER,
          "--receiver-include-background", "--es", "cmd", cmd], timeout=12)


def reset(quick=False):
    """把应用恢复到干净基线。

    quick=False（套件间完整隔离）：发 reset 广播清 SharedPreferences + 停服务，
              再 force-stop 确保进程不残留内存状态。
    quick=True（套件内轻量复位）：仅 force-stop，靠测试脚本自身的 UI 复位外观。
    """
    _run(["shell", "am", "force-stop", PKG])
    if not quick:
        time.sleep(0.4)
        broadcast("reset")
        time.sleep(0.6)
        _run(["shell", "am", "force-stop", PKG])
        time.sleep(0.4)


def grant_notifications():
    """尝试授予通知权限（需要 shell 具备 GRANT_RUNTIME_PERMISSIONS；
    设备重启后可能降权，此函数静默失败，不阻断测试）。"""
    _run(["shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS"])
    _run(["shell", "appops", "set", PKG, "POST_NOTIFICATION", "allow"])


def wake():
    """唤醒并按需解锁屏幕。

    ColorOS 长时间测试中会自动锁屏，此时若只发 KEYCODE_WAKEUP，屏幕亮了但仍停在
    锁屏界面，截图/点击都会落到锁屏上导致整批用例假失败。这里检测锁屏并上滑解锁。
    """
    _run(["shell", "input", "keyevent", "KEYCODE_WAKEUP"])
    time.sleep(0.2)
    try:
        wm = subprocess.run(["adb", "shell", "dumpsys", "window"],
                            capture_output=True, text=True, timeout=8).stdout
        locked = "Keyguard" in wm.split("mCurrentFocus")[1].splitlines()[0] if "mCurrentFocus" in wm else False
        if locked:
            # 关掉可能被误拉出的通知栏，再从底部上滑解锁
            _run(["shell", "input", "keyevent", "KEYCODE_BACK"])
            time.sleep(0.2)
            _run(["shell", "input", "keyevent", "KEYCODE_WAKEUP"])
            _run(["shell", "input", "swipe", "540", "2200", "540", "800", "350"])
            time.sleep(0.4)
    except (subprocess.TimeoutExpired, IndexError):
        pass


class KeepAwake:
    """测试期间后台定时唤醒屏幕，避免熄屏导致点击/手势失效。

    设备 shell 无 WRITE_SETTINGS 权限，改不了 screen_off_timeout，
    故用守护线程每 interval 秒发一次 KEYCODE_WAKEUP 代替常亮。
    """

    def __init__(self, interval=20):
        self.interval = interval
        self._stop = __import__("threading").Event()
        self._thread = None

    def start(self):
        import threading

        def loop():
            while not self._stop.wait(self.interval):
                wake()

        self._thread = threading.Thread(target=loop, daemon=True)
        self._thread.start()
        wake()

    def stop(self):
        self._stop.set()


if __name__ == "__main__":
    reset()
    grant_notifications()
    wake()
    print("state reset done")
