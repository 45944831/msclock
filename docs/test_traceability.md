# 需求—测试追踪矩阵

本矩阵把 README 中的功能承诺映射到可执行测试。`tests/test_traceability.py` 自动校验：
每个入口文件存在，且断言标识确实出现在测试中。新增功能时请同步更新本表。

| ID | 功能 / 需求 | 测试入口 | 断言标识 | 覆盖类型 |
|---|---|---|---|---|
| F01 | 主界面与悬浮钟显示完整毫秒 `HH:MM:SS.mmm` | `tests/jvm/TimeMathTest.java` | `3位毫秒补零` | JVM 单测 |
| F02 | 悬浮窗开关、权限拒绝后不崩溃 | `tests/test_perm.py` | `P01` | 真机 E2E |
| F03 | 悬浮窗拖动 / 长按关闭 / 单击打开应用 | `tests/test_gesture.py` | `G01` | 真机 E2E |
| F04 | 透明度、字号、主题色可调且生效 | `tests/test_appearance.py` | `A01` | 真机 E2E |
| F05 | 14 个时间源并行探测、离群降权、加权合成 | `tests/jvm/TimeMathTest.java` | `testSyncCoreState` | JVM 单测 |
| F06 | 各源真实响应结构契约（防接口静默改版） | `tests/jvm/TimeMathTest.java` | `testProtocolFixtures` | JVM fixture 回放 |
| F07 | 校时状态机分级文案、networkOk 语义 | `tests/jvm/TimeMathTest.java` | `testSyncCoreState` | JVM 单测 |
| F08 | 源健康度与指数退避、快校动态选源 | `tests/jvm/TimeMathTest.java` | `testBackoffAndPick` | JVM 单测 |
| F09 | 校时准确度、多源离散度收敛 | `tests/test_accuracy.py` | `M04` | 真机 E2E |
| F10 | 断网/恢复、失败原因分级与提示 | `tests/test_net.py` | `N09` | 真机 E2E |
| F11 | 广播 start/stop/reset 受 DUMP 权限保护 | `tests/test_broadcast_auth.py` | `B01` | 真机 E2E |
| F12 | 熄屏停止帧回调、亮屏补帧补校 | `tests/test_screen_state.py` | `S01` | 真机 E2E |
| F13 | 无障碍标签、焦点热区 ≥48dp | `tests/test_accessibility.py` | `X01` | 真机 E2E |
| F14 | 2.0 倍字体 / RTL / 深色模式不崩且可读 | `tests/test_display_modes.py` | `D01` | 真机 E2E |
| F15 | 30/60fps 与毫秒开关显示一致性 | `tests/test_display_modes.py` | `D05` | 真机 E2E |
| F16 | 冷启动、配置持久化、升级链配置不丢 | `tests/test_upgrade.py` | `U01` | 真机 E2E |
| F17 | 长稳内存 / 线程 / 精度漂移 | `tests/test_soak.py` | `K01` | 真机 E2E |
| F18 | Android 类行级覆盖 | `tests/test_android_coverage.py` | `C01` | JaCoCo 插桩 |
| F19 | 安全：无硬编码密钥、导出组件受权限保护 | `tests/test_static_audit.py` | `S09` | 静态审计 |
| F20 | 可复现构建与签名一致性 | `tests/test_repro_build.py` | `R01` | 构建校验 |
| F21 | 套件间状态隔离，不污染用户配置 | `tests/reset_state.py` | `reset` | 测试基建 |

## 未覆盖 / 人工项

| 需求 | 原因 |
|---|---|
| 系统时间跳变免疫（`date -s`） | 当前设备无 root，需降权后重跑 |
| Doze 强制空闲跳过快校 | 需 `dumpsys deviceidle force-idle` 权限 |
| 多机型 / 多 Android 版本矩阵 | 需设备农场 |
| TalkBack 主观朗读体验 | 需人工验收 |
