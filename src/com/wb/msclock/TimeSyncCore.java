package com.wb.msclock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 校时状态机的纯计算内核：不依赖任何 Android API，可在 JVM 上直接单测。
 *
 * <p>{@code TimeSync.finalizeResult} 原先混合了结论计算、Probe 原地修改、Log 输出；
 * 现在判定逻辑全部落在这里，TimeSync 只负责把 Probe 转成无副作用的视图、传入参数、
 * 再把决策应用回 Probe 并打印日志。测试覆盖的就是线上同一份判定逻辑。
 */
public final class TimeSyncCore {
    private TimeSyncCore() { }

    public static final int FAIL_NONE = 0;
    public static final int FAIL_NO_NETWORK = 1;
    public static final int FAIL_TIMEOUT = 2;
    public static final int FAIL_DNS = 3;
    public static final int FAIL_SSL = 4;
    public static final int FAIL_OTHER = 5;

    /** Probe 的只读视图，避免纯函数触碰 Android 侧对象 */
    public static final class ProbeView {
        public final String name;
        public final double offset;
        public final double unc;
        public final boolean ok;
        public final boolean optional;
        public final String err;

        public ProbeView(String name, double offset, double unc,
                         boolean ok, boolean optional, String err) {
            this.name = name;
            this.offset = offset;
            this.unc = unc;
            this.ok = ok;
            this.optional = optional;
            this.err = err;
        }
    }

    /** 单个源的处理决策（由 TimeSync 应用回 Probe） */
    public static final class Decision {
        /** 可选源与综合值偏差过大：整源剔除 */
        public final boolean reject;
        /** 普通源离群：放大不确定度以降低权重 */
        public final boolean downweight;

        Decision(boolean reject, boolean downweight) {
            this.reject = reject;
            this.downweight = downweight;
        }
    }

    /** 一轮校时的完整结论 */
    public static final class State {
        public final List<Decision> decisions = new ArrayList<>();
        public int total;
        public int okCount;
        public int networkOkCount;
        public int optFail;
        public int nTimeout;
        public int nDns;
        public int nSsl;
        public boolean ok;
        public boolean networkOk;
        public int failKind = FAIL_NONE;
        public String failText = "";
        public String debugText = "";
        public String text = "未校时";
        public double offset;
    }

    /**
     * 计算一轮校时的全部结论。不修改入参，不打印日志，不读取系统时间。
     *
     * @param list           本轮所有源（含失败源）
     * @param total          本轮参与统计的源数
     * @param full           是否全量校时
     * @param totalFallback  total<=0 时的展示兜底（全量为 16，快校为 3）
     */
    public static State finalizeState(List<ProbeView> list, int total,
                                      boolean full, int totalFallback) {
        State s = new State();
        s.total = total;
        Decision[] dec = new Decision[list.size()];
        for (int i = 0; i < dec.length; i++) dec[i] = new Decision(false, false);

        int okCnt = 0;
        double[] offs = new double[list.size()];
        for (ProbeView p : list) if (p.ok) offs[okCnt++] = p.offset;

        // 与全局中位数偏差超过 2s 的普通源放大不确定度；可选源偏差 >200ms 直接剔除。
        // 中位数基准而非 NTP 单源基准，避免一个离群 NTP 误杀全部好源。
        if (okCnt >= 3) {
            double[] sorted = Arrays.copyOf(offs, okCnt);
            Arrays.sort(sorted);
            double median = sorted[okCnt / 2];
            int k = 0;
            for (ProbeView p : list) {
                if (!p.ok) { k++; continue; }
                double dev = Math.abs(p.offset - median);
                if (p.optional && dev > 200) {
                    dec[k] = new Decision(true, false);
                } else if (dev > 2000) {
                    dec[k] = new Decision(false, true);
                }
                k++;
            }
        }

        StringBuilder dbg = new StringBuilder();
        StringBuilder fail = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            ProbeView p = list.get(i);
            Decision d = dec[i];
            boolean effectiveOk = p.ok && !d.reject;
            if (effectiveOk) {
                s.okCount++;
                if (!p.optional) s.networkOkCount++;
                double unc = d.downweight ? Math.max(p.unc * 8.0, 1000.0) : p.unc;
                dbg.append(p.name).append(String.format(" %+.0f±%.0fms; ", p.offset, unc));
            } else {
                String e = p.err == null ? "失败" : p.err;
                if (d.reject) e = "与综合值偏差过大";
                dbg.append(p.name).append('(').append(e).append("); ");
                if (p.optional) {
                    s.optFail++;
                } else {
                    fail.append(p.name).append('(').append(e).append(") ");
                    if (e.contains("超时")) s.nTimeout++;
                    else if (e.contains("解析")) s.nDns++;
                    else if (e.contains("SSL")) s.nSsl++;
                }
            }
            s.decisions.add(d);
        }
        if (s.optFail > 0) s.total = Math.max(1, s.total - s.optFail);
        s.ok = s.okCount > 0;
        s.networkOk = s.networkOkCount > 0;
        s.failText = fail.toString().trim();
        s.debugText = dbg.toString();

