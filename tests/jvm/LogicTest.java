import com.wb.msclock.AppLogic;
import com.wb.msclock.TimeSyncPure;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.SSLException;

/**
 * A1-A12 抽离纯函数的 JVM 单测：不依赖 Android SDK / JUnit。
 * 覆盖跳钟 gap、DNS 缓存、异常翻译、NTP 中位、Date 采样决策、偏移回退、
 * 频偏保护、退避、几何钳制、热区计算等此前 0 测试引用的判定逻辑。
 */
public class LogicTest {
    static int pass, fail;

    static void check(String name, boolean cond) {
        if (cond) { pass++; System.out.println("  PASS " + name); }
        else { fail++; System.out.println("  FAIL " + name); }
    }

    static void near(String name, double got, double want, double tol) {
        check(name + " (got=" + got + ", want=" + want + ")",
                Math.abs(got - want) <= tol);
    }

    static void testWallGap() {
        // A1 正常：两对取中点；跳钟：只用后一对
        near("wallGap 正常取两对中点", TimeSyncPure.wallGap(1000, 100, 1004, 104), 900.0, 1e-9);
        near("wallGap 跳钟用跳变后一对", TimeSyncPure.wallGap(1000, 100, 2000, 1100), 900.0, 1e-9);
        near("wallGap 恰好 5ms 不判跳变", TimeSyncPure.wallGap(1000, 100, 1005, 105), 900.0, 1e-9);
        // 墙钟跳 6ms 但单调钟只前进 1ms：阈值 5 判跳变→只用后一对 w2-e2=905；
        // 阈值若被放大到 50 则不判跳变→取两对中点 ((1000+1006)/2)-((100+101)/2)=902.5
        near("wallGap 6ms 跳变敏感", TimeSyncPure.wallGap(1000, 100, 1006, 101), 905.0, 1e-9);
        near("wallGap 负向跳钟", TimeSyncPure.wallGap(2000, 1100, 1000, 100), 900.0, 1e-9);
        near("wallGap 单调钟正常前进", TimeSyncPure.wallGap(5000, 2000, 5001, 2001), 3000.0, 1e-9);
    }

    static void testDnsCache() {
        // A2 TTL 内命中、到期失效、age<0（重启）失效、无缓存失效
        check("DNS 缓存 TTL 内命中", TimeSyncPure.dnsCacheValid(5000, 1000, 600_000));
        check("DNS 缓存边界 age=0", TimeSyncPure.dnsCacheValid(1000, 1000, 600_000));
        check("DNS 缓存 TTL 到期失效", !TimeSyncPure.dnsCacheValid(601_000, 1000, 600_000));
        check("DNS 缓存 age<0 失效", !TimeSyncPure.dnsCacheValid(500, 1000, 600_000));
        check("DNS 无缓存不命中", !TimeSyncPure.dnsCacheValid(5000, -1, 600_000));
        check("DNS 失败有旧缓存回退", TimeSyncPure.dnsFallbackToStale(true));
        check("DNS 失败无缓存不回退", !TimeSyncPure.dnsFallbackToStale(false));
    }

    static void testErrText() {
        // A3 五类异常翻译 + 截断
        check("超时翻译", "连接超时".equals(TimeSyncPure.errText(new SocketTimeoutException())));
        check("域名解析翻译", "域名解析失败".equals(TimeSyncPure.errText(new UnknownHostException())));
        check("SSL 翻译", "SSL握手失败".equals(TimeSyncPure.errText(new SSLException("x"))));
        check("连接失败翻译", "连接失败".equals(TimeSyncPure.errText(new ConnectException())));
        check("其他 IOE 翻译", "网络错误".equals(TimeSyncPure.errText(new IOException())));
        String longMsg = new String(new char[100]).replace('\0', 'x');
        check("超长消息截断 40", TimeSyncPure.errText(new RuntimeException(longMsg)).length() == 40);
        check("短消息保留", "abc".equals(TimeSyncPure.errText(new RuntimeException("abc"))));
        check("无消息回退 toString", TimeSyncPure.errText(new RuntimeException()).length() > 0);
    }

