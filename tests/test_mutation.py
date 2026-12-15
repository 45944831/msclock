#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B1 变异测试：对纯函数源码注入已知缺陷，验证 JVM 单测能否捕获。

做法：把 src 复制到临时目录，对目标源码做等价变异（如 > 改成 >=、
常量 0.7 改为 0.8），编译并运行单测。若测试仍全部通过，说明该判定
没有被断言锁死——变异存活，测试有效性不足。

不依赖真机；需要 JDK（javac/java）。用法：python tests/test_mutation.py
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src", "com", "wb", "msclock")
JVM = os.path.join(ROOT, "tests", "jvm")

# (名称, 源文件, 原片段, 变异片段) —— 每个变异对应一条真实判定
MUTANTS = [
    ("wallGap 跳钟阈值 5→50", "TimeSyncPure.java",
     "Math.abs(w2 - w1) > 5", "Math.abs(w2 - w1) > 50"),
    ("DNS TTL 用 <= 代替 <", "TimeSyncPure.java",
     "age < ttlMs", "age <= ttlMs"),
    ("errText 截断 40→400", "TimeSyncPure.java",
     "s.length() > 40", "s.length() > 400"),
    ("NTP 偶数取 max 代 min", "TimeSyncPure.java",
     "repRtt = Math.min(a[1], b[1]);", "repRtt = Math.max(a[1], b[1]);"),
    ("收敛门限 30→300", "TimeSyncPure.java",
     "high - low < 30", "high - low < 300"),
    ("缓存跨度 1500→15000", "TimeSyncPure.java",
     "spanMs > 1500", "spanMs > 15000"),
    ("退避服务 600000→60000", "AppLogic.java",
     "return 600_000;", "return 60_000;"),
    ("频偏平滑 0.7→0.9", "AppLogic.java",
     "oldPpm * 0.7 + fitPpm * 0.3", "oldPpm * 0.9 + fitPpm * 0.1"),
    ("热区 minPx 取整 round→floor 效果", "AppLogic.java",
     "Math.round(minDp * density)", "(int) (minDp * density) - 1"),
    ("device 偏移回退改综合值", "TimeSyncPure.java",
     'if ("device".equals(key)) return 0;', 'if ("device".equals(key)) return rOffset;'),
]


def run(cmd, cwd):
    p = subprocess.run(cmd, cwd=cwd, capture_output=True, timeout=120,
                       encoding="utf-8", errors="replace")
    return p.returncode, (p.stdout or "") + (p.stderr or "")


def main():
    print("[M] 变异测试（验证单测能否捕获注入缺陷）", flush=True)
    # 先确保基线测试通过
    rc, out = run(["bash", "run_tests.sh"], JVM)
    if rc != 0:
        print("  FAIL 基线单测未通过，无法进行变异测试\n" + out[-500:])
        return 1
    print("  PASS M00 基线单测通过", flush=True)

    survived = []
    killed = 0
    tmp = tempfile.mkdtemp(prefix="msclock-mut-")
    try:
        src_copy = os.path.join(tmp, "src")
        shutil.copytree(SRC, src_copy)
        tests_copy = os.path.join(tmp, "tests")
        shutil.copytree(JVM, tests_copy)
        # 清理上次编译产物
        shutil.rmtree(os.path.join(tests_copy, "classes"), ignore_errors=True)
        for name, filename, old, new in MUTANTS:
            target = os.path.join(src_copy, filename)
            with open(target, encoding="utf-8") as f:
                original = f.read()
            if original.count(old) != 1:
                # 变异点不唯一或不存在：跳过并记为无效，避免误判
                print("  WARN %s: 变异点匹配 %d 次，跳过" % (name, original.count(old)), flush=True)
                continue
            mutated = original.replace(old, new, 1)
            with open(target, "w", encoding="utf-8") as f:
                f.write(mutated)
            # 修改测试脚本的源码路径指向变异副本
            script = os.path.join(tests_copy, "run_tests.sh")
            with open(script, encoding="utf-8") as f:
                s = f.read()
            s2 = re.sub(r"\.\./\.\./src/com/wb/msclock",
                        src_copy.replace("\\", "/"), s)
            # 只跑 LogicTest 即可覆盖所有变异点；去掉另外两个测试加速
            s2 = re.sub(r'echo "==> 运行 TimeMathTest"\njava -cp "\$OUT" TimeMathTest\n', "", s2)
            s2 = re.sub(r'echo "==> 运行 FuzzTest.*\njava -cp "\$OUT" FuzzTest\n', "", s2)
            with open(script, "w", encoding="utf-8") as f:
                f.write(s2)
            rc, out = run(["bash", "run_tests.sh"], tests_copy)
            if rc != 0:
                killed += 1
                print("  PASS M:%s（变异被捕获）" % name, flush=True)
            else:
                survived.append(name)
                print("  FAIL M:%s（变异存活，测试未捕获）" % name, flush=True)
            # 还原源码
            with open(target, "w", encoding="utf-8") as f:
                f.write(original)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    total = killed + len(survived)
    print("[M] %d/%d 变异被捕获" % (killed, total), flush=True)
    if survived:
        print("  存活变异: " + "; ".join(survived), flush=True)
    return 0 if not survived else 1


if __name__ == "__main__":
    sys.exit(main())
