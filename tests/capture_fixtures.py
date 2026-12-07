#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""抓取时间源真实响应，生成 tests/fixtures/source_samples.json（golden fixture）。

用途：把非契约化端点的响应结构固化下来。JVM 单测读取本文件回放解析，
源接口改版导致字段变化时立刻失败，不再依赖公网与真机。

脱敏：只保存响应头 Date 与响应体前 512 字节；body 以 base64 存储，避免
JSON 转义问题。样本中不含 Cookie/Set-Cookie/认证信息。
"""
import base64
import datetime
import json
import os
import re
import ssl
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "tests", "fixtures", "source_samples.json")

# 与 Sources.ALL 保持一致；kind=ms 的接口返回毫秒时间戳，其余用 HTTP Date 头
SOURCES = [
    ("taobao", "ms", "https://h5api.m.taobao.com/h5/mtop.common.getTimestamp/1.0/?jsv=2.5.1&appKey=12574478&t=%d&sign=1"),
    ("tmall", "ms", "https://h5api.m.tmall.com/h5/mtop.common.getTimestamp/1.0/?jsv=2.5.1&appKey=12574478&t=%d&sign=1"),
    ("jd", "date", "https://api.m.jd.com/api?appid=publicUseApi"),
    ("meituan", "date", "https://www.meituan.com/"),
    ("eleme", "date", "https://www.ele.me/"),
    ("vip", "date", "https://www.vip.com/"),
    ("pdd", "date", "https://mobile.yangkeduo.com/"),
    ("bili", "date", "https://www.bilibili.com/"),
    ("kuaishou", "date", "https://www.kuaishou.com/"),
    ("xhs", "date", "https://www.xiaohongshu.com/"),
    ("alipay", "date", "https://my.alipay.com/"),
    ("rail", "date", "https://www.12306.cn/index/"),
    ("unionpay", "date", "https://www.unionpayintl.com/"),
]

UA_MB = ("Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) "
         "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1")
UA_PC = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
         "(KHTML, like Gecko) Chrome/124.0 Safari/537.36")


def b64(text):
    if text is None:
        return ""
    return base64.b64encode(text.encode("utf-8", "replace")).decode("ascii")


def capture(key, kind, url):
    final_url = (url % int(datetime.datetime.now().timestamp() * 1000)
                 if "%d" in url else url)
    req = urllib.request.Request(
        final_url,
        headers={"User-Agent": UA_MB if kind == "ms" else UA_PC,
                 "Accept": "*/*"})
    ctx = ssl.create_default_context()
    with urllib.request.urlopen(req, timeout=8, context=ctx) as resp:
        date = resp.headers.get("Date")
        raw = resp.read(512)
    body = raw.decode("utf-8", "replace")
    expect = None
    if kind == "ms":
        m = re.search(r'"t"\s*:\s*"?(\d{10,16})"?', body)
        expect = int(m.group(1)) if m else None
    return {
        "key": key,
        "kind": kind,
        "date_b64": b64(date),
        "body_b64": b64(body),
        "expect_ms": expect,
        "captured_ok": bool(date) and (kind != "ms" or expect is not None),
    }


def main():
    samples = []
    for key, kind, url in SOURCES:
        try:
            rec = capture(key, kind, url)
            print("%-10s %-5s ok=%s" % (key, kind, rec["captured_ok"]))
        except Exception as ex:
            rec = {"key": key, "kind": kind, "date_b64": "", "body_b64": "",
                   "expect_ms": None, "captured_ok": False,
                   "error": "%s: %s" % (type(ex).__name__, str(ex)[:120])}
            print("%-10s %-5s ERR %s" % (key, kind, rec["error"]))
        samples.append(rec)
    doc = {
        "captured_at": datetime.datetime.now().astimezone().isoformat(),
        "captured_by": "tests/capture_fixtures.py",
        "note": "真实公网响应样本；仅保留 Date 头与响应体前 512 字节；body 为 base64(UTF-8)",
        "sources": samples,
    }
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, indent=2)
        f.write("\n")
    ok = sum(1 for s in samples if s["captured_ok"])
    print("已写入 %s：%d/%d 源抓取成功" % (OUT, ok, len(samples)))
    return 0 if ok >= 10 else 2


if __name__ == "__main__":
    sys.exit(main())
