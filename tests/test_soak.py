#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.15 长稳 soak：默认 10 分钟，采样 PSS / 线程数 / offset / CPU / 窗口可见性。

用法：python tests/test_soak.py --minutes 10
完整 4 小时：python tests/test_soak.py --minutes 240
"""
import argparse
import json
import os
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import reset_state
import test_ui as U
import deep_test as D

PKG = "com.wb.msclock"
R = []
sh = U.sh


def rec(name, ok, detail=""):
    R.append({"case": name, "pass": bool(ok), "detail": detail})
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + detail) if detail else ""), flush=True)


def sample():
    mem = sh(["shell", "dumpsys", "meminfo", PKG])
    m = re.search(r"^\s*TOTAL\s+(\d+)\s", mem, re.M)
    pss = int(m.group(1)) if m else -1
    pid_out = sh(["shell", "pidof", PKG])
    pid = pid_out.strip().split()[0] if pid_out.strip() else ""
    threads = 0
    if pid:
        t = sh(["shell", "ps", "-T", "-p", pid])
        threads = max(0, len(t.strip().splitlines()) - 1)
    cpu = sh(["shell", "dumpsys", "cpuinfo"])
    cm = re.search(r"(\d+(?:\.\d+)?)%\s+\d+/" + re.escape(PKG), cpu)
    cpu_pct = float(cm.group(1)) if cm else -1
    logs = sh(["shell", "logcat", "-d", "-s", "MSClock:D"])
    vals = re.findall(r"\[ACCURACY\] offset=([-\d.]+)", logs)
    off = float(vals[-1]) if vals else None
    vis = D._overlay_block(sh(["shell", "dumpsys", "window", "windows"]))
    fatal = "FATAL EXCEPTION" in sh(["shell", "logcat", "-d", "-s", "AndroidRuntime:E"])
    return {"pss_kb": pss, "threads": threads, "cpu_pct": cpu_pct,
            "offset": off, "visible": "isVisible=true" in vis, "fatal": fatal}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--minutes", type=float, default=10)
    args = ap.parse_args()
    duration = int(args.minutes * 60)
    print("[K] 长稳 soak %d 秒" % duration, flush=True)
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    sh(["shell", "am", "start", "-n", PKG + "/.MainActivity"])
    time.sleep(2)
    sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.CMD",
        "-n", PKG + "/.CmdReceiver", "--receiver-include-background", "--es", "cmd", "start"])
    time.sleep(5)
    sh(["shell", "logcat", "-c"])

    samples = []
    start = time.time()
    while time.time() - start < duration:
        s = sample()
        s["t"] = int(time.time() - start)
        samples.append(s)
        print("  t=%5ds pss=%6dK threads=%2d cpu=%5.1f%% off=%s visible=%s"
              % (s["t"], s["pss_kb"], s["threads"], s["cpu_pct"],
                 "%.0f" % s["offset"] if s["offset"] is not None else "-", s["visible"]),
              flush=True)
        time.sleep(15)

    pss = [s["pss_kb"] for s in samples if s["pss_kb"] > 0]
    thr = [s["threads"] for s in samples]
    offs = [s["offset"] for s in samples if s["offset"] is not None]
    rec("K01 进程全程存活", bool(pss), "%d 个有效样本" % len(pss))
    if len(pss) >= 2:
        growth = (pss[-1] - pss[0]) / max(pss[0], 1) * 100
        rec("K02 PSS 无持续增长（<30%%）", growth < 30,
            "%dK→%dK (%.1f%%)" % (pss[0], pss[-1], growth))
    else:
        rec("K02 PSS 样本不足", False)
    # 启动期与校时突发会短暂拉起线程池（实测 51→42，校时 42→46），不属于泄漏；
    # 判据用后 1/3 稳态极差 + 与预热基线对比，避免把瞬时峰值误判为增长。
    tail = thr[len(thr) // 2:] if thr else []
    warm = thr[3:min(10, len(thr))] or thr[:3]
    tail_ok = bool(tail) and max(tail) - min(tail) <= 5 and bool(warm) and max(tail) <= max(warm) + 5
    rec("K03 线程数稳态稳定（后1/3极差≤5）", tail_ok,
        "稳态 %d~%d，预热 %d~%d" % (min(tail) if tail else 0, max(tail) if tail else 0,
                                min(warm) if warm else 0, max(warm) if warm else 0))
    spread = (max(offs) - min(offs)) if len(offs) >= 2 else 0
    rec("K04 校时 offset 稳定（极差<3s）", spread < 3000,
        "%.0f~%.0fms 极差%.0fms" % (min(offs), max(offs), spread) if offs else "无样本")
    rec("K05 无 FATAL/ANR", not any(s["fatal"] for s in samples))
    rec("K06 悬浮窗全程可见", all(s["visible"] for s in samples),
        "%d/%d" % (sum(1 for s in samples if s["visible"]), len(samples)))

    out = {"minutes": args.minutes, "samples": samples, "results": R,
           "passed": sum(1 for r in R if r["pass"]),
           "failed": sum(1 for r in R if not r["pass"])}
    path = os.path.join(HERE, "_soak_results.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print("[K] %d/%d PASS → %s" % (out["passed"], len(R), path), flush=True)
    return 0 if out["failed"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
