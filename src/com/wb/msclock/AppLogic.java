package com.wb.msclock;

/**
 * 服务/UI 层判定纯函数集合：不依赖任何 Android API，可在 JVM 上直接单测。
 *
 * <p>从 FloatingClockService 与 MainActivity 抽出缓存有效性、偏移回退、频偏保护、
 * 退避、几何钳制与热区计算等判定逻辑。线上代码调用这些函数，保证测试与生产同源。
 */
public final class AppLogic {
    private AppLogic() { }

    /** 缓存有效性三条件（A7）：源一致、未重启、改钟未超阈值、age 在 [0,24h)。 */
    public static boolean cacheValid(boolean sourceMatch, boolean rebooted,
                                     boolean clockChanged, long ageMs, long maxAgeMs) {
        return sourceMatch && !rebooted && !clockChanged && ageMs >= 0 && ageMs < maxAgeMs;
    }

    /** 缓存 age 的单调钟计算（A7）：重启检测 + 改钟检测（墙钟差−单调差超阈值）。 */
    public static boolean clockChanged(long wall, long elapsed, long savedWall, long savedElapsed,
                                       long toleranceMs) {
        return Math.abs((wall - elapsed) - (savedWall - savedElapsed)) > toleranceMs;
    }

    /**
     * 单源偏移回退（A8）：指定源本轮成功→本轮偏移；否则用该源上次成功值；
     * 都没有则回退综合值。auto/device/null 直接用综合值。
     */
    public static double resolveOffset(String key, double autoOffset,
                                       double currentOffset, boolean currentOk,
                                       Double lastGood) {
        if (key == null || "auto".equals(key) || "device".equals(key)) return autoOffset;
        if (currentOk) return currentOffset;
        return lastGood != null ? lastGood : autoOffset;
    }

    /** 不确定度计算（A8）：device→0；auto→中位数×0.6 下限 5；单源→自身 unc 下限 5，失败→60。 */
    public static double resolveUnc(String key, double[] okUncs, int n,
                                    boolean probeOk, double probeUnc) {
        if ("device".equals(key)) return 0;
        if ("auto".equals(key)) {
            if (n == 0) return 60;
            return Math.max(5.0, TimeMath.median(okUncs, n) * 0.6);
        }
        return probeOk ? Math.max(probeUnc, 5.0) : 60;
    }

    /** 频偏样本入库门限（A9）：unc 必须 >0 且 ≤500ms。 */
    public static boolean driftSampleAcceptable(double unc) {
        return unc > 0 && unc <= 500;
    }

    /**
     * 频偏采纳的四重保护（A9）：样本≥3、跨度≥120s、|ppm|≤100、残差 RMS≤15ms。
     * 任一不满足都放弃补偿。生产代码在拟合前先按 span<120 提前返回（不清零），
     * 这里的跨度判定用于纯函数完整覆盖四重条件语义。
     */
    public static boolean driftGuard(int n, double spanSec, double ppm, double rms) {
        return n >= 3 && spanSec >= 120 && Math.abs(ppm) <= 100 && rms <= 15;
    }

    /** 频偏平滑更新（A9）：old×0.7 + fit×0.3，避免抖动。 */
    public static double driftSmooth(double oldPpm, double fitPpm) {
        return oldPpm * 0.7 + fitPpm * 0.3;
    }

    /** 频偏变化是否触发重锚（A9）：变化 >2ppm 时按旧斜率重锚保证显示连续。 */
    public static boolean driftReanchorNeeded(double oldPpm, double nextPpm) {
        return Math.abs(nextPpm - oldPpm) > 2.0;
    }

    /** 服务级快校失败退避（A10）：≤1 次 60s、2 次 120s、3 次 300s、≥4 次 600s。 */
    public static long serviceBackoffMs(int streak) {
        if (streak <= 1) return 60_000;
        if (streak == 2) return 120_000;
        if (streak == 3) return 300_000;
        return 600_000;
    }

    /** 坐标钳制到 [0,max]（A11）。 */
    public static int clampCoord(int v, int max) {
        return Math.max(0, Math.min(v, Math.max(0, max)));
    }

    /** 边缘磁吸（A11）：距左/右边缘在阈值内则吸附；maxX<阈值时整屏都算左边缘。 */
    public static int snapToEdge(int x, int maxX, int threshold) {
        if (x < threshold) return 0;
        if (x > maxX - threshold) return maxX;
        return x;
    }

    /**
     * 按屏幕宽高限制最大缩放（A11）：用基准内容尺寸计算，避免连续拖动时旧宽度污染；
     * 结果限制在 [0.5,2]。baseW/baseH<=0 返回上限 2。
     */
    public static float maxScaleForScreen(int sw, int sh, float baseW, float baseH,
                                          int marginPx, int statusBarPx) {
        if (baseW <= 0 || baseH <= 0) return 2f;
        float byW = (sw - marginPx) / baseW;
        float byH = (sh - statusBarPx - marginPx) / baseH;
        return Math.max(0.5f, Math.min(2f, Math.min(byW, byH)));
    }

    /** 时间源页键列表构造（A12）：auto 置首，其余来自 Sources 单一数据源。 */
    public static String[] buildAllKeys(String[] sourceKeys) {
        String[] keys = new String[sourceKeys.length + 1];
        keys[0] = "auto";
        System.arraycopy(sourceKeys, 0, keys, 1, sourceKeys.length);
        return keys;
    }

    /**
     * TouchDelegate 热区矩形（A12）：以子 view 中心扩展为边长 ≥minDp 的见方热区，
     * 不改变布局尺寸。入参为 hitRect 的 [l,t,r,b]，返回新的 [l,t,r,b]。
     */
    public static int[] touchDelegateRect(int l, int t, int r, int b, float minDp, float density) {
        int minPx = Math.round(minDp * density);
        int cx = (l + r) / 2;
        int cy = (t + b) / 2;
        int half = Math.max(minPx / 2, Math.max(r - l, b - t) / 2);
        return new int[]{cx - half, cy - half, cx + half, cy + half};
    }
}
