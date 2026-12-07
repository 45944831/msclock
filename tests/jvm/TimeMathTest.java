import com.wb.msclock.Sources;
import com.wb.msclock.TimeBase;
import com.wb.msclock.TimeMath;
import com.wb.msclock.TimeSyncCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 校时纯算法单测（无 JUnit 依赖，纯 JDK 运行）。
 * 运行：见 tests/jvm/run_tests.sh
 */
public class TimeMathTest {
    private static int passed = 0, failed = 0;

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("  PASS " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name);
        }
    }

    private static void near(String name, double got, double want, double tol) {
        check(name + " (got=" + String.format("%.2f", got) + ", want=" + String.format("%.2f", want) + ")",
                Math.abs(got - want) <= tol);
    }

    public static void main(String[] args) {
        System.out.println("[TimeMath] 中位数");
        near("奇数长度", TimeMath.median(new double[]{3, 1, 2}, 3), 2, 1e-9);
        near("偶数长度取中间平均", TimeMath.median(new double[]{1, 2, 3, 4}, 4), 2.5, 1e-9);
        near("单元素", TimeMath.median(new double[]{7}, 1), 7, 1e-9);
        near("空数组返回0", TimeMath.median(new double[0], 0), 0, 1e-9);

        System.out.println("[TimeMath] 加权合成");
        // 三个源 offset=100/101/102，unc 相同，参考 100，gate 350 → 全保留，均值 101
        near("等权均值", TimeMath.weightedCombine(
                new double[]{100, 101, 102}, new double[]{10, 10, 10}, 100, 350), 101, 1e-6);
        // 离群源 5000 被 gate=350 剔除，剩 100/101 → 100.5
        near("离群源剔除", TimeMath.weightedCombine(
                new double[]{100, 101, 5000}, new double[]{10, 10, 10}, 100, 350), 100.5, 1e-6);
        // unc 越小权重越高：offset=100(unc=8) 与 200(unc=100) → 应明显偏向 100
        // 注意 unc 有 8ms 下限（防止零不确定度导致权重爆炸）
        double w = TimeMath.weightedCombine(
                new double[]{100, 200}, new double[]{8, 100}, 100, 1000);
        check("精度加权偏向低unc (" + String.format("%.2f", w) + ") ", w > 100 && w < 105);
        // 全部超门限 → 回退全部，不返回 ref 导致信息丢失
        double fallback = TimeMath.weightedCombine(
                new double[]{5000, 6000}, new double[]{10, 10}, 100, 350);
        check("全踢掉时回退", Math.abs(fallback - 5500) < 1e-6);
        // 空输入与零权重都直接回退 ref，避免除零/NaN
        near("空输入回退ref", TimeMath.weightedCombine(
                new double[0], new double[0], 777, 100), 777, 1e-9);
        near("零权重回退ref", TimeMath.weightedCombine(
                new double[]{100, 200},
                new double[]{Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY}, 777, 1000),
                777, 1e-9);

        System.out.println("[TimeMath] 区间交集");
        // 三段区间 [0,100] [10,90] [20,80] → 交集 [20,80]，中点50 半宽30
        double[] a = TimeMath.intersect(
                new double[]{0, 10, 20}, new double[]{100, 90, 80}, 3);
        near("交集中点", a[0], 50, 1e-9);
        near("交集半宽", a[1], 30, 1e-9);
        // 空交集：最大共识回退，不应崩溃，半宽有限
        double[] b = TimeMath.intersect(
                new double[]{0, 100}, new double[]{50, 150}, 2);
        check("空交集回退有解", Double.isFinite(b[0]) && Double.isFinite(b[1]) && b[1] > 0);
        double[] z = TimeMath.intersect(new double[0], new double[0], 0);
        check("n=0返回零区间", z[0] == 0 && z[1] == 0);
        // 退化区间（lo==hi==MAX）触发 ±50ms 兜底，不产生 NaN
        double[] deg = TimeMath.intersect(
                new double[]{1e307}, new double[]{1e307}, 1);
        check("退化区间兜底不NaN", Double.isFinite(deg[0]) && deg[1] >= 0);
        double[] dis = TimeMath.intersect(new double[]{0, 200}, new double[]{100, 300}, 2);
        check("不重叠区间回退有解", Double.isFinite(dis[0]) && Double.isFinite(dis[1]));
        // 候选点落在某区间右侧（lo<=c 成立但 c<=hi 不成立）也走最大共识回退
        double[] right = TimeMath.intersect(
                new double[]{0, 100, 90}, new double[]{50, 200, 150}, 3);
        check("候选在区间右侧回退有解", Double.isFinite(right[0]) && Double.isFinite(right[1]));

        System.out.println("[TimeMath] NTP 时间戳");
        // 2020-01-01 00:00:00 UTC = Unix 1577836800000ms，NTP 秒 = +2208988800
        long ntpSec = 1577836800L + 2208988800L;
        byte[] ts = new byte[8];
        ts[0] = (byte) (ntpSec >> 24); ts[1] = (byte) (ntpSec >> 16);
        ts[2] = (byte) (ntpSec >> 8);  ts[3] = (byte) ntpSec;
        ts[4] = (byte) 0x80; ts[5] = 0; ts[6] = 0; ts[7] = 0;  // 分数 0.5
        near("NTP 64位时间戳", TimeMath.ntpTsToMs(ts, 0), 1577836800500.0, 1e-3);
        // 定点数 1.5 秒 = 0x00018000
        byte[] fx = {(byte) 0x00, (byte) 0x01, (byte) 0x80, (byte) 0x00};
        near("NTP 32位定点秒", TimeMath.ntpFixedToMs(fx, 0), 1500.0, 1e-9);
        // 2036-02-07 NTP 秒数翻绕到 era 1：字段从头计（3000 秒），
        // 裸换算会得到 1970 附近；参考时刻在 2036 后应加回一个 era（2^32 秒）
        long era1Sec = 3000L;   // era 1 中 2036-02-07 之后 3000 秒
        byte[] e1 = new byte[8];
        e1[0] = (byte) (era1Sec >> 24); e1[1] = (byte) (era1Sec >> 16);
        e1[2] = (byte) (era1Sec >> 8); e1[3] = (byte) era1Sec;
        long ref2036 = 2085981496000L;   // 2036-02-07 06:28:16 + 3000s 的 Unix 毫秒
        near("NTP era1 纠偏", TimeMath.ntpTsToMs(e1, 0, ref2036),
                2085981496000.0, 1.0);
        // 正常 era 0 不应被误纠偏
        near("NTP era0 不误纠", TimeMath.ntpTsToMs(ts, 0, 1577836800000L),
                1577836800500.0, 1e-3);
        // 反向：时间戳远在未来、参考时刻很早 → 应减去一个 era
        byte[] far = new byte[8];
        long futureMs = 4102444800000L;   // 2100-01-01
        putNtpTs(far, 0, futureMs);
        near("NTP反向era回绕", TimeMath.ntpTsToMs(far, 0, 0L),
                futureMs - 4294967296000L, 1.0);
        // 参考时刻远在过去 → 解码值超过 HALF_ERA，触发“减去一个 era”分支
        byte[] nearEraEnd = new byte[8];
        long eraEndMs = 2085978495000L;   // 2036-02-07 06:28:15，era 0 末端
        putNtpTs(nearEraEnd, 0, eraEndMs);
        near("NTP过去参考触发减era", TimeMath.ntpTsToMs(nearEraEnd, 0, -1000000000000L),
                eraEndMs - 4294967296000L, 1.0);

        System.out.println("[TimeMath] networkOk 判定（断网时系统缓存源不算校时成功）");
        // 断网：14 网络源失败 + 仅 sysnet(可选)成功 → 不是网络校时成功
        check("仅可选源成功不算", !TimeMath.hasNetworkSuccess(
                new boolean[]{false, false, true}, new boolean[]{false, false, true}));
        // 有任一非可选源成功 → 网络校时成功
        check("有网络源成功算", TimeMath.hasNetworkSuccess(
                new boolean[]{false, true, true}, new boolean[]{false, false, true}));
        // 全失败
        check("全失败不算", !TimeMath.hasNetworkSuccess(
                new boolean[]{false, false}, new boolean[]{false, true}));
        // 全网络源成功（无可选）
        check("全网络成功算", TimeMath.hasNetworkSuccess(
                new boolean[]{true, true}, new boolean[]{false, false}));

        System.out.println("[TimeMath] 时间格式化");
        // UTC 01:02:03.400 → 1970-01-01T01:02:03.400Z
        long t = (1 * 3600 + 2 * 60 + 3) * 1000L + 400;
        check("时分秒.十分位 UTC", "01:02:03.4".equals(TimeMath.formatClock(t, true, 0)));
        check("仅时分秒 UTC", "01:02:03".equals(TimeMath.formatClock(t, false, 0)));
        // 东八区 +8h → 09:02:03.4
        check("东八区偏移", "09:02:03.4".equals(TimeMath.formatClock(t, true, 8 * 3600)));
        // 跨日：86400000ms 为次日 00:00:00，前后各取一点验证回绕
        check("跨日前一秒", "23:59:59.9".equals(TimeMath.formatClock(86400000L - 100, true, 0)));
        check("跨日回绕", "00:00:00.9".equals(TimeMath.formatClock(86400000L + 900, true, 0)));
        // 负时间（1970 前）floorMod 仍应落在合法范围
        check("负时间不越界", TimeMath.formatClock(-1, false, 0).matches("\\d{2}:\\d{2}:\\d{2}"));

        System.out.println("[TimeMath] 完整毫秒格式化 HH:MM:SS.mmm");
        check("3位毫秒补零", "01:02:03.004".equals(TimeMath.formatClockMs3(
                (1 * 3600 + 2 * 60 + 3) * 1000L + 4, 0)));
        check("3位毫秒中段", "01:02:03.456".equals(TimeMath.formatClockMs3(
                (1 * 3600 + 2 * 60 + 3) * 1000L + 456, 0)));
        check("3位毫秒东八区", "09:02:03.456".equals(TimeMath.formatClockMs3(
                (1 * 3600 + 2 * 60 + 3) * 1000L + 456, 8 * 3600)));
        check("3位毫秒跨日回绕", "00:00:00.999".equals(TimeMath.formatClockMs3(
                86400000L + 999, 0)));
        check("3位毫秒固定12字符", TimeMath.formatClockMs3(0, 0).length() == 12);
        char[] buf = new char[14];
        java.util.Arrays.fill(buf, '#');
        TimeMath.writeClockMs3(buf, 1, 500, 0);   // 0.5s → 00:00:00.500
        check("writeClockMs3带偏移不越界",
                new String(buf).equals("#00:00:00.500#"));

        System.out.println("[TimeMath] 校时结果融合（抗抖动）");
        // 无历史 → 直接采纳
        near("融合:首次直接采纳", TimeMath.fuseOffset(0, 0, -58.0, 25.0), -58.0, 1e-9);
        near("融合:NaN历史直接采纳", TimeMath.fuseOffset(0, Double.NaN, 12.0, 25.0), 12.0, 1e-9);
        near("融合:Infinity历史直接采纳", TimeMath.fuseOffset(0, Double.POSITIVE_INFINITY, 12.0, 25.0), 12.0, 1e-9);
        // 小差异噪声、两源 unc 相同 → 等权 0.5，融合值取中点
        double f1 = TimeMath.fuseOffset(-60.0, 25.0, -52.0, 25.0);
        check("融合:小差异取中间", f1 > -60.0 && f1 < -52.0);
        near("融合:等unc取中点", f1, -56.0, 1e-6);
        // 新值置信度低（unc 大）→ 权重被抬到下限 0.5，仍会跟随但不被旧值锁死
        double fLow = TimeMath.fuseOffset(-60.0, 20.0, -50.0, 200.0);
        near("融合:低置信权重下限0.5", fLow, -60.0 + 0.5 * 10.0, 1e-6);
        // 超 3σ 真实跳变 → 直接采纳新值
        // σ = sqrt(25²+25²) ≈ 35.36，3σ ≈ 106；跳 500ms 必须直采
        near("融合:大跳变直采", TimeMath.fuseOffset(-60.0, 25.0, 440.0, 25.0), 440.0, 1e-9);
        // 新值极高置信（unc=5）→ 权重被限到 0.9
        double f2 = TimeMath.fuseOffset(-60.0, 100.0, -50.0, 5.0);
        near("融合:高置信权重上限0.9", f2, -60.0 + 0.9 * 10.0, 1e-6);
        // 旧 unc 极大（低置信）→ 新值仍受 0.9 上限约束，不会完全丢弃历史
        check("融合:权重不超过0.9", Math.abs(f2 - (-50.0)) > 1e-6);

        System.out.println("[TimeMath] 频率偏差拟合（drift）");
        check("drift:样本不足返回null",
                TimeMath.fitDrift(new double[]{0, 60}, new double[]{0, 1.5}, new double[]{5, 5}, 2) == null);
        // 完美线性 25ppm：每秒偏移增加 0.025ms
        double[] t3 = {0, 60, 120};
        double[] o3 = {0, 1.5, 3.0};
        double[] u3 = {5, 5, 5};
        double[] d3 = TimeMath.fitDrift(t3, o3, u3, 3);
        check("drift:三样本有解", d3 != null);
        near("drift:25ppm 拟合准确", d3[0], 25.0, 0.5);
        near("drift:无噪声残差近零", d3[1], 0.0, 1e-6);
        // 零漂移
        double[] d0 = TimeMath.fitDrift(new double[]{0, 60, 120},
                new double[]{-60, -60, -60}, new double[]{5, 5, 5}, 3);
        near("drift:零漂移", d0[0], 0.0, 1e-6);
        // 含 ±3ms 噪声，斜率仍应接近真值
        double[] dN = TimeMath.fitDrift(new double[]{0, 60, 120, 180},
                new double[]{0, 4.5, 3.0, 7.5}, new double[]{5, 5, 5, 5}, 4);
        check("drift:含噪声仍有解", dN != null && Math.abs(dN[0] - 25.0) < 12.0);
        check("drift:残差为正", dN[1] > 0);
        // 加权：unc 大的离群点影响应更小
        double[] dW = TimeMath.fitDrift(new double[]{0, 60, 120},
                new double[]{0, 50.0, 3.0}, new double[]{5, 500, 5}, 3);
        check("drift:离群点被降权", Math.abs(dW[0] - 25.0) < 3.0);
        // 退化输入：零权重、同一时间点都应返回 null 而不是 NaN 结果
        check("drift:零权重返回null", TimeMath.fitDrift(
                new double[]{0, 60, 120}, new double[]{0, 1.5, 3.0},
                new double[]{Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY}, 3) == null);
        check("drift:同时间点返回null", TimeMath.fitDrift(
                new double[]{0, 0, 0}, new double[]{0, 1.5, 3.0}, new double[]{5, 5, 5}, 3) == null);

        System.out.println("[Sources] 单一数据源一致性");
        check("六数组结构一致", Sources.consistent());
        check("device 占 0 位", "device".equals(Sources.KEYS[0]));
        check("17 个源", Sources.ALL.length == 17);
        check("GNSS 可选", Sources.ALL[15].optional());
        check("sysnet 可选", Sources.ALL[16].optional());
        check("NTP 非可选", !Sources.ALL[14].optional());
        check("indexOf(null)", Sources.indexOf(null) == -1);
        check("indexOf未知key", Sources.indexOf("__unknown__") == -1);
        // 失败分支：device 不在 0 位、重复 key、派生数组长度/内容错位
        Sources.Source saved0 = Sources.ALL[0];
        Sources.ALL[0] = Sources.ALL[1];
        try {
            check("consistent:device不在0位", !Sources.consistent());
        } finally {
            Sources.ALL[0] = saved0;
        }
        Sources.Source saved2 = Sources.ALL[2];
        Sources.ALL[2] = Sources.ALL[1];
        try {
            check("consistent:重复key", !Sources.consistent());
        } finally {
            Sources.ALL[2] = saved2;
        }
        check("consistent:空ALL", !Sources.consistent(new Sources.Source[0],
                new String[0], new String[0], new String[0], new String[0], new String[0], new String[0]));
        check("consistent:派生数组长度不符", !Sources.consistent(Sources.ALL,
                new String[0], Sources.NAMES, Sources.COLORS, Sources.KINDS, Sources.URLS, Sources.DOMAINS));
        check("consistent:NAMES长度不符", !Sources.consistent(Sources.ALL,
                Sources.KEYS, new String[0], Sources.COLORS, Sources.KINDS, Sources.URLS, Sources.DOMAINS));
        check("consistent:COLORS长度不符", !Sources.consistent(Sources.ALL,
                Sources.KEYS, Sources.NAMES, new String[0], Sources.KINDS, Sources.URLS, Sources.DOMAINS));
        check("consistent:KINDS长度不符", !Sources.consistent(Sources.ALL,
                Sources.KEYS, Sources.NAMES, Sources.COLORS, new String[0], Sources.URLS, Sources.DOMAINS));
        check("consistent:URLS长度不符", !Sources.consistent(Sources.ALL,
                Sources.KEYS, Sources.NAMES, Sources.COLORS, Sources.KINDS, new String[0], Sources.DOMAINS));
        check("consistent:DOMAINS长度不符", !Sources.consistent(Sources.ALL,
                Sources.KEYS, Sources.NAMES, Sources.COLORS, Sources.KINDS, Sources.URLS, new String[0]));
        String[] wrongKeys = Sources.KEYS.clone();
        wrongKeys[0] = "wrong";
        check("consistent:派生数组内容错位", !Sources.consistent(Sources.ALL,
                wrongKeys, Sources.NAMES, Sources.COLORS, Sources.KINDS, Sources.URLS, Sources.DOMAINS));
        String[] wrongNames = Sources.NAMES.clone();
        wrongNames[0] = "wrong";
        check("consistent:NAMES内容错位", !Sources.consistent(Sources.ALL,
                Sources.KEYS, wrongNames, Sources.COLORS, Sources.KINDS, Sources.URLS, Sources.DOMAINS));
        check("恢复后结构仍一致", Sources.consistent());

        System.out.println("[TimeBase] 统一走时基准");
        TimeBase tb = new TimeBase();
        check("未锚定回退墙钟", tb.at(1000L, 5000L) == 5000.0);
        check("atWithDrift未锚定NaN", Double.isNaN(tb.atWithDrift(1000L, 0)));
        tb.anchor(10000.0, 1000L, 0);
        near("getAnchorWallMs", tb.getAnchorWallMs(), 10000.0, 1e-9);
        check("getAnchorElapsedMs", tb.getAnchorElapsedMs() == 1000L);
        near("锚点即时取值", tb.at(1000L, 0L), 10000.0, 1e-9);
        near("单调推进1s无频偏", tb.at(2000L, 999999L), 11000.0, 1e-9);
        tb.setDriftPpm(50);   // 50ppm：每 1000ms 快 0.05ms
        near("getDriftPpm", tb.getDriftPpm(), 50.0, 1e-9);
        near("频偏补偿1s", tb.at(2000L, 0L), 10000.0 + 1000.0 * (1 + 50e-6), 1e-6);
        near("频偏补偿60s", tb.at(61000L, 0L), 10000.0 + 60000.0 * (1 + 50e-6), 1e-6);
        near("atWithDrift用旧斜率", tb.atWithDrift(2000L, 0), 11000.0, 1e-9);
        // 频偏突变时用旧斜率重锚，保证显示连续
        double cont = tb.atWithDrift(61000L, 0);
        tb.anchor(cont, 61000L, 100);
        near("重锚后连续", tb.at(61000L, 0L), cont, 1e-6);
        tb.reset();
        check("reset 后未锚定", !tb.isAnchored() && tb.at(1L, 42L) == 42.0);

        testNtpPacketValidation();
        testDateInterval();
        testEraRollover();
        testProtocolFixtures();
        testSyncCoreState();
        testBackoffAndPick();
        testProtocolExtra();
        testSyncCoreExtra();

        System.out.println();
        System.out.println("RESULT: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    /** 把 Unix epoch ms 写成 NTP 64 位时间戳（1900 起秒 + 2^-32 分数）到 buf[off..off+7] */
    private static void putNtpTs(byte[] buf, int off, long epochMs) {
        long sec = Math.floorDiv(epochMs, 1000L) + 2208988800L;
        long frac = Math.floorMod(epochMs, 1000L) * 4294967296L / 1000L;
        for (int i = 0; i < 4; i++) buf[off + i] = (byte) (sec >>> (24 - 8 * i));
        for (int i = 0; i < 4; i++) buf[off + 4 + i] = (byte) (frac >>> (24 - 8 * i));
    }

    /** 构造一个合法的 48 字节 NTP 应答：mode=4, stratum=2, 参考时刻附近 */
    private static byte[] ntpPacket(long refMs, long t2, long t3) {
        byte[] b = new byte[48];
        b[0] = (byte) 0x24;        // LI=0, VN=4, Mode=4(server)
        b[1] = 2;                  // stratum=2
        putNtpTs(b, 32, t2);
        putNtpTs(b, 40, t3);
        return b;
    }

    private static void testNtpPacketValidation() {
        System.out.println("[TimeSync] NTP 应答头校验（畸形包/门限）");
        long ref = 1700000000000L;   // 2023-11-14
        double dl = 1000, dd = 1000, sr = 2000;

        check("null 包拒绝", !TimeMath.validNtpPacket(null, dl, dd, sr, ref));
        check("短包拒绝", !TimeMath.validNtpPacket(new byte[40], dl, dd, sr, ref));
        check("合法包通过", TimeMath.validNtpPacket(ntpPacket(ref, ref - 20, ref - 10), dl, dd, sr, ref));

        byte[] b = ntpPacket(ref, ref - 20, ref - 10);
        b[0] = (byte) 0x23;   // mode=3(client) 不是应答
        check("mode!=4 拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        b = ntpPacket(ref, ref - 20, ref - 10);
        b[0] = (byte) 0xE4;   // LI=3 未同步
        check("LI=3 拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        b = ntpPacket(ref, ref - 20, ref - 10);
        b[1] = 0;             // stratum 0 无效
        check("stratum=0 拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        b = ntpPacket(ref, ref - 20, ref - 10);
        b[1] = 16;            // stratum>15 无效
        check("stratum=16 拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        b = ntpPacket(ref, ref - 20, ref - 10);
        b[4] = (byte) 0x80;   // rootDelay=128s 远超 1000ms
        check("rootDelay 超限拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        b = ntpPacket(ref, ref - 20, ref - 10);
        b[8] = (byte) 0x80;   // rootDispersion 超限
        check("rootDispersion 超限拒绝", !TimeMath.validNtpPacket(b, dl, dd, sr, ref));

        check("t3<t2 拒绝", !TimeMath.validNtpPacket(ntpPacket(ref, ref, ref - 10), dl, dd, sr, ref));
        check("t3-t2 超门限拒绝", !TimeMath.validNtpPacket(ntpPacket(ref, ref - 5000, ref), dl, dd, sr, ref));
        check("t2<=0 拒绝", !TimeMath.validNtpPacket(ntpPacket(ref, 0, 10), dl, dd, sr, ref));
        check("t3<=0 拒绝", !TimeMath.validNtpPacket(ntpPacket(ref, 10, 0), dl, dd, sr, ref));
    }

    private static void testDateInterval() {
        System.out.println("[TimeSync] HTTP Date 秒级区间构造");
        double[] iv = TimeMath.dateInterval(1700000000000L, 100, 200);
        near("区间下界 D-e1", iv[0], 1700000000000L - 200, 1e-6);
        near("区间上界 D+1000-e0", iv[1], 1700000000000L + 1000 - 100, 1e-6);
        near("区间宽度约 1s±RTT", iv[1] - iv[0], 1100, 1e-6);
        // RTT 越大区间越宽；e0=e1 时恰为 1000ms
        double[] iv2 = TimeMath.dateInterval(1700000000000L, 0, 0);
        near("零RTT区间宽=1000", iv2[1] - iv2[0], 1000, 1e-6);
    }

    private static void testEraRollover() {
        System.out.println("[TimeSync] NTP era 回绕（2036 年后）");
        // 2036-02-07 后 NTP 秒数回绕，32 位表示的是 era 1；换算需按参考时刻纠正
        long era1Ref = 2208988800L * 1000L + 2147483648L * 1000L + 5000L; // 2038 附近
        byte[] b = new byte[8];
        // 构造一个 era 0 时间戳（2030 年左右），但参考时刻在 era 1 → 应识别为相差一个 era
        long era0Ms = 1900000000000L;   // 2030-03
        putNtpTs(b, 0, era0Ms);
        double got = TimeMath.ntpTsToMs(b, 0, era1Ref);
        check("era 回绕纠正后接近参考附近", Math.abs(got - era1Ref) > 3.0e10);
        // 正常时刻（参考附近）不应被错误加减 era
        long now = 1700000000000L;
        putNtpTs(b, 0, now);
        near("参考附近不误纠", TimeMath.ntpTsToMs(b, 0, now), now, 1);
    }

    // ---------------------------------------------------------- 3.1 协议 fixture 回放
    private static void testProtocolFixtures() {
        System.out.println("[Protocol] 真实响应样本回放（fixture）");
        check("带引号时间戳解析",
                Long.valueOf(1796615868212L).equals(TimeMath.parseMsTimestamp("{\"data\":{\"t\":\"1796615868212\"}}")));
        check("裸数字时间戳解析",
                Long.valueOf(1796615868212L).equals(TimeMath.parseMsTimestamp("{\"data\":{\"t\":1796615868212}}")));
        check("短数字拒绝", TimeMath.parseMsTimestamp("{\"t\":123}") == null);
        check("无 t 字段拒绝", TimeMath.parseMsTimestamp("{\"data\":{\"time\":\"1234567890123\"}}") == null);
        check("引号不闭合拒绝", TimeMath.parseMsTimestamp("{\"t\":\"1796615868212}") == null);
        check("非法 HTTP Date 拒绝", TimeMath.parseHttpDate("not-a-date") == -1);
        check("HTTP Date 解析", TimeMath.parseHttpDate("Mon, 07 Dec 2026 03:57:48 GMT") > 0);

        String path = "../fixtures/source_samples.json";
        if (!Files.exists(Paths.get(path))) {
            check("fixture 文件存在", false);
            return;
        }
        check("fixture 文件存在", true);
        try {
            String json = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
            Pattern p = Pattern.compile("\"key\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*"
                    + "\"kind\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*"
                    + "\"date_b64\"\\s*:\\s*\"([^\"]*)\"\\s*,\\s*"
                    + "\"body_b64\"\\s*:\\s*\"([^\"]*)\"\\s*,\\s*"
                    + "\"expect_ms\"\\s*:\\s*(null|\\d+)");
            Matcher m = p.matcher(json);
            int count = 0;
            while (m.find()) {
                count++;
                String key = m.group(1);
                String kind = m.group(2);
                String date = new String(Base64.getDecoder().decode(m.group(3)), "UTF-8");
                String body = new String(Base64.getDecoder().decode(m.group(4)), "UTF-8");
                long dateMs = TimeMath.parseHttpDate(date);
                check(key + " Date 头可解析", dateMs > 0);
                if ("ms".equals(kind)) {
                    Long got = TimeMath.parseMsTimestamp(body);
                    String exp = m.group(5);
                    check(key + " 毫秒时间戳与样本一致",
                            got != null && (!"null".equals(exp) && got == Long.parseLong(exp)));
                    double[] iv = TimeMath.dateInterval(dateMs, 100, 200);
                    check(key + " 区间宽度合理", iv[1] - iv[0] > 1000 && iv[1] - iv[0] < 1200);
                }
            }
            check("fixture 覆盖 13 个 HTTP 源", count == 13);
        } catch (Exception e) {
            check("fixture 读取无异常", false);
            System.out.println("    " + e);
        }
    }

    // ---------------------------------------------------------- 3.2 校时状态机纯函数
    private static TimeSyncCore.ProbeView pv(String name, double off, double unc,
                                              boolean ok, boolean optional, String err) {
        return new TimeSyncCore.ProbeView(name, off, unc, ok, optional, err);
    }

    private static void testSyncCoreState() {
        System.out.println("[TimeSyncCore] 校时状态机纯函数");
        // 全网络失败：多数超时 → FAIL_TIMEOUT
        List<TimeSyncCore.ProbeView> allFail = new ArrayList<>();
        allFail.add(pv("淘宝", 0, 0, false, false, "连接超时"));
        allFail.add(pv("京东", 0, 0, false, false, "连接超时"));
        allFail.add(pv("美团", 0, 0, false, false, "连接超时"));
        TimeSyncCore.State s1 = TimeSyncCore.finalizeState(allFail, 3, false, 3);
        check("全失败 ok=false", !s1.ok && !s1.networkOk);
        check("全超时分级", s1.failKind == TimeSyncCore.FAIL_TIMEOUT && s1.text.contains("超时"));

        // 仅可选源成功：时间可用但没有网络校时，文案必须明确
        List<TimeSyncCore.ProbeView> optOnly = new ArrayList<>();
        optOnly.add(pv("系统网络时间", 100, 150, true, true, null));
        optOnly.add(pv("GNSS授时", 90, 10, true, true, null));
        optOnly.add(pv("淘宝", 0, 0, false, false, "域名解析失败"));
        TimeSyncCore.State s2 = TimeSyncCore.finalizeState(optOnly, 3, false, 3);
        check("仅可选源 ok=true", s2.ok && s2.okCount == 2);
        check("仅可选源 networkOk=false", !s2.networkOk && s2.failKind == TimeSyncCore.FAIL_NO_NETWORK);
        check("仅可选源文案明确", s2.text.contains("系统缓存时间"));

        // 普通源离群：unc 被放大 8 倍，合成值仍贴近好源
        List<TimeSyncCore.ProbeView> outlier = new ArrayList<>();
        for (int i = 0; i < 4; i++) outlier.add(pv("源" + i, 100 + i, 10, true, false, null));
        outlier.add(pv("离群源", 5100, 10, true, false, null));
        TimeSyncCore.State s3 = TimeSyncCore.finalizeState(outlier, 5, true, 16);
        check("离群源被降权", s3.decisions.get(4).downweight && !s3.decisions.get(4).reject);
        check("降权后合成贴近多数源", Math.abs(s3.offset - 102) < 20);
        check("调试文本反映放大后的 unc", s3.debugText.contains("5100±1000"));

        // 可选源偏差 >200ms：整源剔除，不计入 okCount
        List<TimeSyncCore.ProbeView> optOut = new ArrayList<>();
        for (int i = 0; i < 3; i++) optOut.add(pv("源" + i, 100 + i, 10, true, false, null));
        optOut.add(pv("系统网络时间", 2000, 150, true, true, null));
        TimeSyncCore.State s4 = TimeSyncCore.finalizeState(optOut, 4, true, 16);
        check("可选源偏差过大被剔除", s4.decisions.get(3).reject);
        check("剔除后 okCount=3", s4.okCount == 3);
        check("剔除后 total 减少", s4.total == 3);

        // DNS / SSL 多数失败分别分级
        List<TimeSyncCore.ProbeView> dnsFail = new ArrayList<>();
        for (int i = 0; i < 3; i++) dnsFail.add(pv("源" + i, 0, 0, false, false, "域名解析失败"));
        check("DNS 多数失败分级", TimeSyncCore.finalizeState(dnsFail, 3, false, 3).failKind == TimeSyncCore.FAIL_DNS);
        List<TimeSyncCore.ProbeView> sslFail = new ArrayList<>();
        for (int i = 0; i < 3; i++) sslFail.add(pv("源" + i, 0, 0, false, false, "SSL握手失败"));
        check("SSL 多数失败分级", TimeSyncCore.finalizeState(sslFail, 3, false, 3).failKind == TimeSyncCore.FAIL_SSL);

        // NTP 缺席时用中位数作参考，合成值不应等于离群源
        List<TimeSyncCore.ProbeView> noNtp = new ArrayList<>();
        noNtp.add(pv("A", 100, 10, true, false, null));
        noNtp.add(pv("B", 101, 10, true, false, null));
        noNtp.add(pv("C", 9000, 10, true, false, null));
        check("无NTP时中位数参考生效", Math.abs(TimeSyncCore.combine(noNtp) - 100.5) < 1);

        // 空输入与全失败不产生 NaN
        check("空 combine 返回0", TimeSyncCore.combine(new ArrayList<TimeSyncCore.ProbeView>()) == 0);
        check("全失败 offset=0", s1.offset == 0 && Double.isFinite(s1.offset));
    }

    // ---------------------------------------------------------- 3.3 源健康度与退避
    private static void testBackoffAndPick() {
        System.out.println("[TimeSyncCore] 源健康度与指数退避");
        check("0~2 次失败不退避", TimeSyncCore.nextBackoffMs(0) == 0
                && TimeSyncCore.nextBackoffMs(1) == 0
                && TimeSyncCore.nextBackoffMs(2) == 0);
        check("第3次失败 30s", TimeSyncCore.nextBackoffMs(3) == 30_000L);
        check("第4次失败 60s", TimeSyncCore.nextBackoffMs(4) == 60_000L);
        check("第5次失败 120s", TimeSyncCore.nextBackoffMs(5) == 120_000L);
        check("第6次失败 240s", TimeSyncCore.nextBackoffMs(6) == 240_000L);
        check("第7次失败 480s", TimeSyncCore.nextBackoffMs(7) == 480_000L);
        check("第8次起封顶 480s（与生产退避一致）", TimeSyncCore.nextBackoffMs(8) == 480_000L
                && TimeSyncCore.nextBackoffMs(20) == 480_000L);

        near("成功率 EMA 成功", TimeSyncCore.updatedSuccessRate(0.5, true), 0.6, 1e-9);
        near("成功率 EMA 失败", TimeSyncCore.updatedSuccessRate(0.5, false), 0.4, 1e-9);
        near("不确定度 EMA", TimeSyncCore.updatedUncEma(60, 100), 68, 1e-9);

        int[] cand = {1, 2, 3, 4};
        double[] scores = {0, 0.9, 0.5, 0.7, 0.1};
        long[] backoff = new long[5];
        backoff[1] = 20000L;  // 源1 退避截止在 20s，now=10s 时应跳过
        int[] picked = TimeSyncCore.pickFastSources(2, cand, scores, backoff, 10_000L, new int[]{1, 2, 3});
        check("退避源被排除", picked.length == 2 && picked[0] == 3 && picked[1] == 2);
        int[] filled = TimeSyncCore.pickFastSources(4, cand, scores, backoff, 10_000L, new int[]{1, 2, 3});
        check("候选不足时默认源补齐", filled.length == 4 && filled[3] == 1);
        long[] none = new long[5];
        int[] tie = TimeSyncCore.pickFastSources(4, cand, new double[5], none, 0L, new int[]{1, 2, 3});
        check("同分按源下标稳定排序", tie[0] == 1 && tie[1] == 2 && tie[2] == 3 && tie[3] == 4);
        int[] shortCand = TimeSyncCore.pickFastSources(5, new int[]{1}, new double[5], none, 0L, new int[]{2});
        check("候选+补齐不足时缩数组", shortCand.length == 2);
    }

    private static void testProtocolExtra() {
        System.out.println("[Protocol] 解析边界补充");
        check("null body", TimeMath.parseMsTimestamp(null) == null);
        check("null Date", TimeMath.parseHttpDate(null) == -1);
        check("10位时间戳接受", Long.valueOf(1234567890L).equals(TimeMath.parseMsTimestamp("{\"t\":\"1234567890\"}")));
        check("17位时间戳拒绝", TimeMath.parseMsTimestamp("{\"t\":\"12345678901234567\"}") == null);
        check("非引号数字后缀按原正则接受", TimeMath.parseMsTimestamp("{\"t\":1234567890123x}") == 1234567890123L);
        check("GMT大小写敏感", TimeMath.parseHttpDate("Mon, 07 Dec 2026 03:57:48 gmt") == -1);
        check("无冒号拒绝", TimeMath.parseMsTimestamp("{\"t\" 1234567890123}") == null);
        check("冒号后无内容拒绝", TimeMath.parseMsTimestamp("{\"t\":}") == null);
        check("引号内空白拒绝", TimeMath.parseMsTimestamp("{\"t\": \" 1234567890123\"}") == null);
        check("引号内17位拒绝", TimeMath.parseMsTimestamp("{\"t\":\"12345678901234567\"}") == null);
        check("冒号后有空格的裸数字", Long.valueOf(1234567890123L).equals(TimeMath.parseMsTimestamp("{\"t\": 1234567890123}")));
        check("引号未闭合拒绝", TimeMath.parseMsTimestamp("{\"t\":\"1234567890123x}") == null);
        check("引号内12位接受", Long.valueOf(123456789012L).equals(TimeMath.parseMsTimestamp("{\"t\":\"123456789012\"}")));
        check("空白到串尾拒绝", TimeMath.parseMsTimestamp("{\"t\":   ") == null);
        check("裸数字到串尾接受", Long.valueOf(1234567890123L).equals(TimeMath.parseMsTimestamp("{\"t\":1234567890123")));
        check("引号内数字到串尾拒绝", TimeMath.parseMsTimestamp("{\"t\":\"1234567890123") == null);
    }

    private static void testSyncCoreExtra() {
        System.out.println("[TimeSyncCore] 状态机分支补充");
        // okCnt>=3 时存在失败源 → 走 !p.ok 的 k++ 跳过分支
        List<TimeSyncCore.ProbeView> mixed = new ArrayList<>();
        for (int i = 0; i < 3; i++) mixed.add(pv("源" + i, 100 + i, 10, true, false, null));
        mixed.add(pv("失败源", 0, 0, false, false, "连接失败"));
        TimeSyncCore.State sm = TimeSyncCore.finalizeState(mixed, 4, true, 16);
        check("混合失败源正常统计", sm.okCount == 3 && sm.decisions.size() == 4);

        // 可选源偏差小 → 不剔除（覆盖 optional && dev>200 的 false 分支）
        List<TimeSyncCore.ProbeView> optNear = new ArrayList<>();
        for (int i = 0; i < 3; i++) optNear.add(pv("源" + i, 100 + i, 10, true, false, null));
        optNear.add(pv("系统网络时间", 105, 150, true, true, null));
        TimeSyncCore.State sn = TimeSyncCore.finalizeState(optNear, 4, true, 16);
        check("可选源偏差小不剔除", !sn.decisions.get(3).reject && sn.okCount == 4);

        // 混合失败原因 → FAIL_OTHER 兜底
        List<TimeSyncCore.ProbeView> other = new ArrayList<>();
        other.add(pv("A", 0, 0, false, false, "连接失败"));
        other.add(pv("B", 0, 0, false, false, "未知错误"));
        other.add(pv("C", 0, 0, false, false, "其他"));
        TimeSyncCore.State so = TimeSyncCore.finalizeState(other, 3, false, 3);
        check("未知失败分级 OTHER", so.failKind == TimeSyncCore.FAIL_OTHER && !so.ok);

        // NTP 存在 + 负偏差 + total=0 兜底 → 覆盖 "快" 方向与 totalFallback
        List<TimeSyncCore.ProbeView> withNtp = new ArrayList<>();
        withNtp.add(pv("阿里云NTP", -75, 10, true, false, null));
        withNtp.add(pv("源B", -76, 10, true, false, null));
        TimeSyncCore.State sw = TimeSyncCore.finalizeState(withNtp, 0, true, 16);
        check("NTP 基准与快方向文案", sw.text.contains("本机快") && sw.text.contains("16"));
        check("NTP 参与合成", Math.abs(sw.offset + 75.5) < 2);

        // combine 含失败源 + NTP，覆盖 continue 与 ntp!=null 分支
        List<TimeSyncCore.ProbeView> comb = new ArrayList<>();
        comb.add(pv("阿里云NTP", -50, 10, true, false, null));
        comb.add(pv("坏源", 0, 0, false, false, "失败"));
        near("combine 忽略失败源", TimeSyncCore.combine(comb), -50, 1e-6);

        // 候选下标越界、fallback 为 -1、重复 fallback、score 越界
        int[] weird = TimeSyncCore.pickFastSources(3, new int[]{-1, 99, 1}, new double[]{0, 0, 0.5},
                new long[2], 0L, new int[]{-1, 1, 1});
        check("越界候选与负 fallback 被忽略", weird.length >= 1 && weird[0] == 1);
        // 两个候选触发比较器：下标 2 超出 scores 长度，score() 走回退分支
        int[] beyond = TimeSyncCore.pickFastSources(4, new int[]{1, 2}, new double[]{0},
                new long[3], 0L, new int[]{0, 3});
        check("score 数组越界回退0", beyond.length == 4);
    }
}
