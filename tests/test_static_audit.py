# -*- coding: utf-8 -*-
"""静态安全与无障碍审计（P2 缺口补齐，无需真机）。

检查项：
1. 广播保护：CmdReceiver 必须 exported=true 且 permission=DUMP（防普通应用伪造启停）
2. 无障碍：自绘 ClockView / 图标必须有 contentDescription
3. 对比度：关键颜色常量在浅底上的 WCAG 对比度需 ≥ 4.5:1
4. 动态注册接收器：必须 RECEIVER_NOT_EXPORTED
5. 敏感信息：源码不得硬编码密钥/令牌

这些是回归防护——防止后续改动把已修复的安全/无障碍问题改回去。
用法：python test_static_audit.py
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
R = []


def rec(name, ok, note=""):
    print(("[PASS] " if ok else "[FAIL] ") + name + "  " + note, flush=True)
    R.append((name, bool(ok)))


def read(path):
    p = os.path.join(ROOT, path)
    with open(p, encoding="utf-8") as f:
        return f.read()


def luminance(hexcolor):
    """相对亮度（WCAG）。hexcolor 形如 FFFFFFFF 或 FF1B2330（ARGB）"""
    h = hexcolor.lstrip("#")
    if len(h) == 8:
        h = h[2:]          # 去 alpha
    r, g, b = (int(h[i:i + 2], 16) / 255 for i in (0, 2, 4))

    def lin(c):
        return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4

    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)


def contrast(fg, bg):
    l1, l2 = luminance(fg), luminance(bg)
    return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)


def main():
    manifest = read("AndroidManifest.xml")
    # 1. 广播保护：CmdReceiver 有 DUMP 权限声明
    m = re.search(r"<receiver[^>]*android:name=\"\.CmdReceiver\"(.*?)/>", manifest, re.S)
    rec("S01 CmdReceiver 已声明", m is not None)
    if m:
        rec("S02 CmdReceiver exported=true", "exported=\"true\"" in m.group(1), m.group(1)[:80])
        rec("S03 CmdReceiver 受 DUMP 权限保护",
            "android.permission.DUMP" in m.group(1))

    # 2. 无障碍：自绘时钟与图标有 contentDescription
    clock = read("src/com/wb/msclock/ClockView.java")
    rec("S04 ClockView 设置 contentDescription",
        "setContentDescription" in clock)
    ui = read("src/com/wb/msclock/UiKit.java")
    rec("S05 图标设置 contentDescription",
        "setContentDescription" in ui)
    main_java = read("src/com/wb/msclock/MainActivity.java")
    rec("S06 关键图标带无障碍标签",
        "返回主界面" in main_java and "使用帮助" in main_java)

    # 3. 动态注册接收器安全标志
    svc = read("src/com/wb/msclock/FloatingClockService.java")
    rec("S07 动态接收器 RECEIVER_NOT_EXPORTED",
        "RECEIVER_NOT_EXPORTED" in svc)
    # 排除注释行后再查 TYPE_PHONE 实际代码（注释里说明"已移除"不算违规）
    svc_code = "\n".join(l for l in svc.splitlines() if not l.strip().startswith("//"))
    rec("S08 无已废弃的 TYPE_PHONE 悬浮窗分支",
        "TYPE_PHONE" not in svc_code)

    # 4. 对比度：浅底白卡上的关键文字色
    # 颜色值从源码实际常量提取，避免审计脚本与代码脱节
    main_src = read("src/com/wb/msclock/MainActivity.java")

    def color_const(name):
        m = re.search(r"\b" + name + r"\s*=\s*(0xFF[0-9A-Fa-f]{6})", main_src)
        return m.group(1)[2:] if m else None

    pairs = [
        ("SUB 次要文字", color_const("SUB"), "FFFFFFFF"),
        ("MUTED 更浅文字", color_const("MUTED"), "FFFFFFFF"),
        ("BLUE 主按钮文字", color_const("BLUE"), "FFFFFFFF"),
    ]
    pairs = [(n, f, b) for n, f, b in pairs if f]
    for name, fg, bg in pairs:
        c = contrast(fg, bg)
        rec("S·对比度 %s ≥4.5:1" % name, c >= 4.5, "%.2f:1" % c)

    # 5. 敏感信息：源码不硬编码密钥/token
    all_src = "".join(
        read("src/com/wb/msclock/" + f) for f in os.listdir(os.path.join(ROOT, "src/com/wb/msclock"))
        if f.endswith(".java"))
    secret_patterns = [r"api[_-]?key\s*=\s*[\"'][^\"']{16,}",
                       r"secret\s*=\s*[\"'][^\"']{16,}",
                       r"token\s*=\s*[\"'][^\"']{16,}"]
    found = []
    for pat in secret_patterns:
        found += re.findall(pat, all_src, re.I)
    rec("S09 源码无硬编码密钥/令牌", len(found) == 0, str(found[:3]))

    n = sum(1 for _, ok in R if ok)
    print("=== 总计 %d: PASS %d / FAIL %d ===" % (len(R), n, len(R) - n), flush=True)
    if len(R) != n:
        sys.exit(1)


if __name__ == "__main__":
    main()
