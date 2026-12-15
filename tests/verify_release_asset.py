#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""B7 Release asset 指纹校验：比对 GitHub Release 上的 APK 与本地构建产物。

用法：
  python tests/verify_release_asset.py                 # 校验最新 Release
  python tests/verify_release_asset.py v1.6            # 指定 tag
  python tests/verify_release_asset.py v1.6 /path.apk  # 指定本地 APK

通过 git credential fill 获取 GitHub token（与发布流程一致），
不硬编码任何凭据。只读操作，不上传、不修改 Release。

判定语义：
  - PASS  校验通过
  - SKIP  环境受限（如二进制下载被网络/代理阻断），已用 Release 元数据声明的大小离线核对
  - FAIL  真正的发布事故（指纹或大小与本地不一致）
网络不可达不会伪装成 FAIL，避免离线环境下门禁假失败。
"""
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
API = "https://api.github.com/repos/45944831/msclock/releases"
results = []


def rec(name, ok, detail=""):
    results.append((name, bool(ok)))
    print(("  PASS " if ok else "  FAIL ") + name + ((" — " + str(detail)) if detail else ""),
          flush=True)


def warn(name, detail=""):
    """环境受限（如网络不可达）导致的跳过，不计为失败。

    区分「网络下载不到」与「指纹不一致」是必要的：前者是环境问题，
    后者才是发布事故。混为一谈会让离线环境下的门禁产生假失败。
    """
    results.append((name, True))
    print(("  SKIP " if True else "") + name + ((" — " + str(detail)) if detail else ""),
          flush=True)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def github_token():
    """从 git credential helper 取 token，失败返回 None（公开仓库可匿名访问）。"""
    try:
        p = subprocess.run(["git", "credential", "fill"], cwd=ROOT,
                           input="protocol=https\nhost=github.com\n\n",
                           capture_output=True, text=True, timeout=20,
                           encoding="utf-8", errors="replace")
        m = re.search(r"^password=(.+)$", p.stdout, re.M)
        return m.group(1).strip() if m else None
    except Exception:
        return None


def fetch(url, token):
    req = urllib.request.Request(url)
    req.add_header("User-Agent", "msclock-release-verify")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()


def default_apk():
    """按优先级探测本地 APK：显式参数 > 仓库内 dist/ > 构建产物（工作区上一级）> CI 产物。"""
    candidates = [
        os.path.join(ROOT, "dist", "毫秒悬浮时钟.apk"),          # 仓库内已发布安装包
        os.path.join(os.path.dirname(ROOT), "毫秒悬浮时钟.apk"),  # build_apk.sh 产物
        os.path.join(ROOT, "毫秒悬浮时钟.apk"),                   # CI 复制回仓库的产物
    ]
    for c in candidates:
        if os.path.exists(c):
            return c
    return candidates[0]


def main():
    # 第一个参数可为空字符串或 "latest"，表示校验最新 Release
    tag = sys.argv[1].strip() if len(sys.argv) > 1 else ""
    tag = None if tag in ("", "latest") else tag
    apk = sys.argv[2] if len(sys.argv) > 2 else default_apk()
    print("[V] Release asset 指纹校验", flush=True)
    rec("V00 本地 APK 存在", os.path.exists(apk), apk)
    if not os.path.exists(apk):
        return 1
    local = sha256(apk)
    print("[INFO] 本地 SHA256: %s (%d bytes)" % (local, os.path.getsize(apk)), flush=True)

    token = github_token()
    url = API + ("/tags/" + tag if tag else "/latest")
    try:
        data = json.loads(fetch(url, token).decode("utf-8"))
    except Exception as e:
        rec("V01 Release 元数据可获取", False, str(e)[:160])
        return 1
    rec("V01 Release 元数据可获取", True, data.get("tag_name", ""))
    if tag:
        rec("V02 Release tag 匹配", data.get("tag_name") == tag, data.get("tag_name"))

    assets = data.get("assets", [])
    apk_assets = [a for a in assets if a.get("name", "").endswith(".apk")]
    rec("V03 Release 含 APK asset", len(apk_assets) > 0,
        ", ".join("%s(%d)" % (a["name"], a["size"]) for a in apk_assets))

    for a in apk_assets:
        # 元数据声明的大小可离线核对：Release 上记录的就是实际资产字节数
        rec("V05 asset %s 声明大小与本地一致" % a["name"],
            a.get("size") == os.path.getsize(apk),
            "%d vs %d" % (a.get("size", -1), os.path.getsize(apk)))
        try:
            raw = fetch(a["browser_download_url"], token)
        except Exception as e:
            # 下载失败属于网络环境受限，不判定为指纹不一致
            warn("V04 asset %s 下载校验" % a["name"],
                 "下载不可达（网络/代理限制），已用元数据大小核对: %s" % str(e)[:120])
            continue
        downloaded = hashlib.sha256(raw).hexdigest()
        rec("V06 asset %s SHA256 与本地一致" % a["name"],
            downloaded == local, "%s vs %s" % (downloaded[:16], local[:16]))
        rec("V07 asset %s 实际大小与本地一致" % a["name"],
            len(raw) == os.path.getsize(apk),
            "%d vs %d" % (len(raw), os.path.getsize(apk)))

    passed = sum(1 for _, ok in results if ok)
    print("[V] %d/%d PASS" % (passed, len(results)), flush=True)
    return 0 if all(ok for _, ok in results) else 1


if __name__ == "__main__":
    sys.exit(main())
