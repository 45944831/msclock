#!/bin/bash
# 纯 JVM 校时算法单测：不依赖 Android SDK / JUnit，任何 JDK 8+ 均可运行
set -e
cd "$(dirname "$0")"
OUT="classes"
rm -rf "$OUT" && mkdir -p "$OUT"

echo "==> 编译 TimeMath / TimeBase / TimeSyncCore / TimeSyncPure / AppLogic + 测试"
javac -encoding UTF-8 -d "$OUT" \
    ../../src/com/wb/msclock/TimeMath.java \
    ../../src/com/wb/msclock/TimeBase.java \
    ../../src/com/wb/msclock/Sources.java \
    ../../src/com/wb/msclock/TimeSyncCore.java \
    ../../src/com/wb/msclock/TimeSyncPure.java \
    ../../src/com/wb/msclock/AppLogic.java \
    TimeMathTest.java LogicTest.java FuzzTest.java

echo "==> 运行 TimeMathTest"
java -cp "$OUT" TimeMathTest
echo "==> 运行 LogicTest（A1-A12 抽离纯函数）"
java -cp "$OUT" LogicTest
echo "==> 运行 FuzzTest（B2 协议解析 fuzz）"
java -cp "$OUT" FuzzTest
