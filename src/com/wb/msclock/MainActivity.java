package com.wb.msclock;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单 Activity 双界面：
 *  - 主界面（MAIN）：显示当前所选源、同步状态、开启/关闭悬浮钟、手动微调、进入「时间源」入口。
 *  - 时间源选择页（SOURCES）：网格卡片，选中某平台后返回主界面。
 * 返回键：在 SOURCES 时回到 MAIN（不会退出应用）；在 MAIN 时为常规退出。
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFFF1F4F9;
    private static final int CARD = 0xFFFFFFFF;
    private static final int BORDER = 0xFFD4DDEA;   // 加深：#E2E8F2 在白卡上对比度过低（约1.2:1）
    private static final int TEXT = 0xFF1B2330;
    private static final int SUB = 0xFF54637A;      // 加深：#6B7A90 约4.2:1，未达正文 4.5:1
    private static final int BLUE = 0xFF2F6FED;
    private static final int SEL_BG = 0xFFEDF3FF;
    private static final int GREEN = 0xFF128542;    // 加深：#12A150 在白卡上偏亮
    private static final int RED = 0xFFC42740;      // 加深：#D2364B 正文对比度不足
    private static final int MUTED = 0xFF66748A;    // 占位/不可用态，白底对比度 4.74:1 达 WCAG AA

    // auto 为合成项，其余全部来自 Sources 单一数据源，不再复制维护
    private static final String[] ALL_KEYS = buildAllKeys();

    private static String[] buildAllKeys() {
        String[] keys = new String[Sources.ALL.length + 1];
        keys[0] = "auto";
        System.arraycopy(Sources.KEYS, 0, keys, 1, Sources.KEYS.length);
        return keys;
    }

    private static final int SCREEN_MAIN = 0;
    private static final int SCREEN_SOURCES = 1;
    private static final int SCREEN_SETTINGS = 2;
    private int currentScreen = SCREEN_MAIN;

    private LinearLayout mainView, sourcesView, settingsView, header;
    private View tvBack, helpBtn;
    private TextView tvTitle;
    private ScrollView scroll;
    private android.widget.SeekBar sizeSeek, alphaSeek;
    private TextView tvSizeVal, tvAlphaVal;

    // 主界面控件
    private TextView tvMainName, tvMainDomain, tvMainSync, tvMainTime, tvMainAdjust;
    private LinearLayout mainToggleCard;
    private android.widget.ProgressBar syncBar;   // 同步进度条
    private TextView tvFail;                      // 失败明细（部分源失败）
    private android.app.AlertDialog failDialog;   // 失败弹窗：后台重校成功时自动关闭
    private boolean lastOkState = true;           // 用于「正常→失败」跃变时弹窗
    private GradientDrawable bgToggleOn, bgToggleOff;
    private boolean overlayGranted;               // 缓存权限状态，避免每 tick 走 binder
    private boolean lastToggleOn, lastToggleGranted, toggleDrawn;
    private String lastMainTime = "", lastAdjust = "", lastSyncText = "";
    private int tickCount;
    private long lastSeenSyncVersion = -1;
    private long lastAppearanceAt = 0;

    // 时间源页控件
    private LinearLayout grid;
    private final Map<String, View> cards = new LinkedHashMap<>();
    private final Map<String, TextView> timeLabels = new LinkedHashMap<>();
    private final Map<String, TextView> devLabels = new LinkedHashMap<>();
    private String lastSel = "";

    private final android.os.Handler handler = new android.os.Handler();

    /** 200ms 只刷时间文本；每 5 个 tick 再做一次完整状态刷新 */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            try {
                updateClockTexts();
                // 校时结果一落地就整页刷新（含时间源卡片），不用等下一个 1s 轮询点
                long v = FloatingClockService.syncVersion;
                if (v != lastSeenSyncVersion) {
                    lastSeenSyncVersion = v;
                    updateValues();
                } else if (++tickCount % 5 == 0) {
                    updateValues();
                }
            } catch (Throwable t) {
                // 单次刷新异常不能让定时链断裂——否则界面从此冻结，表现为"不刷新"
                android.util.Log.w("MSClock", "tick 刷新异常", t);
            } finally {
                handler.postDelayed(this, 200);
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        FloatingClockService.loadPrefs(this);
        float d = getResources().getDisplayMetrics().density;
        buildUi(d);
        askNotification();
        refreshOverlayGranted();
        FloatingClockService.requestSync();
        // 快校时先出结果，稍后再补一次全量，保证时间源页 14 源都有数据
        // 服务在跑时由服务自己的定时器负责全量，这里不要再排一轮（否则启动会连跑两次全量）
        handler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (FloatingClockService.isAlive()) return;
            long now = SystemClock.elapsedRealtime();
            if (FloatingClockService.lastFullSyncElapsed == 0
                    || now - FloatingClockService.lastFullSyncElapsed > 60_000) {
                FloatingClockService.requestFullSync();
            }
        }, 6000);
        showMain();
    }

    @Override
    protected void onStart() {
        super.onStart();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshOverlayGranted();
        if (FloatingClockService.lastResult == null) FloatingClockService.requestSync();
        updateValues();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (failDialog != null) {
            try {
                failDialog.dismiss();
            } catch (Throwable ignored) {
            }
            failDialog = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation") // 项目不依赖 AndroidX；targetSdk 33 未启用预测式返回，onBackPressed 仍为有效回调
    public void onBackPressed() {
        if (currentScreen != SCREEN_MAIN) {
            showMain();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------ 界面
    private void buildUi(float d) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // ---- 顶栏
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding((int) (10 * d), (int) (18 * d), (int) (10 * d), (int) (10 * d));

        tvBack = UiKit.icon(this, UiKit.ICON_BACK, TEXT, 26, d, "返回主界面");
        tvBack.setPadding((int) (10 * d), 0, (int) (14 * d), 0);
        tvBack.setVisibility(View.GONE);
        tvBack.setOnClickListener(v -> showMain());
        header.addView(tvBack);

        tvTitle = new TextView(this);
        tvTitle.setText("毫秒悬浮时钟");
        tvTitle.setTextColor(TEXT);
        tvTitle.setTextSize(18);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(tvTitle);

        helpBtn = UiKit.icon(this, UiKit.ICON_INFO, SUB, 20, d, "使用帮助");
        helpBtn.setPadding(0, 0, (int) (12 * d), 0);
        helpBtn.setOnClickListener(v -> showHelp());
        header.addView(helpBtn);
        root.addView(header);

        // 无障碍：返回/帮助视觉尺寸小，用 TouchDelegate 把点击热区扩到 48dp。
        // 布局完成后挂 delegate（此时各 view 已有 hitRect）。
        // 暂时禁用以验证是否为滑杆回归根因
        header.post(this::refreshHeaderTouchDelegates);

        // ---- 权限提示（仅文字提示；主按钮本身会引导授权）
        TextView perm = new TextView(this);
        perm.setId(100);
        perm.setText("⚠ 尚未授予悬浮窗权限，点击「开始悬浮时钟」即可授权");
        perm.setTextColor(0xFFB4530A);
        perm.setTextSize(12);
        perm.setPadding((int) (18 * d), (int) (6 * d), (int) (18 * d), 0);
        perm.setVisibility(View.GONE);
        root.addView(perm);

        // ---- 两个界面容器
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        mainView = new LinearLayout(this);
        mainView.setOrientation(LinearLayout.VERTICAL);
        mainView.setPadding((int) (18 * d), (int) (4 * d), (int) (18 * d), (int) (24 * d));
        buildMain(d);

        sourcesView = new LinearLayout(this);
        sourcesView.setOrientation(LinearLayout.VERTICAL);
        sourcesView.setPadding((int) (18 * d), 0, (int) (18 * d), (int) (24 * d));
        sourcesView.setVisibility(View.GONE);
        buildSources(d);

        settingsView = new LinearLayout(this);
        settingsView.setOrientation(LinearLayout.VERTICAL);
        settingsView.setPadding((int) (18 * d), 0, (int) (18 * d), (int) (24 * d));
        settingsView.setVisibility(View.GONE);
        buildSettings(d);

        // ScrollView 只能有一个直接子容器，三个界面都放进去
        LinearLayout scrollContent = new LinearLayout(this);
        scrollContent.setOrientation(LinearLayout.VERTICAL);
        scrollContent.addView(mainView);
        scrollContent.addView(sourcesView);
        scrollContent.addView(settingsView);

        scroll.addView(scrollContent);
        root.addView(scroll);

        setContentView(root);
    }

    // ---------------- 主界面 ----------------
    private void buildMain(float d) {
        // 当前所选源卡片
        LinearLayout cur = new LinearLayout(this);
        cur.setOrientation(LinearLayout.VERTICAL);
        cur.setBackground(bg(CARD, 16 * d, 1));
        cur.setPadding((int) (16 * d), (int) (14 * d), (int) (16 * d), (int) (14 * d));
        TextView curLabel = bodyText("当前时间源", 13);
        curLabel.setTextColor(SUB);
        cur.addView(curLabel);
        LinearLayout curRow = new LinearLayout(this);
        curRow.setOrientation(LinearLayout.HORIZONTAL);
        curRow.setGravity(Gravity.CENTER_VERTICAL);
        curRow.setPadding(0, (int) (6 * d), 0, 0);
        tvMainName = bodyText("综合", 20);
        tvMainName.setTextColor(TEXT);
        tvMainName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        curRow.addView(tvMainName);
        curRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        tvMainSync = bodyText("等待同步", 13);
        tvMainSync.setTextColor(SUB);
        curRow.addView(tvMainSync);
        cur.addView(curRow);
        tvMainDomain = bodyText("多源加权", 12);
        tvMainDomain.setTextColor(SUB);
        tvMainDomain.setPadding(0, (int) (4 * d), 0, 0);
        cur.addView(tvMainDomain);
        mainView.addView(cur);

        // 同步进度条（同步期间可见）
        syncBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbp.setMargins(0, (int) (6 * d), 0, 0);
        syncBar.setLayoutParams(sbp);
        syncBar.setMax(100);
        syncBar.setVisibility(View.GONE);
        mainView.addView(syncBar);

        // 失败明细（有源失败时可见）
        tvFail = bodyText("", 11);
        tvFail.setTextColor(RED);
        tvFail.setVisibility(View.GONE);
        mainView.addView(tvFail);

        // 大号开启/关闭按钮
        mainToggleCard = new LinearLayout(this);
        mainToggleCard.setOrientation(LinearLayout.VERTICAL);
        mainToggleCard.setGravity(Gravity.CENTER);
        bgToggleOff = bg(BLUE, 16 * d, 0);
        bgToggleOn = bg(RED, 16 * d, 0);
        mainToggleCard.setBackground(bgToggleOff);
        mainToggleCard.setPadding((int) (16 * d), (int) (16 * d), (int) (16 * d), (int) (16 * d));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, (int) (12 * d), 0, 0);
        mainToggleCard.setLayoutParams(tlp);
        TextView tl = bodyText("显示时间 ›", 16);
        tl.setTextColor(Color.WHITE);
        mainToggleCard.addView(tl);
        tvMainTime = bodyText("00:00:00.000", 26);
        tvMainTime.setTextColor(Color.WHITE);
        tvMainTime.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        tvMainTime.setPadding(0, (int) (6 * d), 0, 0);
        mainToggleCard.addView(tvMainTime);
        mainToggleCard.setOnClickListener(v -> toggleFloating());
        mainView.addView(mainToggleCard);

        // 手动微调
        mainView.addView(sectionLabel("手动调整时间"));
        LinearLayout adjust = new LinearLayout(this);
        adjust.setOrientation(LinearLayout.HORIZONTAL);
        adjust.setGravity(Gravity.CENTER_VERTICAL);
        adjust.setBackground(bg(CARD, 14 * d, 1));
        adjust.setPadding((int) (16 * d), (int) (14 * d), (int) (12 * d), (int) (14 * d));
        adjust.addView(bodyText("手动微调", 15));
        adjust.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        tvMainAdjust = bodyText("+0ms · 点击归零", 13);
        tvMainAdjust.setTextColor(BLUE);
        tvMainAdjust.setContentDescription("手动微调值，点击归零");
        tvMainAdjust.setOnClickListener(v -> FloatingClockService.setManualMs(this, 0));
        adjust.addView(tvMainAdjust);
        adjust.addView(pillButtonRepeat("−", d, () -> FloatingClockService.setManualMs(
                this, FloatingClockService.manualMs - 1)));
        adjust.addView(pillButtonRepeat("+", d, () -> FloatingClockService.setManualMs(
                this, FloatingClockService.manualMs + 1)));
        mainView.addView(adjust);

        // 进入时间源
        mainView.addView(sectionLabel("设置"));
        View entry = makeEntry("时间源", "选择悬浮窗显示哪个平台的时间", d);
        entry.setOnClickListener(v -> showSources());
        mainView.addView(entry);
        View entry2 = makeEntry("悬浮窗设置", "调整悬浮窗的大小与透明度", d);
        entry2.setOnClickListener(v -> showSettings());
        mainView.addView(entry2);
    }

    private View makeEntry(String title, String sub, float d) {
        LinearLayout entry = new LinearLayout(this);
        entry.setOrientation(LinearLayout.HORIZONTAL);
        entry.setGravity(Gravity.CENTER_VERTICAL);
        entry.setBackground(bg(CARD, 14 * d, 1));
        entry.setPadding((int) (16 * d), (int) (14 * d), (int) (12 * d), (int) (14 * d));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(bodyText(title, 15));
        TextView st = bodyText(sub, 11);
        st.setTextColor(SUB);
        col.addView(st);
        entry.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        View more = UiKit.icon(this, UiKit.ICON_CHEVRON, MUTED, 20,
                getResources().getDisplayMetrics().density, "进入");
        entry.addView(more);
        return entry;
    }

    // ---------------- 时间源页 ----------------
    private void buildSources(float d) {
        sourcesView.addView(sectionLabel("时间源"));
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        sourcesView.addView(grid);

        for (int i = 0; i < ALL_KEYS.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2; j++) {
                int idx = i + j;
                if (idx >= ALL_KEYS.length) {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
                    sp.setMargins(0, 0, (int) (12 * d), (int) (12 * d));
                    row.addView(spacer, sp);
                    continue;
                }
                View card = makeCard(ALL_KEYS[idx], d);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                cp.setMargins(0, 0, (int) (12 * d), (int) (12 * d));
                row.addView(card, cp);
            }
            grid.addView(row);
        }
    }

    private View makeCard(String key, float d) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(CARD, 14 * d, 1));
        card.setPadding((int) (14 * d), (int) (12 * d), (int) (14 * d), (int) (12 * d));
        card.setTag(key);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView icon = new TextView(this);
        icon.setText(cardName(key).substring(0, 1));
        icon.setTextColor(Color.WHITE);
        icon.setTextSize(12);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(bg(cardColor(key), 100 * d, 0));
        row.addView(icon, new LinearLayout.LayoutParams((int) (22 * d), (int) (22 * d)));

        TextView name = bodyText(cardName(key), 14);
        name.setTextColor(TEXT);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = (int) (8 * d);
        row.addView(name, nlp);

        View radio = UiKit.icon(this, UiKit.ICON_RADIO_OFF, MUTED, 17, d, "未选中");
        radio.setTag("radio");
        row.addView(radio);
        card.addView(row);

        TextView t = bodyText("--:--:--.-", 15);
        t.setTextColor(TEXT);
        t.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = (int) (10 * d);
        card.addView(t, tlp);

        TextView dev = bodyText("已校准: --", 11);
        dev.setTextColor(MUTED);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = (int) (4 * d);
        card.addView(dev, dlp);

        timeLabels.put(key, t);
        devLabels.put(key, dev);
        cards.put(key, card);
        card.setOnClickListener(v -> select(key));
        return card;
    }

    // ---------------- 悬浮窗设置页 ----------------
    private void buildSettings(float d) {
        FloatingClockService.loadPrefs(this);
        LinearLayout sizeCard = card(d);
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        sizeRow.addView(bodyText("悬浮窗大小", 15));
        sizeRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        tvSizeVal = bodyText(Math.round(FloatingClockService.scale * 100) + "%", 13);
        tvSizeVal.setTextColor(BLUE);
        sizeRow.addView(tvSizeVal);
        sizeCard.addView(sizeRow);
        sizeSeek = new android.widget.SeekBar(this);
        sizeSeek.setMax(150);                       // 50% ~ 200%
        sizeSeek.setContentDescription("悬浮窗大小");
        sizeSeek.setProgress((int) ((FloatingClockService.scale - 0.5f) * 100));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.setMargins(0, (int) (10 * d), 0, 0);
        sizeSeek.setLayoutParams(sp);
        sizeSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                if (!fromUser) return;
                float s = 0.5f + v / 100f;
                tvSizeVal.setText(Math.round(s * 100) + "%");
                long now = System.currentTimeMillis();
                if (now - lastAppearanceAt < 60) return;   // 合并窗口级更新，避免每个像素都走 IPC
                lastAppearanceAt = now;
                FloatingClockService.previewAppearance(s, FloatingClockService.alpha);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                float s = 0.5f + sb.getProgress() / 100f;
                FloatingClockService.setAppearance(MainActivity.this, s, FloatingClockService.alpha);
            }
        });
        sizeCard.addView(sizeSeek);
        settingsView.addView(sizeCard);

        LinearLayout alphaCard = card(d);
        LinearLayout alphaRow = new LinearLayout(this);
        alphaRow.setOrientation(LinearLayout.HORIZONTAL);
        alphaRow.setGravity(Gravity.CENTER_VERTICAL);
        alphaRow.addView(bodyText("透明度", 15));
        alphaRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        tvAlphaVal = bodyText(Math.round(FloatingClockService.alpha * 100) + "%", 13);
        tvAlphaVal.setTextColor(BLUE);
        alphaRow.addView(tvAlphaVal);
        alphaCard.addView(alphaRow);
        alphaSeek = new android.widget.SeekBar(this);
        alphaSeek.setMax(100);                      // 30% ~ 100%
        alphaSeek.setContentDescription("悬浮窗不透明度");
        alphaSeek.setProgress((int) ((FloatingClockService.alpha - 0.3f) / 0.7f * 100));
        alphaSeek.setLayoutParams(new LinearLayout.LayoutParams(sp));
        alphaSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar sb, int v, boolean fromUser) {
                if (!fromUser) return;
                float a = 0.3f + v / 100f * 0.7f;
                tvAlphaVal.setText(Math.round(a * 100) + "%");
                long now = System.currentTimeMillis();
                if (now - lastAppearanceAt < 60) return;
                lastAppearanceAt = now;
                FloatingClockService.previewAppearance(FloatingClockService.scale, a);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                float a = 0.3f + sb.getProgress() / 100f * 0.7f;
                FloatingClockService.setAppearance(MainActivity.this, FloatingClockService.scale, a);
            }
        });
        alphaCard.addView(alphaSeek);
        settingsView.addView(alphaCard);

        // 刷新率：60fps 更顺滑，30fps 更省电
        LinearLayout fpsCard = card(d);
        LinearLayout fpsRow = new LinearLayout(this);
        fpsRow.setOrientation(LinearLayout.HORIZONTAL);
        fpsRow.setGravity(Gravity.CENTER_VERTICAL);
        fpsRow.addView(bodyText("毫秒刷新率", 15));
        fpsRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        final TextView tvFpsVal = bodyText(FloatingClockService.fps + "fps", 13);
        tvFpsVal.setTextColor(BLUE);
        fpsRow.addView(tvFpsVal);
        fpsCard.addView(fpsRow);
        TextView fpsHint = bodyText("仅毫秒模式生效 · 60fps 顺滑 / 30fps 省电 · 点击切换", 11);
        fpsHint.setTextColor(SUB);
        fpsHint.setPadding(0, (int) (6 * d), 0, 0);
        fpsCard.addView(fpsHint);
        fpsCard.setOnClickListener(v -> {
            int nf = FloatingClockService.fps == 60 ? 30 : 60;
            FloatingClockService.setFps(this, nf);
            tvFpsVal.setText(nf + "fps");
            toast(nf == 60 ? "已切换到 60fps" : "已切换到 30fps（更省电）");
        });
        settingsView.addView(fpsCard);

        // 毫秒显示开关：关闭后进入秒级省电模式（停 vsync，每秒唤醒一次）
        LinearLayout msCard = card(d);
        LinearLayout msRow = new LinearLayout(this);
        msRow.setOrientation(LinearLayout.HORIZONTAL);
        msRow.setGravity(Gravity.CENTER_VERTICAL);
        msRow.addView(bodyText("显示毫秒", 15));
        msRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        final TextView tvMsVal = bodyText(FloatingClockService.showMillis ? "开启" : "关闭", 13);
        tvMsVal.setTextColor(BLUE);
        msRow.addView(tvMsVal);
        msCard.addView(msRow);
        TextView msHint = bodyText("关闭后仅显示到秒 · 每秒唤醒一次，显著省电", 11);
        msHint.setTextColor(SUB);
        msHint.setPadding(0, (int) (6 * d), 0, 0);
        msCard.addView(msHint);
        msCard.setOnClickListener(v -> {
            boolean next = !FloatingClockService.showMillis;
            FloatingClockService.setShowMillis(this, next);
            tvMsVal.setText(next ? "开启" : "关闭");
            toast(next ? "已开启毫秒（高刷）" : "已关闭毫秒（秒级省电）");
        });
        settingsView.addView(msCard);

        // 恢复默认
        TextView reset = pillButton("恢复外观默认（100% / 100%）", d, v -> {
            FloatingClockService.setAppearance(this, 1f, 1f);
            // 毫秒显示也是外观的一部分：省电模式关闭后点恢复默认应回到完整显示，
            // 否则窗口宽度基准与默认不一致，用户也会觉得"恢复默认"没恢复全。
            FloatingClockService.setShowMillis(this, true);
            sizeSeek.setProgress(50);
            alphaSeek.setProgress(100);
            tvSizeVal.setText("100%");
            tvAlphaVal.setText("100%");
            tvMsVal.setText("开启");
            toast("已恢复默认");
        });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.setMargins(0, (int) (16 * d), 0, 0);
        reset.setLayoutParams(rp);
        settingsView.addView(reset);
    }

    /** 通用白卡容器（委托给 UiKit） */
    private LinearLayout card(float d) {
        return UiKit.card(this, CARD, d);
    }

    // ---------------- 界面切换 ----------------
    private void showMain() {
        currentScreen = SCREEN_MAIN;
        mainView.setVisibility(View.VISIBLE);
        sourcesView.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        tvTitle.setText("毫秒悬浮时钟");
        tvBack.setVisibility(View.GONE);
        refreshHeaderTouchDelegates();
        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, 0)); // 多屏共用滚动容器，切页回顶
        updateValues();
    }

    private void showSources() {
        currentScreen = SCREEN_SOURCES;
        mainView.setVisibility(View.GONE);
        sourcesView.setVisibility(View.VISIBLE);
        settingsView.setVisibility(View.GONE);
        tvTitle.setText("时间源");
        tvBack.setVisibility(View.VISIBLE);
        header.post(this::refreshHeaderTouchDelegates);  // 等新可见性完成 layout 再取 hitRect
        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, 0));
        // 用户主动打开时间源页＝明确要求看全量数据：强制补一次全量校时。
        // 只保留 5s 防抖防止来回切页刷请求；旧版 60s 门槛会让"刚打开就点进去"完全不刷新。
        // 门槛改用单调钟，避免系统时间被校时/手动改小后永不再触发。
        long now = SystemClock.elapsedRealtime();
        if (FloatingClockService.lastFullSyncElapsed == 0
                || now - FloatingClockService.lastFullSyncElapsed > 5_000) {
            FloatingClockService.requestFullSync();
        }
        updateValues();
    }

    private void showSettings() {
        currentScreen = SCREEN_SETTINGS;
        mainView.setVisibility(View.GONE);
        sourcesView.setVisibility(View.GONE);
        settingsView.setVisibility(View.VISIBLE);
        tvTitle.setText("悬浮窗设置");
        tvBack.setVisibility(View.VISIBLE);
        header.post(this::refreshHeaderTouchDelegates);
        if (scroll != null) scroll.post(() -> scroll.scrollTo(0, 0));
        updateValues();
    }

    private void select(String key) {
        FloatingClockService.setSource(this, key);
        updateSelection();
        // 选中后自动回到主界面，主界面会显示新选择
        handler.postDelayed(this::showMain, 180);
    }

    private void updateSelection() {
        String sel = FloatingClockService.source;
        if (sel.equals(lastSel)) return;
        lastSel = sel;
        float d = getResources().getDisplayMetrics().density;
        for (Map.Entry<String, View> e : cards.entrySet()) {
            boolean on = e.getKey().equals(sel);
            View c = e.getValue();
            c.setBackground(bg(on ? SEL_BG : CARD, 14 * d, on ? BLUE : BORDER));
            View radio = c.findViewWithTag("radio");
            if (radio instanceof android.widget.ImageView) {
                ((android.widget.ImageView) radio).setImageDrawable(
                        UiKit.radioDrawable(on, BLUE, MUTED, d));
                radio.setContentDescription(on ? "已选中" : "未选中");
            }
        }
    }

    /** 只刷时间文本：主界面大钟 + 时间源页各卡时间（200ms 一次） */
    private void updateClockTexts() {
        long devNow = System.currentTimeMillis();
        TimeSync.Result r = FloatingClockService.lastResult;
        boolean synced = (r != null && r.ok);

        // 与悬浮窗共用同一走时基准（含频偏补偿），避免长时间运行后两处显示分叉
        long bt = FloatingClockService.wallNow();
        String mt = fmtMs3(bt);
        if (!mt.equals(lastMainTime)) {
            lastMainTime = mt;
            tvMainTime.setText(mt);
        }

        if (sourcesView.getVisibility() != View.VISIBLE) return;
        for (String key : ALL_KEYS) {
            TextView tv = timeLabels.get(key);
            if (tv == null) continue;
            if ("device".equals(key)) {
                setTextIfChanged(tv, fmt(devNow, 1));
            } else if ("auto".equals(key)) {
                double off = synced
                        ? TimeSync.offsetOf(r, "auto")
                        : FloatingClockService.appliedOffsetMs;
                setTextIfChanged(tv, fmt(devNow + (long) off, 1));
            } else {
                TimeSync.Probe p = TimeSync.probeOf(r, key);
                if (p != null && p.ok) {
                    setTextIfChanged(tv, fmt(devNow + (long) p.offset, 1));
                }
            }
        }
    }

    private void updateValues() {
        TimeSync.Result r = FloatingClockService.lastResult;
        String sel = FloatingClockService.source;
        // UI「已同步」与失败弹窗只认网络源成功：断网时 sysnet/gnss 用系统缓存时间
        // 仍可能 r.ok=true，但那不是网络校时成功，不能显示「已同步」而不提示用户。
        boolean synced = (r != null && r.networkOk);

        updateClockTexts();

        // 时间源页：只在整秒刷新校准量与失败原因
        if (sourcesView.getVisibility() == View.VISIBLE) {
            for (String key : ALL_KEYS) {
                TextView tv = timeLabels.get(key);
                TextView dv = devLabels.get(key);
                if ("auto".equals(key) || "device".equals(key)) {
                    double off = synced ? TimeSync.offsetOf(r, key) : 0;
                    if (dv != null) {
                        if (synced) {
                            setTextIfChanged(dv, String.format("已校准: %+.3fs", off / 1000.0));
                            dv.setTextColor(BLUE);
                        } else {
                            setTextIfChanged(dv, "已校准: --");
                            dv.setTextColor(MUTED);
                        }
                    }
                    continue;
                }
                TimeSync.Probe p = TimeSync.probeOf(r, key);
                if (p != null && p.ok) {
                    if (dv != null) {
                        setTextIfChanged(dv,
                                String.format("已校准: %+.3fs ±%.0fms", p.offset / 1000.0, p.unc));
                        dv.setTextColor(BLUE);
                    }
                } else if (p != null && p.optional) {
                    // GNSS / 系统网络时间：取不到属正常（室内无卫星信号），不该显示成红色失败
                    if (tv != null) setTextIfChanged(tv, "--:--:--.-");
                    if (dv != null) {
                        setTextIfChanged(dv, "不可用");
                        dv.setTextColor(MUTED);
                    }
                } else if (p != null && p.err != null) {
                    if (tv != null) setTextIfChanged(tv, "--:--:--.-");
                    if (dv != null) {
                        setTextIfChanged(dv, "✕ " + p.err);
                        dv.setTextColor(RED);
                    }
                } else {
                    if (tv != null) setTextIfChanged(tv, "--:--:--.-");
                    if (dv != null) {
                        setTextIfChanged(dv, "已校准: --");
                        dv.setTextColor(MUTED);
                    }
                }
            }
            updateSelection();
        }

        // 主界面
        setTextIfChanged(tvMainName, cardName(sel));
        setTextIfChanged(tvMainDomain, cardDomain(sel));
        String adj = (FloatingClockService.manualMs >= 0 ? "+" : "")
                + FloatingClockService.manualMs + "ms"
                + (FloatingClockService.manualMs != 0 ? " · 点击归零" : "");
        if (!adj.equals(lastAdjust)) {
            lastAdjust = adj;
            tvMainAdjust.setText(adj);
        }

        boolean syncing = FloatingClockService.syncing;
        String st;
        int stColor;
        if (syncing) {
            // 同步进度：已完成源数 / 总源数
            int total = TimeSync.progTotal, done = TimeSync.progDone.get();
            syncBar.setVisibility(View.VISIBLE);
            syncBar.setProgress(total > 0 ? done * 100 / total : 0);
            // 已有可用结果时的全量刷新属于后台补数据，不该让用户觉得"还在同步"
            boolean bgRefresh = FloatingClockService.syncingFull && r != null && r.ok;
            st = bgRefresh
                    ? "已同步 · 后台刷新 " + done + "/" + total + "…"
                    : "同步中 " + done + "/" + total + "…";
            stColor = SUB;
            tvFail.setVisibility(View.GONE);
        } else {
            syncBar.setVisibility(View.GONE);
            if ("未连接网络".equals(FloatingClockService.lastStatus)) {
                // 断网由 NetworkCallback.onLost 即时置位，优先于"上次校时成功"的旧状态，
                // 否则断网后界面会一直显示"✓ 已同步"，用户以为还在正常工作
                st = "未连接网络";
                stColor = RED;
            } else if (synced) {
                st = "✓ 已同步";
                stColor = GREEN;
            } else if (r != null) {
                // 分级文案：未连接网络 / 全部源超时 / 域名解析失败 / SSL 失败
                st = r.text;
                stColor = RED;
            } else if (FloatingClockService.usingCachedOffset) {
                st = "缓存校准 · 校时中";
                stColor = SUB;
            } else {
                st = "等待同步";
                stColor = SUB;
            }
        }
        if (!st.equals(lastSyncText)) {
            lastSyncText = st;
            tvMainSync.setText(st);
            android.util.Log.d("MSClock", "同步行 " + st);
        }
        tvMainSync.setTextColor(stColor);

        // 部分源失败 → 红色明细行
        String ft = TimeSync.lastFailText;
        if (!syncing && ft != null && !ft.isEmpty()) {
            tvFail.setVisibility(View.VISIBLE);
            setTextIfChanged(tvFail, "未通过: " + ft);
        } else {
            tvFail.setVisibility(View.GONE);
        }

        // 正常→失败跃变时弹窗告知原因；后台重校成功则自动关闭
        // 用 networkOk：断网时系统缓存时间源成功不代表校时成功，应提示用户
        boolean okNow = (r != null && r.networkOk);
        if (!syncing && !okNow && r != null && lastOkState) {
            lastOkState = false;
            String msg = r.text + (ft == null || ft.isEmpty() ? "" : "\n\n" + ft);
            try {
                if (!isFinishing() && !isDestroyed() && failDialog == null) {
                    android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                            .setTitle("时间同步失败")
                            .setMessage(msg)
                            .setPositiveButton("知道了", null)
                            .create();
                    dlg.setOnDismissListener(d -> {
                        if (failDialog == d) failDialog = null;
                    });
                    dlg.show();
                    failDialog = dlg;
                }
            } catch (Throwable ignored) {
            }
        } else if (okNow) {
            lastOkState = true;
            if (failDialog != null) {
                try {
                    failDialog.dismiss();
                } catch (Throwable ignored) {
                }
                failDialog = null;
            }
        }

        // 开启/关闭按钮文案与配色：状态变化时才替换 Drawable，避免每 tick 重建
        boolean on = FloatingClockService.isAlive();   // 以"服务+窗口真实存活"为准
        boolean granted = overlayGranted;
        if (!toggleDrawn || on != lastToggleOn || granted != lastToggleGranted) {
            toggleDrawn = true;
            lastToggleOn = on;
            lastToggleGranted = granted;
            TextView tl = (TextView) mainToggleCard.getChildAt(0);
            if (on) {
                tl.setText("关闭悬浮时钟");
                mainToggleCard.setBackground(bgToggleOn);
            } else if (granted) {
                tl.setText("开始悬浮时钟");
                mainToggleCard.setBackground(bgToggleOff);
            } else {
                tl.setText("开始悬浮时钟（需授权）");
                mainToggleCard.setBackground(bgToggleOff);
            }
        }

        updatePermissionBanner();
    }

    private static void setTextIfChanged(TextView tv, String s) {
        if (!android.text.TextUtils.equals(tv.getText(), s)) tv.setText(s);
    }

    private void refreshOverlayGranted() {
        overlayGranted = Settings.canDrawOverlays(this);
    }

    private void toggleFloating() {
        android.util.Log.d("MSClock", "toggleFloating alive=" + FloatingClockService.isAlive());
        if (FloatingClockService.isAlive()) {
            stopClock();
        } else {
            startClock();
        }
        handler.postDelayed(this::updateValues, 600);
    }

    /** 开启悬浮钟（可由按钮或外部 intent cmd=start 调用） */
    private void startClock() {
        refreshOverlayGranted();
        if (!overlayGranted) {
            toast("正在打开悬浮窗授权…");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable t) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            }
            updatePermissionBanner();
            return;
        }
        FloatingClockService.userClosed = false;   // 用户重新开启 → 允许服务常驻
        // 服务已存活时 onStartCommand 会直接复用，不再先 stop 再 start（避免生命周期竞态）
        Intent i = new Intent(this, FloatingClockService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            FloatingClockService.fgStartPending = true;
            startForegroundService(i);
        } else {
            startService(i);
        }
        // 用非模态 Toast 做即时手势引导：模态 Dialog 会拦截用户/自动化测试的后续点击，
        // 完整说明放在用户主动点击的 ⓘ 帮助页里。
        toast("已开启 · 拖动移动 / 捏合缩放 / 长按约1秒关闭\n完整帮助见右上角 ⓘ");
    }

    /** 关闭悬浮钟（可由按钮或外部 intent cmd=stop 调用） */
    private void stopClock() {
        stopService(new Intent(this, FloatingClockService.class));
        FloatingClockService.userClosed = true;   // 明确关闭意图：禁止系统粘性复活
        toast("已关闭悬浮时钟");
    }

    private void updatePermissionBanner() {
        View banner = findViewById(100);
        if (banner != null) banner.setVisibility(overlayGranted ? View.GONE : View.VISIBLE);
    }

    private void askNotification() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 帮助与引导
    /** 完整帮助页：取代原来一闪而过的 Toast，四种手势一次讲清 */
    private void showHelp() {
        String msg = "【悬浮窗手势】\n"
                + "· 单击：打开本应用\n"
                + "· 拖动：移动位置，松手自动吸附边缘\n"
                + "· 双指捏合：缩放大小\n"
                + "· 长按约 1 秒：关闭悬浮时钟\n\n"
                + "【时间源】\n"
                + "默认综合 14 个网络源加权校时，可在「时间源」指定单一平台。\n"
                + "断网时会明确提示，不会误报「已同步」。\n\n"
                + "【省电】\n"
                + "设置中关闭「显示毫秒」进入秒级模式，熄屏自动暂停刷新。";
        new android.app.AlertDialog.Builder(this)
                .setTitle("使用帮助")
                .setMessage(msg)
                .setPositiveButton("知道了", null)
                .show();
    }

    /**
     * 依当前可见性重建顶栏热区。返回按钮在 MAIN 页 GONE，需在切到子页后重新挂 delegate。
     * 一个父容器只能挂一个 delegate，故用组合 delegate 同时覆盖返回与帮助。
     */
    private void refreshHeaderTouchDelegates() {
        if (header == null) return;
        float d = getResources().getDisplayMetrics().density;
        android.view.TouchDelegate helpD = makeTouchDelegate(header, helpBtn, 48, d);
        android.view.TouchDelegate backD = makeTouchDelegate(header, tvBack, 48, d);
        android.view.TouchDelegate[] list = (backD == null)
                ? new android.view.TouchDelegate[]{helpD}
                : new android.view.TouchDelegate[]{backD, helpD};
        header.setTouchDelegate(new MultiTouchDelegate(list, helpBtn));
    }

    /** 为单个子 view 构造扩展到 minDp 见方的 TouchDelegate（不改变布局尺寸） */
    private static android.view.TouchDelegate makeTouchDelegate(
            ViewGroup parent, View child, float minDp, float d) {
        if (child.getVisibility() != View.VISIBLE) return null;
        android.graphics.Rect rect = new android.graphics.Rect();
        child.getHitRect(rect);
        int minPx = Math.round(minDp * d);
        int cx = (rect.left + rect.right) / 2;
        int cy = (rect.top + rect.bottom) / 2;
        int half = Math.max(minPx / 2, Math.max(rect.width(), rect.height()) / 2);
        rect.left = cx - half;
        rect.right = cx + half;
        rect.top = cy - half;
        rect.bottom = cy + half;
        return new android.view.TouchDelegate(rect, child);
    }

    /** 组合多个 TouchDelegate：ViewGroup 只能挂一个 delegate，这里按触摸事件逐个转发 */
    private static final class MultiTouchDelegate extends android.view.TouchDelegate {
        private final android.view.TouchDelegate[] delegates;

        MultiTouchDelegate(android.view.TouchDelegate[] delegates, View anchor) {
            super(new android.graphics.Rect(), anchor);
            this.delegates = delegates;
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            for (android.view.TouchDelegate d : delegates) {
                if (d.onTouchEvent(event)) return true;
            }
            return false;
        }
    }

    // ------------------------------------------------------------ 工具
    private String cardName(String key) {
        if ("auto".equals(key)) return "综合";
        String n = TimeSync.nameOf(key);
        return n == null ? key : n;
    }

    private String cardDomain(String key) {
        if ("auto".equals(key)) return "多源加权";
        return TimeSync.domainOf(key);
    }

    private int cardColor(String key) {
        if ("auto".equals(key)) return BLUE;
        return TimeSync.colorOf(key);
    }

    /** 时间格式化委托给可单测的 TimeMath（时区偏移显式传入，避免格式化内部依赖系统时区） */
    private static String fmt(long ms, int decimals) {
        int offsetSec = java.util.TimeZone.getDefault().getOffset(ms) / 1000;
        return TimeMath.formatClock(ms, decimals >= 1, offsetSec);
    }

    /** 主界面大钟用完整 3 位毫秒，兑现「毫秒悬浮时钟」的产品承诺 */
    private static String fmtMs3(long ms) {
        int offsetSec = java.util.TimeZone.getDefault().getOffset(ms) / 1000;
        return TimeMath.formatClockMs3(ms, offsetSec);
    }

    // 以下工具方法均委托给无状态 UiKit，保持 MainActivity 调用点不变、行为一致
    private TextView sectionLabel(String s) {
        return UiKit.sectionLabel(this, TEXT, s, getResources().getDisplayMetrics().density);
    }

    private TextView bodyText(String s, int size) {
        return UiKit.bodyText(this, TEXT, s, size);
    }

    private TextView pillButton(String s, float d, View.OnClickListener l) {
        return UiKit.pillButton(this, TEXT, s, d, l);
    }

    private TextView pillButtonRepeat(String s, float d, Runnable action) {
        return UiKit.pillButtonRepeat(this, TEXT, s, d, action);
    }

    private GradientDrawable bg(int color, float radius, int strokeColor) {
        return UiKit.bg(this, color, radius, strokeColor);
    }

    private void toast(String s) {
        UiKit.toast(this, s);
    }
}
