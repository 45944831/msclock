package com.wb.msclock;

import java.util.ArrayList;
import java.util.List;

/**
 * TimeSync 中的判定纯函数集合：不依赖任何 Android API，可在 JVM 上直接单测。
 *
 * <p>这些函数是从 TimeSync 的采样流程中抽出的判定/换算逻辑。TimeSync 只负责
 * Android/网络 I/O，并把原始数值交给这里计算，保证「测试覆盖的就是线上同一份逻辑」。
 */
public final class TimeSyncPure {
    private TimeSyncPure() { }

    /**
     * 墙钟−单调钟 gap 的成对采样换算（A1）。
     * 若两次墙钟采样间隙发生跳钟（|w2−w1|>5ms），只用跳变后的 (w2,e2) 一对，
     * 避免用跳变前的 e 污染 gap；正常时取两对中点抵消残余偏差。
     */
    public static double wallGap(long w1, long e1, long w2, long e2) {
        if (Math.abs(w2 - w1) > 5) return w2 - e2;
        return (w1 + w2) / 2.0 - (e1 + e2) / 2.0;
    }

    /**
     * NTP DNS 缓存是否命中（A2）。缓存条目带单调钟时间戳，TTL 到期后重解析；
     * age<0（重启后单调钟回退）与 age>=TTL 都视为失效。
     */
    public static boolean dnsCacheValid(long now, long cachedAt, long ttlMs) {
        if (cachedAt < 0) return false;
        long age = now - cachedAt;
        return age >= 0 && age < ttlMs;
    }

    /**
     * DNS 解析失败时的决策（A2）：有旧缓存则回退旧地址保证可用性，否则抛异常。
     * 返回 true 表示可回退。
     */
    public static boolean dnsFallbackToStale(boolean hasCached) {
        return hasCached;
    }

    /** 把异常翻译成用户可读的失败原因（A3），超长消息截断到 40 字符。 */
    public static String errText(Throwable t) {
        if (t instanceof java.net.SocketTimeoutException) return "连接超时";
        if (t instanceof java.net.UnknownHostException) return "域名解析失败";
        if (t instanceof javax.net.ssl.SSLException) return "SSL握手失败";
        if (t instanceof java.net.ConnectException) return "连接失败";
        if (t instanceof java.io.IOException) return "网络错误";
        String s = String.valueOf(t.getMessage() != null ? t.getMessage() : t.toString());
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    /**
     * NTP 多服务器结果的合成（A4）：入参为每台服务器的 [offsetMono, rtt]，
     * 按 offset 排序后取中位；偶数台取中间两台平均，rtt 取较小者。
     * 返回 [offMono, repRtt]；无结果返回 null。不修改入参。
     */
    public static double[] combineNtpResults(List<double[]> results) {
        if (results == null || results.isEmpty()) return null;
        List<double[]> sorted = new ArrayList<>(results);
        sorted.sort((a, b) -> Double.compare(a[0], b[0]));
        int sz = sorted.size();
        double offMono, repRtt;
        if ((sz & 1) == 1) {
            double[] mid = sorted.get(sz / 2);
            offMono = mid[0];
            repRtt = mid[1];
        } else {
            double[] a = sorted.get(sz / 2 - 1), b = sorted.get(sz / 2);
            offMono = (a[0] + b[0]) / 2.0;
            repRtt = Math.min(a[1], b[1]);
        }
        return new double[]{offMono, repRtt};
    }

    /** HTTP Date 采样循环的整体预算判定（A5）：至少 8 样本且超预算，或超硬上限。 */
    public static boolean dateBudgetExceeded(int n, long elapsed, long budget, long hardLimit) {
        return (n >= 8 && elapsed > budget) || elapsed > hardLimit;
    }

    /** Date 区间交集提前收敛条件（A5）：≥6 样本、见过跨秒 Date、交集 <30ms。 */
    public static boolean dateConverged(int n, boolean allSame, double low, double high) {
        return n >= 6 && !allSame && high - low < 30;
    }

    /** 缓存响应判定（A5）：所有样本 Date 相同且采样跨度 >1.5s。 */
    public static boolean dateCacheSuspected(boolean allSame, long spanMs) {
        return allSame && spanMs > 1500;
    }

    /**
     * 缓存嫌疑但跨度不足时的兜底区间（A5）：中点减 gap，半宽至少 500ms。
     * 返回 [offset, unc]。
     */
    public static double[] dateFallbackInterval(double low, double high, double gap) {
        return new double[]{(low + high) / 2.0 - gap, Math.max((high - low) / 2.0, 500.0)};
    }

    /** 无网络结果的 total 计算（A6）：全量为源总数−1，快校为快校源数。 */
    public static int offlineTotal(boolean full, int keyCount, int fastSources) {
        return full ? keyCount - 1 : fastSources;
    }

    /** key 在名称数组中的下标；null/未知返回 −1（A6）。 */
    public static int indexOf(String key, String[] names) {
        if (key == null || names == null) return -1;
        for (int i = 0; i < names.length; i++) if (names[i].equals(key)) return i;
        return -1;
    }

    /**
     * 按源 key 求 offset 的完整回退语义（A6）：
     * 结果失败→0；auto/null→综合值；device→0；未知 key→综合值；
     * 指定源成功→该源偏移；指定源失败→综合值。
     */
    public static double offsetOf(boolean rOk, double rOffset, String key, String[] names,
                                  String[] probeNames, double[] probeOffsets,
                                  boolean[] probeOk, int probeCount) {
        if (!rOk) return 0;
        if (key == null || "auto".equals(key)) return rOffset;
        if ("device".equals(key)) return 0;
        if (indexOf(key, names) < 0) return rOffset;
        String name = names[indexOf(key, names)];
        for (int i = 0; i < probeCount; i++) {
            if (probeOk[i] && name.equals(probeNames[i])) return probeOffsets[i];
        }
        return rOffset;
    }

    /** 按源名在探测结果中定位下标（A6）；name 为 null 或找不到返回 −1。 */
    public static int probeIndexByName(String[] probeNames, int probeCount, String name) {
        if (name == null) return -1;
        for (int i = 0; i < probeCount; i++) {
            if (probeNames[i] != null && name.equals(probeNames[i])) return i;
        }
        return -1;
    }
}
