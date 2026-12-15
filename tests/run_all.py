# -*- coding: utf-8 -*-
"""真机全套回归驱动：顺序执行全部测试集，流式写入 _full_run.log"""
import subprocess, sys, os, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import reset_state

DIR = os.path.dirname(os.path.abspath(__file__))
SUITES = ["test_static_audit.py", "deep_test.py", "test_ui.py", "test_appearance.py",
          "test_net.py", "test_edge.py", "test_perm.py", "test_compat.py", "test_perf.py",
          "test_accuracy.py", "test_gesture.py",
          # 本轮缺口补齐后新增
          "test_broadcast_auth.py", "test_screen_state.py", "test_accessibility.py",
          "test_display_modes.py", "test_android_coverage.py", "test_traceability.py",
          "test_mutation.py"]
# 耗时/破坏性套件单独跑：soak 默认 10 分钟；upgrade 会依次安装历史 APK 覆盖当前版本
OPTIONAL_SUITES = ["test_soak.py", "test_upgrade.py", "test_repro_build.py"]
if "--all" in sys.argv:
    SUITES += OPTIONAL_SUITES
env = dict(os.environ, PYTHONUTF8="1", PYTHONIOENCODING="utf-8")

log = open(os.path.join(DIR, "_full_run.log"), "w", encoding="utf-8", buffering=1)
# 全程后台唤醒屏幕：设备 shell 无 WRITE_SETTINGS 权限改不了常亮超时，
# 用守护线程定时发 KEYCODE_WAKEUP 代替，避免长测试中熄屏导致点击/截图失效。
awake = reset_state.KeepAwake(interval=20)
awake.start()
for s in SUITES:
    # 套件间完整状态隔离：reset 广播清 SharedPreferences（避开会卡死设备的 pm clear）
    # + force-stop；通知权限尽力授予（降权设备上静默失败） + 唤醒屏幕
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    subprocess.run(["adb", "shell", "am", "force-stop", "com.wb.msclock"], capture_output=True)
    log.write("\n===== %s  start %s =====\n" % (s, time.strftime("%H:%M:%S")))
    t0 = time.time()
    p = subprocess.Popen([sys.executable, os.path.join(DIR, s)], cwd=DIR,
                         stdout=log, stderr=subprocess.STDOUT, env=env)
    try:
        rc = p.wait(timeout=1500)
    except subprocess.TimeoutExpired:
        p.kill(); rc = "TIMEOUT"
    log.write("\n===== %s  end %s  rc=%s  %.0fs =====\n"
              % (s, time.strftime("%H:%M:%S"), rc, time.time() - t0))
awake.stop()
log.write("\nALL DONE %s\n" % time.strftime("%H:%M:%S"))
log.close()
