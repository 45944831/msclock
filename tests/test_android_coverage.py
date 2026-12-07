#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.6 Android 类行级覆盖：安装 JaCoCo 插桩 APK，跑真机场景后导出 exec 生成报告。"""
import csv
import os
import re
import shutil
import subprocess
import sys
import subprocess as _sp
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import reset_state
import test_ui as U

PKG = "com.wb.msclock"
COV_APK = os.path.join(os.path.dirname(ROOT), "msclock-coverage.apk")
REPORT = os.path.join(os.path.dirname(ROOT), "coverage-report-android")
JACOCO = os.path.join(os.environ.get("TEMP", "/tmp"), "msclock-cov")
CLI_JAR = os.path.join(JACOCO, "jacococli.jar")
REMOTE_EXEC = "/sdcard/Android/data/com.wb.msclock/files/coverage.exec"
R = []
sh = U.sh


def adb(args, timeout=30):
    try:
        p = _sp.run(["adb"] + args, capture_output=True, text=True, timeout=timeout)
        return p.stdout + p.stderr
    except _sp.TimeoutExpired:
        return ""


def native(p):
    m = re.match(r"^/([a-zA-Z])/(.*)$", p)
    return m.group(1).upper() + ":/" + m.group(2) if m else p


def rec(name, ok, detail=""):
    R.append((name, bool(ok), detail))
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + detail) if detail else ""), flush=True)


def main():
    print("[C] Android 类行级覆盖", flush=True)
    if not os.path.exists(COV_APK):
        p = subprocess.run([sys.executable, os.path.join(HERE, "build_coverage_apk.py")],
                           capture_output=True, text=True, timeout=300)
        if p.returncode != 0 or not os.path.exists(COV_APK):
            rec("C00 插桩 APK 可构建", False, p.stderr[-200:])
            return 1
    rec("C00 插桩 APK 可构建", True, "%d bytes" % os.path.getsize(COV_APK))

    sh(["shell", "rm", "-f", REMOTE_EXEC])
    out = adb(["install", "-r", COV_APK], timeout=180)
    rec("C01 插桩 APK 安装成功", "Success" in out or "Failure" not in out)
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
    time.sleep(2)
    bt = U.toggle_top()
    rec("C02 插桩应用可启动", bt > 0, "bt=%s" % bt)
    # 场景：时间源页（触发全量校时）→ 设置页 → 悬浮钟启动
    U.goto_sources(bt)
    time.sleep(8)
    U.back()
    U.goto_settings(bt)
    time.sleep(1)
    U.back_to_main()
    sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.CMD",
        "-n", PKG + "/.CmdReceiver", "--receiver-include-background", "--es", "cmd", "start"])
    time.sleep(6)

    sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.COVERAGE_DUMP",
        "-n", PKG + "/.CoverageDumpReceiver", "--receiver-include-background"])
    time.sleep(2)
    logs = sh(["shell", "logcat", "-d", "-s", "MSClock:I"])
    rec("C03 覆盖率导出命令执行", "COVERAGE" in logs, logs[-200:])
    local = os.path.join(HERE, "_android_coverage.exec")
    sh(["pull", REMOTE_EXEC, local])
    rec("C04 exec 文件已导出", os.path.exists(local) and os.path.getsize(local) > 100,
        "%d bytes" % (os.path.getsize(local) if os.path.exists(local) else 0))

    if not os.path.exists(local):
        return 1
    java = os.environ.get("JAVA_HOME")
    java_bin = native(os.path.join(java, "bin", "java")) if java else "java"
    shutil.rmtree(REPORT, ignore_errors=True)
    os.makedirs(REPORT, exist_ok=True)
    p = subprocess.run([java_bin, "-jar", native(CLI_JAR), "report", local,
                        "--classfiles", os.path.join(ROOT, "build", "classes"),
                        "--sourcefiles", os.path.join(ROOT, "src", "com", "wb", "msclock"),
                        "--html", REPORT, "--csv", os.path.join(REPORT, "coverage.csv")],
                       capture_output=True, text=True, timeout=180)
    rec("C05 JaCoCo 报告生成", p.returncode == 0, (p.stdout + p.stderr)[-200:])

    csvp = os.path.join(REPORT, "coverage.csv")
    covered = {}
    if os.path.exists(csvp):
        with open(csvp, encoding="utf-8") as f:
            for row in csv.DictReader(f):
                name = row.get("CLASS", "")
                covered[name] = int(row.get("LINE_COVERED", 0))
    targets = ["MainActivity", "TimeSync", "ClockView", "UiKit", "FloatingClockService", "CmdReceiver"]
    touched = [t for t in targets if covered.get(t, 0) > 0]
    rec("C06 Android 类获得行级覆盖", len(touched) >= 3,
        "命中: %s" % ", ".join("%s=%d" % (t, covered.get(t, 0)) for t in targets))
    print("[C] %d/%d PASS → %s" % (sum(1 for r in R if r[1]), len(R), REPORT), flush=True)
    # 恢复正式 APK
    normal = os.path.join(os.path.dirname(ROOT), "毫秒悬浮时钟.apk")
    if os.path.exists(normal):
        adb(["install", "-r", normal], timeout=180)
    return 0 if all(r[1] for r in R) else 1


if __name__ == "__main__":
    sys.exit(main())