    static void testNtpCombine() {
        // A4 奇数取中位、偶数取中间两值平均、rtt 取小、空返回 null、不改入参
        List<double[]> odd = new ArrayList<>();
        odd.add(new double[]{100, 10}); odd.add(new double[]{200, 20}); odd.add(new double[]{300, 30});
        double[] r1 = TimeSyncPure.combineNtpResults(odd);
        near("NTP 奇数取中位 offset", r1[0], 200, 1e-9);
        near("NTP 奇数取中位 rtt", r1[1], 20, 1e-9);
        check("NTP 合并不改入参顺序", odd.get(0)[0] == 100 && odd.get(2)[0] == 300);

        List<double[]> even = new ArrayList<>();
        even.add(new double[]{300, 30}); even.add(new double[]{100, 10});
        even.add(new double[]{200, 50}); even.add(new double[]{400, 40});
        double[] r2 = TimeSyncPure.combineNtpResults(even);
        near("NTP 偶数取中间两值平均", r2[0], 250, 1e-9);
        // 排序后中间两台为 [200,50] 与 [300,30]，rtt 取两者较小 =30
        near("NTP 偶数 rtt 取较小", r2[1], 30, 1e-9);

        check("NTP 空结果返回 null", TimeSyncPure.combineNtpResults(new ArrayList<double[]>()) == null);
        check("NTP null 入参返回 null", TimeSyncPure.combineNtpResults(null) == null);
        List<double[]> single = new ArrayList<>();
        single.add(new double[]{42, 7});
        near("NTP 单台", TimeSyncPure.combineNtpResults(single)[0], 42, 1e-9);
    }

    static void testDateSampling() {
        // A5 预算、收敛、缓存判定、兜底区间
        check("Date 预算 n<8 不触发", !TimeSyncPure.dateBudgetExceeded(7, 5000, 3200, 5000));
        check("Date 预算 n>=8 超预算", TimeSyncPure.dateBudgetExceeded(8, 3201, 3200, 5000));
        check("Date 预算 n>=8 未超预算", !TimeSyncPure.dateBudgetExceeded(8, 3000, 3200, 5000));
        check("Date 硬上限触发", TimeSyncPure.dateBudgetExceeded(3, 5001, 3200, 5000));
        check("Date 收敛满足", TimeSyncPure.dateConverged(6, false, 100, 120));
        check("Date 收敛样本不足", !TimeSyncPure.dateConverged(5, false, 100, 120));
        check("Date 收敛 allSame 不满足", !TimeSyncPure.dateConverged(6, true, 100, 120));
        check("Date 收敛交集偏大", !TimeSyncPure.dateConverged(6, false, 100, 200));
        check("Date 缓存跨度>1.5s", TimeSyncPure.dateCacheSuspected(true, 1600));
        check("Date 缓存跨度不足", !TimeSyncPure.dateCacheSuspected(true, 1400));
        check("Date 非 allSame 不算缓存", !TimeSyncPure.dateCacheSuspected(false, 3000));
        double[] fb = TimeSyncPure.dateFallbackInterval(100, 200, 50);
        near("Date 兜底中点减 gap", fb[0], 100, 1e-9);
        near("Date 兜底半宽", fb[1], 500, 1e-9);
        double[] fb2 = TimeSyncPure.dateFallbackInterval(100, 1400, 0);
        near("Date 兜底半宽取交集", fb2[1], 650, 1e-9);
    }

    static void testOfflineAndOffset() {
        // A6 offlineTotal、indexOf、offsetOf、probeIndexByName
        check("offlineTotal 全量", TimeSyncPure.offlineTotal(true, 17, 3) == 16);
        check("offlineTotal 快校", TimeSyncPure.offlineTotal(false, 17, 3) == 3);
        String[] names = {"taobao", "tmall", "ntp"};
        check("indexOf 命中", TimeSyncPure.indexOf("tmall", names) == 1);
        check("indexOf null", TimeSyncPure.indexOf(null, names) == -1);
        check("indexOf names=null", TimeSyncPure.indexOf("tmall", null) == -1);
        check("indexOf 未知", TimeSyncPure.indexOf("xx", names) == -1);

        String[] pn = {"taobao", "tmall"};
        double[] po = {100, 200};
        boolean[] pok = {true, false};
        check("offsetOf 失败回退0",
                TimeSyncPure.offsetOf(false, 999, "auto", names, pn, po, pok, 2) == 0);
        near("offsetOf auto", TimeSyncPure.offsetOf(true, 150, "auto", names, pn, po, pok, 2), 150, 1e-9);
        near("offsetOf null", TimeSyncPure.offsetOf(true, 150, null, names, pn, po, pok, 2), 150, 1e-9);
        check("offsetOf device", TimeSyncPure.offsetOf(true, 150, "device", names, pn, po, pok, 2) == 0);
        near("offsetOf 未知源回退综合", TimeSyncPure.offsetOf(true, 150, "xx", names, pn, po, pok, 2), 150, 1e-9);
        // tmall 在 pok 中为 false：指定源失败需回退综合值；taobao 为 true：返回该源偏移
        near("offsetOf 指定源成功", TimeSyncPure.offsetOf(true, 150, "taobao", names, pn, po, pok, 2), 100, 1e-9);
        near("offsetOf 指定源失败回退", TimeSyncPure.offsetOf(true, 150, "tmall", names, pn, po, pok, 2), 150, 1e-9);
        check("probeIndexByName 命中", TimeSyncPure.probeIndexByName(pn, 2, "taobao") == 0);
        check("probeIndexByName null", TimeSyncPure.probeIndexByName(pn, 2, null) == -1);
        check("probeIndexByName 未找到", TimeSyncPure.probeIndexByName(pn, 2, "ntp") == -1);
        String[] pnWithNull = {null, "tmall"};
        check("probeIndexByName 跳过 null 项",
                TimeSyncPure.probeIndexByName(pnWithNull, 2, "tmall") == 1);
    }

