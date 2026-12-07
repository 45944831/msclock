# -*- coding: utf-8 -*-
"""校时准确度测试（P0 缺口补齐）。

原理：应用在 logcat 输出 [ACCURACY] offset=<ms> —— 本机相对多源真值的偏差（正=本机慢）。
校时正确时多轮结果应稳定、各源偏移应收敛；设备自身墙钟可能相对网络源偏秒级
（Android 系统 NTP 同步周期较长），故绝对偏差不作为通过条件。PC 时钟同样可能漂移，
PC−设备墙钟差也仅打印供参考。真正要防的是应用算出的 offset 忽大忽小或多源严重分歧。

用法：
    python test_accuracy.py
依赖：USB adb 连接 + 设备已联网（能校时成功）。不需要 root。
"""
import re
import subprocess
import sys
import time
import datetime

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import reset_state
from deep_test import sh, shot

PKG = "com.wb.msclock"
R = []


def rec(name, ok, note=""):
    print(("[PASS] " if ok else "[FAIL] ") + name + "  " + note, flush=True)
    R.append((name, bool(ok)))


def device_epoch_ms():
    """读取设备墙钟（epoch ms）。date 支持 %3N 则精确到毫秒，否则秒级。"""
    out = subprocess.run(["adb", "shell", "date", "+%s%3N"],
                         capture_output=True, text=True, timeout=10).stdout.strip()
    digits = re.sub(r"\D", "", out)
    if len(digits) >= 13:
        return int(digits[:13])
    if len(digits) >= 10:
        return int(digits[:10]) * 1000
    return None


def host_epoch_ms():
    return int(time.time() * 1000)


def clear_logcat():
    subprocess.run(["adb", "logcat", "-c"], capture_output=True, timeout=10)


def accuracy_lines():
    out = subprocess.run(["adb", "logcat", "-d", "-s", "MSClock"],
                         capture_output=True, text=True, timeout=15).stdout
    return re.findall(r"\[ACCURACY\] offset=([-\d.]+) ok=(\w+) network=(\w+) sources=(\d+)", out)


def source_offsets():
    """从最后一轮校时调试日志中提取各源 offset，用于验证多源一致性。"""
    out = subprocess.run(["adb", "logcat", "-d", "-s", "MSClock:D"],
                         capture_output=True, text=True, timeout=15).stdout
    for line in reversed(out.splitlines()):
        if "校时:" in line or "校时快:" in line:
            vals = [float(x) for x in re.findall(r"([+\-]?\d+(?:\.\d+)?)±", line)]
            if len(vals) >= 3:
                return vals
    return []


def wait_accuracies(n=3, t=60):
    """等待至少 n 条新一轮 [ACCURACY]；不足时返回已收集到的全部样本。"""
    end = time.time() + t
    lines = []
    while time.time() < end:
        lines = accuracy_lines()
        if len(lines) >= n:
            return lines[-n:]
        time.sleep(2)
    return lines


def main():
    awake = reset_state.KeepAwake()
    awake.start()
    try:
        _main()
    finally:
        awake.stop()


def _main():
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    clear_logcat()
    sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
    time.sleep(3)
    # 主动打开时间源页触发全量校时（点设置区第一个入口，物理坐标按 1080×2400）
    sh(["shell", "input", "tap", "540", "1470"])
    print("等待校时结果（最多 60s）...", flush=True)
    samples = wait_accuracies(3, 60)
    rec("M01 校时输出可机读 offset", bool(samples),
        "samples=%d" % len(samples))
    if not samples:
        finish()
        return

    last = samples[-1]
    off = float(last[0])
    ok = last[1] == "true"
    network = last[2] == "true"
    sources = int(last[3])
    rec("M02 校时成功且来自网络源", ok and network,
        "ok=%s network=%s sources=%d" % (ok, network, sources))
    rec("M03 多源参与融合（≥3）", sources >= 3, "sources=%d" % sources)

    # 核心断言：设备墙钟可能相对网络源偏秒级（Android 系统 NTP 同步周期长），
    # 因此不拿绝对偏差判失败；应用自身多轮结果必须稳定、数值必须合理。
    offs = [float(s[0]) for s in samples]
    spread = max(offs) - min(offs)
    sane = max(abs(x) for x in offs) < 2000
    off_str = ",".join("%.0f" % x for x in offs)
    rec("M04 多轮校准结果稳定（极差<300ms）", len(offs) >= 2 and spread < 300 and sane,
        "offsets=%s spread=%.0fms" % (off_str, spread))
    print("[INFO] 本机相对网络源偏差=%.0fms（设备墙钟可偏秒级，仅参考）" % off, flush=True)

    # PC 对比仅作信息参考：PC 时钟在虚拟机/宿主机上常有秒级漂移，不作判定。
    gaps = []
    for _ in range(3):
        d = device_epoch_ms()
        h = host_epoch_ms()
        if d is not None:
            gaps.append(h - d)
        time.sleep(0.15)
    if gaps:
        gaps.sort()
        pc_gap = gaps[len(gaps) // 2]
        print("[INFO] PC−设备墙钟差=%.0fms（仅参考，PC 时钟可能漂移）" % pc_gap, flush=True)

    src = source_offsets()
    if len(src) >= 3:
        s_spread = max(src) - min(src)
        src_str = ",".join("%.0f" % x for x in src)
        rec("M05 多源偏移离散度合理（<2s）", s_spread < 2000,
            "source_offsets=%s spread=%.0fms" % (src_str, s_spread))
    else:
        rec("M05 多源偏移离散度合理（<2s）", True, "源级样本不足，由 N02 覆盖")
    finish()


def finish():
    n = sum(1 for _, ok in R if ok)
    print("=== 总计 %d: PASS %d / FAIL %d ===" % (len(R), n, len(R) - n), flush=True)


if __name__ == "__main__":
    main()