        if (!s.ok) {
            int judged = Math.max(1, s.total);
            if (s.nDns * 2 > judged) {
                s.failKind = FAIL_DNS;
                s.text = "域名解析失败 · 检查 DNS/VPN";
            } else if (s.nSsl * 2 > judged) {
                s.failKind = FAIL_SSL;
                s.text = "SSL 握手失败 · 检查代理/证书";
            } else if (s.nTimeout * 2 > judged) {
                s.failKind = FAIL_TIMEOUT;
                s.text = "全部源超时 · 网络可能被限制";
            } else {
                s.failKind = FAIL_OTHER;
                s.text = "同步失败，请检查网络";
            }
            return s;
        }

        // 有效源（剔除 reject）按决策后的 unc 加权合成
        List<ProbeView> effective = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            ProbeView p = list.get(i);
            if (!p.ok || dec[i].reject) continue;
            double unc = dec[i].downweight ? Math.max(p.unc * 8.0, 1000.0) : p.unc;
            effective.add(new ProbeView(p.name, p.offset, unc, true, p.optional, null));
        }
        s.offset = combine(effective);

        ProbeView ntp = null;
        for (ProbeView p : effective) if ("阿里云NTP".equals(p.name)) ntp = p;
        double ref = ntp != null ? ntp.offset : s.offset;
        int shownTotal = s.total > 0 ? s.total : totalFallback;
        String dir = ref >= 0 ? "慢" : "快";
        if (s.networkOk) {
            s.text = String.format("已同步 %d/%d 源 · 本机%s %.0fms",
                    s.okCount, shownTotal, dir, Math.abs(ref));
        } else {
            s.text = String.format("网络不可用 · 仅用系统缓存时间（本机%s %.0fms）",
                    dir, Math.abs(ref));
            s.failKind = FAIL_NO_NETWORK;
        }
        return s;
    }

    /** 按精度加权合成；NTP 缺席时用中位数作离群参考 */
    public static double combine(List<ProbeView> list) {
        int n = 0;
        for (ProbeView p : list) if (p.ok) n++;
        if (n == 0) return 0;
        double[] offs = new double[n];
        double[] uncs = new double[n];
        ProbeView ntp = null;
        int k = 0;
        for (ProbeView p : list) {
            if (!p.ok) continue;
            offs[k] = p.offset;
            uncs[k] = p.unc;
            if ("阿里云NTP".equals(p.name)) ntp = p;
            k++;
        }
        double ref = ntp != null ? ntp.offset : TimeMath.median(offs, offs.length);
        return TimeMath.weightedCombine(offs, uncs, ref, 350.0);
    }

    /** 连续失败退避：0/1/2 次为 0，3 次起 30s 倍增，上限 10min */
    public static long nextBackoffMs(int failStreak) {
        if (failStreak < 3) return 0L;
        return Math.min(600_000L, 30_000L << Math.min(failStreak - 3, 4));
    }

    /** EMA 成功率更新 */
    public static double updatedSuccessRate(double oldRate, boolean ok) {
        return oldRate * 0.8 + (ok ? 1.0 : 0.0) * 0.2;
    }

    /** EMA 不确定度更新 */
    public static double updatedUncEma(double oldUnc, double unc) {
        return oldUnc * 0.8 + unc * 0.2;
    }

    /**
     * 快校选源纯函数：排除退避中的候选，按分数降序取前 n；
     * 候选不足时用默认源补齐，最终仍不足则缩数组。
     *
     * @param candidates   非可选、非 none 的候选源下标
     * @param scores       按源下标索引的健康度分数
     * @param backoffUntil 按源下标索引的退避截止时刻（单调钟）
     * @param now          当前单调钟
     * @param fallback     默认补齐源下标（去重）
     */
    public static int[] pickFastSources(int n, int[] candidates, double[] scores,
                                        long[] backoffUntil, long now, int[] fallback) {
        List<Integer> cand = new ArrayList<>();
        for (int i : candidates) {
            // 越界/负数下标一律跳过；只有合法下标才检查退避截止
            if (i < 0 || i >= backoffUntil.length) continue;
            if (backoffUntil[i] > now) continue;
            cand.add(i);
        }
        cand.sort((a, b) -> {
            int c = Double.compare(Math.round(score(scores, b) * 100),
                                   Math.round(score(scores, a) * 100));
            return c != 0 ? c : Integer.compare(a, b);
        });
        int[] out = new int[n];
        int cnt = 0;
        for (int i = 0; i < cand.size() && cnt < n; i++) out[cnt++] = cand.get(i);
        for (int f = 0; f < fallback.length && cnt < n; f++) {
            int i = fallback[f];
            if (i < 0) continue;
            boolean dup = false;
            for (int k = 0; k < cnt; k++) if (out[k] == i) { dup = true; break; }
            if (!dup) out[cnt++] = i;
        }
        if (cnt < n) return Arrays.copyOf(out, cnt);
        return out;
    }

    private static double score(double[] scores, int i) {
        // 调用方 candidates 已过滤负数；这里只需防越界
        return i < scores.length ? scores[i] : 0;
    }
}