    static void testCacheAndOffset() {
        // A7/A8 缓存有效性、改钟检测、偏移回退、不确定度
        check("缓存有效", AppLogic.cacheValid(true, false, false, 1000, 86_400_000L));
        check("缓存源不一致", !AppLogic.cacheValid(false, false, false, 1000, 86_400_000L));
        check("缓存重启失效", !AppLogic.cacheValid(true, true, false, 1000, 86_400_000L));
        check("缓存改钟失效", !AppLogic.cacheValid(true, false, true, 1000, 86_400_000L));
        check("缓存 age<0 失效", !AppLogic.cacheValid(true, false, false, -1, 86_400_000L));
        check("缓存超 24h 失效", !AppLogic.cacheValid(true, false, false, 86_400_001L, 86_400_000L));
        // (4000-1000)-(1000-1000)=3000 > 2000 → 判为改钟
        check("clockChanged 超阈值", AppLogic.clockChanged(4000, 1000, 1000, 1000, 2000));
        check("clockChanged 阈值内", !AppLogic.clockChanged(1001, 1000, 1000, 1000, 2000));

        near("resolveOffset auto", AppLogic.resolveOffset("auto", 100, 200, true, 300.0), 100, 1e-9);
        near("resolveOffset key=null", AppLogic.resolveOffset(null, 100, 200, true, 300.0), 100, 1e-9);
        // device 的 autoOffset 由 TimeSync.offsetOf 提供（那里已返回 0），此处直接透传
        near("resolveOffset device", AppLogic.resolveOffset("device", 100, 200, true, 300.0), 100, 1e-9);
        near("resolveOffset 本轮成功", AppLogic.resolveOffset("taobao", 100, 200, true, 300.0), 200, 1e-9);
        near("resolveOffset 上次成功", AppLogic.resolveOffset("taobao", 100, 0, false, 300.0), 300, 1e-9);
        near("resolveOffset 全失败回退综合", AppLogic.resolveOffset("taobao", 100, 0, false, null), 100, 1e-9);

        check("resolveUnc device", AppLogic.resolveUnc("device", new double[0], 0, false, 0) == 0);
        near("resolveUnc auto 空", AppLogic.resolveUnc("auto", new double[0], 0, false, 0), 60, 1e-9);
        near("resolveUnc auto 中位×0.6",
                AppLogic.resolveUnc("auto", new double[]{100, 200, 300}, 3, false, 0), 120, 1e-9);
        check("resolveUnc auto 下限5", AppLogic.resolveUnc("auto", new double[]{1, 2}, 2, false, 0) >= 5);
        near("resolveUnc 单源成功", AppLogic.resolveUnc("taobao", new double[0], 0, true, 100), 100, 1e-9);
        near("resolveUnc 单源下限5", AppLogic.resolveUnc("taobao", new double[0], 0, true, 1), 5, 1e-9);
        near("resolveUnc 单源失败", AppLogic.resolveUnc("taobao", new double[0], 0, false, 0), 60, 1e-9);
    }

