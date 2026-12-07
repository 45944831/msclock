#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""需求—测试追踪矩阵自动校验：矩阵中每个入口必须存在且含对应断言标识。"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DOC = os.path.join(ROOT, "docs", "test_traceability.md")

results = []


def rec(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + detail) if detail else ""))


def main():
    print("[T] 需求—测试追踪矩阵", flush=True)
    if not os.path.exists(DOC):
        rec("T00 矩阵文档存在", False, DOC)
        return 1
    rec("T00 矩阵文档存在", True)
    with open(DOC, encoding="utf-8") as f:
        text = f.read()
    rows = re.findall(
        r"^\|\s*(F\d+)\s*\|[^|]*\|\s*`([^`]+)`\s*\|\s*`([^`]+)`\s*\|",
        text, re.M)
    rec("T01 矩阵至少 20 条需求", len(rows) >= 20, "%d 条" % len(rows))
    missing = []
    for fid, path, marker in rows:
        full = os.path.join(ROOT, path)
        if not os.path.exists(full):
            missing.append("%s:%s(文件缺失)" % (fid, path))
            continue
        with open(full, encoding="utf-8", errors="ignore") as f:
            body = f.read()
        if marker not in body:
            missing.append("%s:%s 缺少 %s" % (fid, path, marker))
    rec("T02 全部入口与断言标识可定位", not missing, "; ".join(missing[:5]))
    print("[T] %d/%d PASS" % (sum(1 for r in results if r[1]), len(results)), flush=True)
    return 0 if all(r[1] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
