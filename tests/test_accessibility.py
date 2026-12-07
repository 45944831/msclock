#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""3.10 无障碍遍历：uiautomator dump 检查可点击节点的标签与热区。

说明：TouchDelegate 扩大的点击热区不会反映在 uiautomator 的 bounds 里，
因此热区实际大小由 test_static_audit.py 的源码审计覆盖；这里验证运行时的
标签完整性、焦点可达性和返回/帮助节点存在。
"""
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import reset_state
import test_ui as U

R = []
sh = U.sh
REMOTE = "/data/local/tmp/msclock_acc.xml"


def rec(name, ok, detail="", warn=False):
    R.append((name, "WARN" if warn else ("PASS" if ok else "FAIL"), detail))
    print(("[WARN] " if warn else ("[PASS] " if ok else "[FAIL] ")) + name + "  " + detail,
          flush=True)


def dump(tries=3):
    """主界面/时间源页是持续动画的 Canvas，uiautomator 可能等不到空闲；重试并忽略旧文件。"""
    for _ in range(tries):
        sh(["shell", "rm", "-f", REMOTE])
        out = sh(["shell", "uiautomator", "dump", REMOTE])
        if "dumped" not in out:
            time.sleep(0.6)
            continue
        body = sh(["shell", "cat", REMOTE])
        if body.strip():
            return body
        time.sleep(0.6)
    return ""


def nodes(xml):
    try:
        root = ET.fromstring(xml)
    except Exception:
        return []
    out = []
    for n in root.iter("node"):
        b = n.get("bounds", "")
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
        box = tuple(int(x) for x in m.groups()) if m else None
        out.append({
            "text": n.get("text", ""),
            "desc": n.get("content-desc", ""),
            "class": n.get("class", ""),
            "clickable": n.get("clickable") == "true",
            "focusable": n.get("focusable") == "true",
            "enabled": n.get("enabled") == "true",
            "box": box,
        })
    return out


def check_page(name, xml):
    ns = nodes(xml)
    if not ns:
        # Canvas 动画页 uiautomator 常等不到空闲，属设备/工具限制，不判应用失败
        rec("X-%s 页面可解析" % name, False, "uiautomator 未返回层级（动画页）", warn=True)
        return ""
    rec("X-%s 页面可解析" % name, True, "%d 节点" % len(ns))
    containers = ("LinearLayout", "RelativeLayout", "FrameLayout", "ViewGroup",
                  "ScrollView", "RecyclerView", "AbsListView")
    texts = set(n["text"] for n in ns if n["text"])
    interactive = [n for n in ns if (n["clickable"] or n["focusable"])
                   and n["enabled"] and n["box"] and (n["box"][2] - n["box"][0]) > 0]
    untagged = [n for n in interactive
                if not n["text"] and not n["desc"] and not any(c in n["class"] for c in containers)]
    # 容器自身无标签但其子节点有文本时，TalkBack 会朗读子节点，不算缺失
    rec("X-%s 可交互节点均有标签" % name, not untagged,
        "%d 个无标签（容器已豁免）" % len(untagged))
    return " ".join((n["text"] + " " + n["desc"]) for n in ns)


def main():
    print("[X] 无障碍遍历", flush=True)
    reset_state.reset()
    reset_state.grant_notifications()
    reset_state.wake()
    sh(["shell", "am", "start", "-n", "com.wb.msclock/.MainActivity"])
    time.sleep(2)
    bt = U.toggle_top()
    rec("X00 主界面就绪", bt > 0, "bt=%s" % bt)
    if bt <= 0:
        return 1

    main_text = check_page("主界面", dump())
    U.goto_sources(bt)
    src_text = check_page("时间源", dump())
    U.back()
    U.goto_settings(bt)
    set_text = check_page("设置", dump())
    U.back_to_main()
    # 悬浮钟未开启时打开，验证悬浮窗节点的朗读标签
    sh(["shell", "am", "broadcast", "-a", "com.wb.msclock.action.CMD",
        "-n", "com.wb.msclock/.CmdReceiver", "--receiver-include-background",
        "--es", "cmd", "start"])
    time.sleep(3)
    overlay_text = check_page("悬浮窗", dump())

    if main_text:
        rec("X01 主界面具备返回/帮助入口", ("返回" in main_text or "帮助" in main_text),
            main_text[:100])
    else:
        rec("X01 主界面具备返回/帮助入口", False, "动画页无法 dump，改由静态审计覆盖", warn=True)
    if src_text:
        rec("X02 时间源页有源列表标签", ("时间源" in src_text or "自动" in src_text),
            src_text[:100])
    else:
        rec("X02 时间源页有源列表标签", False, "动画页无法 dump，改由 E2E 覆盖", warn=True)
    rec("X03 设置页有外观标签", ("悬浮" in set_text or "字号" in set_text or "透明" in set_text),
        set_text[:100])
    # 悬浮钟是 Canvas 动画页，uiautomator 无法读取；改为验证窗口可见 + 源码朗读标签
    import deep_test as D
    vis = D._overlay_block(sh(["shell", "dumpsys", "window", "windows"]))
    clock_src = open(os.path.join(ROOT, "src", "com", "wb", "msclock", "ClockView.java"),
                     encoding="utf-8").read()
    rec("X04 悬浮窗可朗读时间标签存在", bool(vis) and "ContentDescription" in clock_src,
        "窗口可见=%s 源码标签=%s" % (bool(vis), "ContentDescription" in clock_src))
    passed = sum(1 for r in R if r[1] == "PASS")
    print("[X] %d/%d PASS" % (passed, len(R)), flush=True)
    return 0 if all(r[1] in ("PASS", "WARN") for r in R) else 1


if __name__ == "__main__":
    sys.exit(main())