    static void testDrift() {
        // A9 样本门限、四重保护、平滑、重锚
        check("drift 样本 unc=0 拒绝", !AppLogic.driftSampleAcceptable(0));
        check("drift 样本 unc=500 接受", AppLogic.driftSampleAcceptable(500));
        check("drift 样本 unc>500 拒绝", !AppLogic.driftSampleAcceptable(501));
        check("drift guard 全满足", AppLogic.driftGuard(3, 120, 50, 10));
        check("drift guard 样本不足", !AppLogic.driftGuard(2, 120, 50, 10));
        check("drift guard 跨度不足", !AppLogic.driftGuard(3, 119, 50, 10));
        check("drift guard ppm 超限", !AppLogic.driftGuard(3, 120, 101, 10));
        check("drift guard 残差超限", !AppLogic.driftGuard(3, 120, 50, 16));
        near("drift smooth", AppLogic.driftSmooth(10, 20), 13, 1e-9);
        check("drift 重锚 >2ppm", AppLogic.driftReanchorNeeded(10, 12.1));
        check("drift 不重锚 =2ppm", !AppLogic.driftReanchorNeeded(10, 12));
    }

    static void testBackoffAndGeometry() {
        // A10/A11/A12 服务退避、几何钳制、缩放、热区
        check("服务退避 streak0", AppLogic.serviceBackoffMs(0) == 60_000);
        check("服务退避 streak1", AppLogic.serviceBackoffMs(1) == 60_000);
        check("服务退避 streak2", AppLogic.serviceBackoffMs(2) == 120_000);
        check("服务退避 streak3", AppLogic.serviceBackoffMs(3) == 300_000);
        check("服务退避 streak4", AppLogic.serviceBackoffMs(4) == 600_000);
        check("clamp 上限", AppLogic.clampCoord(100, 50) == 50);
        check("clamp 下限", AppLogic.clampCoord(-5, 50) == 0);
        check("clamp 区间内", AppLogic.clampCoord(30, 50) == 30);
        check("clamp maxX<0", AppLogic.clampCoord(30, -10) == 0);
        check("磁吸左边缘", AppLogic.snapToEdge(10, 1000, 60) == 0);
        check("磁吸右边缘", AppLogic.snapToEdge(980, 1000, 60) == 1000);
        check("磁吸中间不动", AppLogic.snapToEdge(500, 1000, 60) == 500);
        check("磁吸 maxX<阈值", AppLogic.snapToEdge(5, 30, 60) == 0);
        near("缩放受宽限制", AppLogic.maxScaleForScreen(1000, 2000, 500, 200, 8, 24), 1.984f, 0.01);
        near("缩放受高限制", AppLogic.maxScaleForScreen(2000, 1000, 500, 400, 8, 24), 2f, 0.01);
        near("缩放 byW/byH 均超上限取 2",
                AppLogic.maxScaleForScreen(10000, 10000, 100, 100, 8, 24), 2f, 1e-9);
        check("缩放 baseW<=0 回退上限", AppLogic.maxScaleForScreen(1000, 1000, 0, 100, 8, 24) == 2f);
        check("缩放 baseH<=0 回退上限", AppLogic.maxScaleForScreen(1000, 1000, 100, 0, 8, 24) == 2f);
        check("缩放下限 0.5", AppLogic.maxScaleForScreen(100, 100, 1000, 1000, 8, 24) >= 0.5f);

        String[] keys = {"device", "taobao", "ntp"};
        String[] all = AppLogic.buildAllKeys(keys);
        check("buildAllKeys auto 置首", "auto".equals(all[0]) && all.length == keys.length + 1);
        check("buildAllKeys 内容一致", "device".equals(all[1]) && "ntp".equals(all[3]));
        int[] hot = AppLogic.touchDelegateRect(100, 100, 120, 116, 48, 2);
        int side = hot[2] - hot[0];
        check("热区见方", side == hot[3] - hot[1]);
        check("热区 >=96px (48dp@2x)", side >= 96);
        int[] hot2 = AppLogic.touchDelegateRect(100, 100, 300, 116, 48, 2);
        check("大控件热区不缩小", hot2[2] - hot2[0] == 200);
    }

    public static void main(String[] args) {
        System.out.println("== LogicTest: A1-A12 抽离纯函数 ==");
        testWallGap();
        testDnsCache();
        testErrText();
        testNtpCombine();
        testDateSampling();
        testOfflineAndOffset();
        testCacheAndOffset();
        testDrift();
        testBackoffAndGeometry();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
