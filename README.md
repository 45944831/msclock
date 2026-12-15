# 毫秒悬浮时钟 · msclock

Android 悬浮窗毫秒时钟。走时按网络校时后的偏移锚定，可挂在桌面/任意应用之上，
支持 16 个时间源校准（含 GNSS 与系统网络时间）、外观调节与拖动位置记忆。

- 包名：`com.wb.msclock`
- 最低系统：Android 8.0（API 26），目标 API 33
- 安装包：[dist/毫秒悬浮时钟.apk](dist/毫秒悬浮时钟.apk)（versionCode 7 / versionName 1.6）
  SHA-256 `440ad8b0a9e7b462cc15f2c10c06c2504890ef5b7437e00bffbdcde926773a19`
  — 与 [GitHub Release v1.6](https://github.com/45944831/msclock/releases/tag/v1.6) 的
  `msclock-v1.6.apk` 为同一文件

![主界面](docs/screenshot.png)

## 功能

- **毫秒显示**：`HH:MM:SS.mmm`，Choreographer 单循环驱动，默认 30fps（可切 60fps）。
  可在设置中关闭毫秒进入**秒级省电模式**（停 vsync，每秒对齐唤醒一次，空闲 CPU 接近 0）。
- **多源校时**：淘宝 / 天猫 / 京东 / 美团 / 饿了么 / 唯品会 / 拼多多 / 哔哩哔哩 / 快手 /
  小红书 / 支付宝 / 12306 / 云闪付 / 阿里云 NTP 共 14 个网络源，外加 **GNSS 授时**（API 29+，
  室外微秒级、无需网络）与**系统网络时间**（API 33+）两个可选系统源，按不确定度加权合成；
  NTP 并行请求阿里云/腾讯/cn.ntp 取中位 offset，校验 rootDelay/rootDispersion/serverResponse，
  测时与调度全走单调钟，系统跳钟不污染校时结果；
  快校 3 源约 0.3s，全量约 2.6–3.4s（启动后 6s 自动补一轮），失败按 60s→10min 退避。
- **无网/异常可诊断**：校时前用 `NET_CAPABILITY_VALIDATED` 预检，无网直接给结论不发请求；
  全失败时按占比区分「未连接网络 / 域名解析失败 / SSL 握手失败 / 全部源超时」。
- **抗抖动与守时**：校时结果按 1/unc² 置信度融合（超 3σ 判为真实跳变直接采纳），
  毫秒位不随测量噪声跳动；用最近 8 次结果拟合晶振频偏，两次校时之间按 ppm 补偿走时。
- **源健康度**：每源记录成功率与精度画像，快校动态选最优 3 源，连续失败的源指数退避。
- **不受系统时间影响**：以 `elapsedRealtime` 锚定，手动改系统时间不会让悬浮钟跳变；
  校时缓存同样以单调钟计时有效期，小步改钟不会让过期缓存生效。
- **单源可选**：时间源页可指定某个平台，失败时回退该源上次成功偏移。
- **外观可调**：50%–200% 缩放（滑杆或双指捏合，按屏幕宽高自动封顶）、30%–100% 透明度、30/60fps。
- **位置记忆**：拖动即保存，越界实时钳制，松手靠近左右边缘自动磁吸；
  重启后位置/外观/时间源/手动微调均保留。
- **熄屏省电**：熄屏暂停渲染与周期校时，亮屏立即补一帧并补校（实测熄屏 0.0% CPU）。
- **权限自检**：悬浮窗权限被撤销后服务自动退出，不留假"运行中"状态。

## 使用

1. 安装后打开应用，点「开始悬浮时钟」，按提示授予「显示在其他应用上层」。
2. 悬浮窗可拖动；长按 1 秒关闭；单击打开应用。
3. 主界面可手动微调 ±ms；「时间源」切换平台；「悬浮窗设置」调大小/透明度/刷新率/毫秒开关。
4. 悬浮窗双指捏合缩放；拖动松手吸附边缘；长按 1 秒关闭。
5. 通知栏常驻通知可一键关闭。

## 构建

手工构建链（aapt2 + javac + d8 + zipalign + apksigner），不依赖 Gradle：

```bash
# 需要 Android SDK build-tools 34.0.0 / platforms/android-34 与 JDK 8+
ANDROID_SDK=/d/SDK bash build_apk.sh
```

产物输出到仓库上一级目录 `毫秒悬浮时钟.apk`（**不覆盖 `dist/` 下已发布的安装包**——
后者与 GitHub Release 同源，单独维护，用于覆盖升级与离线分发）。
首次构建会自动生成 `debug.keystore`；**升级安装必须沿用同一签名**，请自行备份该密钥库。

校时算法的纯 JVM 单测（无需 Android SDK / JUnit）：

```bash
bash tests/jvm/run_tests.sh     # 189 项算法断言 + 116 项判定纯函数 + 40009 例协议 fuzz
```

`TimeSyncPure`/`AppLogic` 把跳钟 gap、DNS 缓存、异常翻译、NTP 中位、Date 采样决策、
缓存有效性、频偏保护、退避与几何钳制等此前 0 测试引用的判定抽为纯函数，
生产代码与 JVM 测试共用同一份逻辑。核心 6 类行/分支覆盖均 100%。

无需真机的进一步校验：

```bash
python tests/test_mutation.py        # 变异测试：注入 10 个缺陷，验证单测能否捕获（10/10）
python tests/verify_release_asset.py v1.6 /path/to/apk  # 比对 Release asset 与本地 SHA256
```

无需真机的静态审计（安全 + 无障碍 + 对比度回归防护，12 项）：

```bash
python tests/test_static_audit.py
```

核心算法与判定类（`TimeMath`/`TimeBase`/`Sources`/`TimeSyncCore`/`TimeSyncPure`/`AppLogic`）
用 JaCoCo 插桩统计，行/分支/方法覆盖率均为 **100%**。
覆盖率报告为构建产物、不入库，在工作区（仓库上一级目录）生成：

```bash
# 1) 用 JaCoCo agent 跑一遍 JVM 测试并收集 exec
#    （agent 与 cli jar 路径按本机实际位置替换）
java -javaagent:jacocoagent.jar=destfile=cov.exec -cp classes TimeMathTest
java -javaagent:jacocoagent.jar=destfile=cov.exec,append=true -cp classes LogicTest
java -javaagent:jacocoagent.jar=destfile=cov.exec,append=true -cp classes FuzzTest
# 2) 生成 HTML/CSV/XML 报告
java -jar jacococli.jar report cov.exec --classfiles classes \
  --sourcefiles ../../src/com/wb/msclock --html ../coverage-report \
  --csv ../coverage-report/coverage.csv --xml ../coverage-report/coverage.xml
```

Android UI/服务类另用插桩 APK + 受 DUMP 保护的 `COVERAGE_DUMP` 广播导出 exec，
报告由 `tests/test_android_coverage.py` 生成到工作区 `coverage-report-android/`。

无需真机的支撑检查：

```bash
python tests/capture_fixtures.py   # 重新抓取 13 个 HTTP 源的真实响应样本（更新 golden fixture）
python tests/test_repro_build.py   # 两次构建内容级摘要一致 + 签名指纹一致
python tests/test_traceability.py  # docs/test_traceability.md 的需求—测试映射可定位
```

GitHub Actions（`.github/workflows/ci.yml`）在 push/PR 时自动跑单测、静态审计、追踪矩阵校验、
手工链构建 APK 与可复现构建校验。

## 真机测试

- 报告（按时间倒序，最新在前）：
  [docs/真机深度测试报告.md](docs/真机深度测试报告.md)（v1.4，132 项全量汇总）·
  [docs/真机深度测试报告_2026-11-14.md](docs/真机深度测试报告_2026-11-14.md)（v1.2，深度 27 项）·
  [docs/真机深度测试报告_2026-10-28.md](docs/真机深度测试报告_2026-10-28.md)（v1.1，优化前后对比）
- 脚本：[tests/](tests/)（OPPO PEYM00 / ColorOS 13 / Android 13 实测；截图断言 + dumpsys 校验）
- 全套驱动：`python tests/run_all.py` 顺序跑 18 个套件（另有 `test_soak.py` /
  `test_upgrade.py` / `test_repro_build.py` 可用 `--all` 纳入）；每套件前经 `reset_state.py` 用
  CmdReceiver 的 `reset` 广播清持久化状态（**不用 pm clear**——ColorOS 上会卡死 package manager），
  避免外观/位置持久化与权限弹窗造成套件间假失败。
- 新增专项：`test_accuracy.py`（校时准确度，读 logcat 的 `[ACCURACY] offset` 断言多轮结果稳定、
  多源离散度合理；设备墙钟相对网络源的绝对偏差及 PC−设备墙钟差仅作参考，不作判定）、
  `test_gesture.py`（sendevent 注入双指捏合/张开，补四大手势中唯一缺口）、
  `test_static_audit.py`（无需真机的安全/无障碍/对比度静态审计）。
- 本轮新增专项：`test_broadcast_auth.py`（构建无权限 APK 验证 DUMP 保护；ColorOS 安装卡死时
  降级为静态+阳性对照）、`test_screen_state.py`（熄屏停校时/亮屏恢复）、
  `test_accessibility.py`（uiautomator 标签遍历）、`test_display_modes.py`（RTL/深色/2x 缩放/30-60fps）、
  `test_soak.py`（可配置时长内存/线程/精度长稳）、`test_upgrade.py`（git tag 历史版本升级链）、
  `test_android_coverage.py`（Android 类行级覆盖）、
  `test_mutation.py`（变异测试，验证单测能捕获注入缺陷）、
  `verify_release_asset.py`（Release asset 与本地 APK 指纹比对）。
- 环境限制：系统时间跳变（`date -s`）与弱网源屏蔽（iptables）需 root；`test_gesture.py`
  需悬浮窗权限已授予。设备重启后 shell 可能降权（无法 grant/appops），需重新授权。
  Canvas 动画页 `uiautomator dump` 可能无层级，无障碍遍历以 WARN 记录并由静态审计补足。
- v1.6 实测（真机）：JVM 189/189、静态审计 12/12、追踪矩阵 3/3、可复现构建 3/3、
  广播 3 PASS+1 WARN（ColorOS 安装验证卡死，降级静态+阳性对照）、熄屏 6/6、
  无障碍 5 PASS+5 WARN（Canvas 动画页无 uiautomator 层级）、显示模式 6/6、
  Android 行级覆盖 7/7、10 分钟 soak 6/6、升级链 20/20、校时冒烟 5/5。
- 2026-12-09 可测性重构后（`TimeSyncPure`/`AppLogic` 抽离，线上行为不变）实测：
  JVM 189+116+40009 全通过、变异测试 10/10 变异被捕获、静态审计 12/12、
  追踪矩阵 3/3、Release 指纹 6/6。该轮为纯逻辑等价重构，**未复跑真机 E2E**；
  下次发版前需按 `python tests/run_all.py` 补齐全量真机回归。
- 历史基线（v1.1）：132 项检查，PASS 130 / WARN 2 / FAIL 0；
  深度 27/27、UI 32/32、校时网络 13/13（WARN 属 ColorOS OEM 策略与瞬时线程波动）。

自动化启停通道（需 shell/root，普通应用无权使用）：

```bash
adb shell am broadcast -a com.wb.msclock.action.CMD \
  -n com.wb.msclock/.CmdReceiver --receiver-include-background --es cmd start
adb shell am broadcast -a com.wb.msclock.action.CMD \
  -n com.wb.msclock/.CmdReceiver --receiver-include-background --es cmd stop
# reset：清空全部持久化状态并停服务，供测试套件做状态隔离
adb shell am broadcast -a com.wb.msclock.action.CMD \
  -n com.wb.msclock/.CmdReceiver --receiver-include-background --es cmd reset
```

## 权限说明

| 权限 | 用途 |
|---|---|
| `SYSTEM_ALERT_WINDOW` | 显示悬浮窗 |
| `FOREGROUND_SERVICE` / `POST_NOTIFICATIONS` | 常驻通知，保证后台走时 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 校时（仅访问上述时间源） |

无账号、无统计、无广告，不上传任何本地数据。

## 安全与隐私说明

**校时数据的性质**：本应用通过 HTTPS `Date` 响应头 / 公共时间戳接口 / UDP NTP 读取时间，
这些请求不携带任何账号或本地数据，响应只用于计算时间偏移；偏移只留在本地，不上传。

**NTP 的信任边界**：UDP NTP（含阿里云/腾讯/cn.ntp 公共服务器）**不带身份认证**，
同一网络内的攻击者理论上可伪造应答影响显示时间（RFC 8915 NTS 才是认证方案，本项目未接入，
因 Android 标准库无 NTS 支持）。缓解手段：

- 多源按中位/加权合成，单一源被污染影响有限；
- 校验 `stratum`、`rootDelay`、`rootDispersion`、`t3−t2` 等质量门限，离群源降权或剔除；
- 结果按置信度融合并做 3σ 跳变检测。

因此本应用适合日常看时与相对校准，**不应作为安全敏感场景（如证书/交易时序证据）的唯一时间基准**。

**第三方接口依赖**：淘宝/天猫/京东等时间源来自其公开 Web 接口的 `Date` 响应头，属非契约化端点，
随时可能变更或限制。应用内置源健康度与指数退避，单点失效会自动切换，不影响整体可用性；
全部网络源不可用时仍可用 GNSS（室外）或设备本地时间。

**签名密钥**：构建使用仓库内的 `debug.keystore`（口令 `android`，仅用于自签名分发），
该密钥**不纳入 git**（见 `.gitignore`），请自行备份——升级安装必须沿用同一密钥，否则会提示签名冲突。
正式分发建议改用自有 release 密钥：将 `build_apk.sh` 中 `KS` 指向你的 keystore，
并通过环境变量注入口令，不要把正式口令写进脚本或提交到仓库。

## 更新记录

见 [CHANGELOG.md](CHANGELOG.md)。
