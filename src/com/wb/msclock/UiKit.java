package com.wb.msclock;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 通用 UI 构建工具（从 MainActivity 抽出）。
 * 无自身状态，所有方法接收 Context 与显式参数，便于复用与主界面瘦身。
 */
public final class UiKit {
    private UiKit() { }

    /** 通用白卡容器 */
    public static LinearLayout card(Context c, int cardColor, float d) {
        LinearLayout view = new LinearLayout(c);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackground(bg(c, cardColor, 14 * d, 1));
        view.setPadding((int) (16 * d), (int) (14 * d), (int) (16 * d), (int) (14 * d));
        return view;
    }

    public static TextView sectionLabel(Context c, int textColor, String s, float d) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextColor(textColor);
        tv.setTextSize(14);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (18 * d);
        lp.bottomMargin = (int) (10 * d);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static TextView bodyText(Context c, int textColor, String s, int size) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextSize(size);
        tv.setTextColor(textColor);
        return tv;
    }

    public static TextView pillButton(Context c, int textColor, String s, float d,
                                      View.OnClickListener l) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextSize(18);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(bg(c, 0xFFF2F5FA, 100 * d, 0));
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (34 * d), (int) (34 * d));
        lp.leftMargin = (int) (8 * d);
        tv.setLayoutParams(lp);
        return tv;
    }

    /**
     * 可长按连发的圆形按钮：短按触发一次，长按每 110ms 连发一次。
     * 用于手动微调 ±，避免 +14ms 要连点 14 次。尺寸与普通 pillButton 完全一致。
     */
    public static TextView pillButtonRepeat(final Context c, int textColor, String s, float d,
                                            final Runnable action) {
        TextView tv = pillButton(c, textColor, s, d, v -> action.run());
        final android.os.Handler h = new android.os.Handler();
        final Runnable repeat = new Runnable() {
            @Override public void run() {
                action.run();
                h.postDelayed(this, 110);
            }
        };
        tv.setOnLongClickListener(v -> {
            h.postDelayed(repeat, 380);   // 长按 380ms 后开始连发，与单击区分
            return true;                  // 消费长按，避免同时触发单击
        });
        tv.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_UP
                    || a == android.view.MotionEvent.ACTION_CANCEL) {
                h.removeCallbacks(repeat);
            }
            return false;                 // 不消费，保证点击/长按仍生效
        });
        return tv;
    }

    public static GradientDrawable bg(Context c, int color, float radius, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        if (strokeColor != 0) {
            g.setStroke(Math.max(1, (int) (c.getResources().getDisplayMetrics().density)),
                    strokeColor);
        }
        return g;
    }

    public static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    // ---- 图标：用矢量路径自绘，取代 ‹ › ⓘ ○ ● 等 Unicode 字符（不同 ROM 字体渲染不一致、
    //      屏幕阅读器读成标点）。尺寸以 dp 固定，不依赖系统字体度量，故不影响既有布局坐标。

    /** 返回固定尺寸的图像视图。sizeDp 为视觉边长。 */
    public static ImageView icon(Context c, int kind, int color, float sizeDp, float d,
                                 String contentDesc) {
        ImageView iv = new ImageView(c);
        int size = Math.round(sizeDp * d);
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        iv.setImageDrawable(new IconDrawable(kind, color, d, size));
        iv.setContentDescription(contentDesc);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return iv;
    }

    public static final int ICON_BACK = 1;
    public static final int ICON_INFO = 2;
    public static final int ICON_CHEVRON = 3;
    public static final int ICON_RADIO_ON = 4;
    public static final int ICON_RADIO_OFF = 5;

    /** 单选圆圈：选中实心 / 未选中空心，供状态切换时替换 Drawable */
    public static Drawable radioDrawable(boolean on, int onColor, int offColor, float d) {
        int size = Math.round(17 * d);
        return new IconDrawable(on ? ICON_RADIO_ON : ICON_RADIO_OFF,
                on ? onColor : offColor, d, size);
    }

    /** 单一 Drawable 覆盖全部图标种类：无状态、绘制零对象分配（Paint/Path 构造一次） */
    static final class IconDrawable extends Drawable {
        private final int kind, color, size;
        private final float d;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        IconDrawable(int kind, int color, float d, int size) {
            this.kind = kind;
            this.color = color;
            this.d = d;
            this.size = size;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(1.8f * d);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(color);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }

        @Override public void draw(Canvas cv) {
            float w = getBounds().width(), h = getBounds().height();
            float cx = w / 2f, cy = h / 2f, r = Math.min(w, h) * 0.34f;
            cv.save();
            switch (kind) {
                case ICON_BACK:
                    // 左向尖括号：‹
                    path.reset();
                    path.moveTo(cx + r * 0.5f, cy - r);
                    path.lineTo(cx - r * 0.5f, cy);
                    path.lineTo(cx + r * 0.5f, cy + r);
                    cv.drawPath(path, stroke);
                    break;
                case ICON_CHEVRON:
                    // 右向尖括号：›
                    path.reset();
                    path.moveTo(cx - r * 0.45f, cy - r);
                    path.lineTo(cx + r * 0.55f, cy);
                    path.lineTo(cx - r * 0.45f, cy + r);
                    cv.drawPath(path, stroke);
                    break;
                case ICON_INFO:
                    // 圆圈 + i：ⓘ（竖线与点加大，避免小尺寸下糊成一个圆点）
                    stroke.setStrokeWidth(2.0f * d);
                    path.reset();
                    path.addCircle(cx, cy, r * 1.15f, Path.Direction.CW);
                    cv.drawPath(path, stroke);
                    cv.drawLine(cx, cy - r * 0.05f, cx, cy + r * 0.68f, stroke);
                    cv.drawCircle(cx, cy - r * 0.55f, 1.5f * d, fill);
                    break;
                case ICON_RADIO_ON:
                    path.reset();
                    path.addCircle(cx, cy, r * 0.92f, Path.Direction.CW);
                    cv.drawPath(path, stroke);
                    cv.drawCircle(cx, cy, r * 0.48f, fill);
                    break;
                case ICON_RADIO_OFF:
                    path.reset();
                    path.addCircle(cx, cy, r * 0.92f, Path.Direction.CW);
                    cv.drawPath(path, stroke);
                    break;
                default:
                    break;
            }
            cv.restore();
        }

        @Override public void setAlpha(int a) {
            stroke.setAlpha(a);
            fill.setAlpha(a);
            invalidateSelf();
        }

        @Override public void setColorFilter(ColorFilter cf) {
            stroke.setColorFilter(cf);
            fill.setColorFilter(cf);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
}
