package com.max2idea.android.limbo.ui.glass;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * iOS 26 Liquid Toggle（44×26dp 版本）。
 *
 * 几何：轨道 44×26dp 胶囊，knob 22dp 白圆，两侧 padding 2dp，行程 18dp。
 * 颜色：off = 0xFF787878 @20% 半透明灰，on = iOS 绿 34C759。
 * knob 用"液态玻璃"画法：半透明白色竖向渐变（能透出底下轨道颜色）+ 顶部高光 +
 * 底部内阴影 + 细白边，按下时整体轻微鼓胀。
 * 动画：fraction / pressProgress 各一条 ValueAnimator（cubic-bezier 近似 spring）。
 * 手势拖动在 LiquidToggleHook 里接，这里只管画。
 */
public final class LiquidToggleDrawable extends Drawable {

    // 尺寸：轨道 44×26dp，knob 22dp 白圆，两侧 padding 2dp，滑动行程 18dp
    private static final int TRACK_W_DP = 44;
    private static final int TRACK_H_DP = 26;
    private static final int KNOB_SIZE_DP = 22;
    private static final int KNOB_PAD_DP = 2;  // knob 两侧在 track 里的 padding

    /** on 态轨道色：参考 HTML 的 accent（iOS 绿 34C759）。 */
    private static final int TRACK_ON = 0xFF34C759;
    /** off 态轨道色：参考 HTML 的 0xFF787878 @ 20% alpha（半透明灰）。 */
    private static final int TRACK_OFF = 0x33787878;

    private final Context ctx;
    private final float density;

    /** 当前值，0 = off，1 = on，可中间值（拖动中）。 */
    float fraction;
    /** 按压进度，0 = 松开，1 = 按下；按下时 knob 鼓起来。 */
    float pressProgress;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topHighlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bottomShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF knobRect = new RectF();

    /** fraction / pressProgress 的滑动动画。 */
    private ValueAnimator fractionAnim;
    private ValueAnimator pressAnim;
    private Interpolator smooth = buildSmooth();

    /** 外部状态（来自 CheckBox.isChecked()）。 */
    boolean externalChecked;

    /** 手势拖动中（Hook 在用），此时 fraction 不主动跑。 */
    boolean dragging;

    public LiquidToggleDrawable(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    private Interpolator buildSmooth() {
        // iOS spring 近似：PathInterpolator cubic-bezier(0.22, 1, 0.36, 1)
        try {
            return new PathInterpolator(0.22f, 0f, 0.36f, 1f);
        } catch (Throwable t) {
            return new DecelerateInterpolator(1.5f);
        }
    }

    /** 外部（CheckBox.isChecked()）改了值之后调用。 */
    public void setChecked(boolean checked) {
        externalChecked = checked;
        if (!dragging) animateFraction(checked ? 1f : 0f);
    }

    public boolean isChecked() {
        return fraction >= 0.5f;
    }

    /** 拖拽中间值（Hook 调用）。 */
    public void setDragFraction(float f) {
        dragging = true;
        fraction = clamp(f, 0f, 1f);
        invalidateSelf();
    }

    /** 松手，吸附到最近的 0/1，然后触发 press 动画回收。 */
    public void snap() {
        if (!dragging) return;
        dragging = false;
        boolean on = fraction >= 0.5f;
        externalChecked = on;
        animateFraction(on ? 1f : 0f);
        animatePress(0f);
    }

    public void press() {
        animatePress(1f);
    }

    public void release() {
        animatePress(0f);
    }

    private void animateFraction(float target) {
        if (fractionAnim != null && fractionAnim.isRunning()) fractionAnim.cancel();
        fractionAnim = ValueAnimator.ofFloat(fraction, target);
        fractionAnim.setDuration(260L);
        fractionAnim.setInterpolator(smooth);
        fractionAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                fraction = (Float) a.getAnimatedValue();
                invalidateSelf();
            }
        });
        fractionAnim.start();
    }

    private void animatePress(float target) {
        if (pressAnim != null && pressAnim.isRunning()) pressAnim.cancel();
        if (Math.abs(pressProgress - target) < 0.01f) {
            pressProgress = target;
            invalidateSelf();
            return;
        }
        pressAnim = ValueAnimator.ofFloat(pressProgress, target);
        pressAnim.setDuration(180L);
        pressAnim.setInterpolator(smooth);
        pressAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                pressProgress = (Float) a.getAnimatedValue();
                invalidateSelf();
            }
        });
        pressAnim.start();
    }

    /* ==================== Drawable 标准接口 ==================== */

    @Override
    public int getIntrinsicWidth() {
        return Math.round(TRACK_W_DP * density);
    }

    @Override
    public int getIntrinsicHeight() {
        return Math.round(TRACK_H_DP * density);
    }

    /** knob 直径（Hook 用来算拖动行程）。 */
    public float getKnobWidthPx() { return KNOB_SIZE_DP * density; }

    /** track 在 X 方向的真实像素宽。 */
    public float getTrackWidthPx() { return TRACK_W_DP * density; }

    /** knob 的滑动行程 = track - knob - 两侧 padding。 */
    public float getKnobTravelPx() {
        return Math.max((TRACK_W_DP - KNOB_SIZE_DP - KNOB_PAD_DP * 2) * density, 1f);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 0 || h <= 0) return;

        int trackW = Math.min(w, getIntrinsicWidth());
        int trackH = Math.min(h, getIntrinsicHeight());
        // 垂直居中
        int trackTop = bounds.top + (h - trackH) / 2;
        int trackLeft = bounds.left + (w - trackW) / 2;
        trackRect.set(trackLeft, trackTop, trackLeft + trackW, trackTop + trackH);

        float knobSize = KNOB_SIZE_DP * density;
        float pad = KNOB_PAD_DP * density;
        float travel = Math.max(trackRect.width() - pad * 2f - knobSize, 0f);

        float knobCenterX = trackRect.left + pad + knobSize / 2f + travel * fraction;
        float knobCenterY = trackRect.centerY();

        // 按住时整体轻微鼓胀（松手回位）
        float scale = 1f + 0.12f * pressProgress;
        float r = knobSize * scale / 2f;
        knobRect.set(knobCenterX - r, knobCenterY - r,
                knobCenterX + r, knobCenterY + r);

        // ---- 轨道：胶囊 ----
        int trackColor = lerpColor(TRACK_OFF, TRACK_ON, fraction);
        trackPaint.setColor(trackColor);
        trackPaint.setStyle(Paint.Style.FILL);
        float trackR = trackRect.height() / 2f;
        canvas.drawRoundRect(trackRect, trackR, trackR, trackPaint);

        // ---- Knob：液态玻璃白圆 ----
        // 半透明白色竖向渐变：上半更亮，能透出底下的轨道颜色（on 时泛绿、off 时泛灰）
        knobPaint.setStyle(Paint.Style.FILL);
        knobPaint.setShader(new LinearGradient(0f, knobRect.top, 0f, knobRect.bottom,
                0xECFFFFFF, 0xB8FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawCircle(knobCenterX, knobCenterY, r, knobPaint);
        knobPaint.setShader(null);

        // 顶部镜面高光（径向渐变，集中在上半）
        topHighlight.setStyle(Paint.Style.FILL);
        topHighlight.setShader(new RadialGradient(knobCenterX, knobCenterY - r * 0.42f, r * 0.95f,
                0x7AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawCircle(knobCenterX, knobCenterY, r, topHighlight);
        topHighlight.setShader(null);

        // 下半内阴影：玻璃底部厚度
        canvas.save();
        canvas.clipRect(knobRect.left, knobCenterY, knobRect.right, knobRect.bottom);
        bottomShadow.setStyle(Paint.Style.FILL);
        bottomShadow.setShader(new LinearGradient(0f, knobCenterY, 0f, knobRect.bottom,
                0x00000000, 0x26000000, Shader.TileMode.CLAMP));
        canvas.drawCircle(knobCenterX, knobCenterY, r, bottomShadow);
        bottomShadow.setShader(null);
        canvas.restore();

        // 玻璃边缘细描边（外沿白 + 内沿轻微暗边，增强"镜片"感）
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(0.9f * density);
        strokePaint.setColor(0x8CFFFFFF);
        canvas.drawCircle(knobCenterX, knobCenterY, r - strokePaint.getStrokeWidth() * 0.5f, strokePaint);

        // 轨道按下反馈
        if (pressProgress > 0.02f) {
            strokePaint.setColor(Color.argb(
                    (int) (0x33 * pressProgress), 0xFF, 0xFF, 0xFF));
            strokePaint.setStrokeWidth(0.75f * density);
            canvas.drawRoundRect(trackRect, trackR, trackR, strokePaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        trackPaint.setAlpha(alpha);
        knobPaint.setAlpha(alpha);
        topHighlight.setAlpha(alpha);
        bottomShadow.setAlpha(alpha);
        strokePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        trackPaint.setColorFilter(colorFilter);
        knobPaint.setColorFilter(colorFilter);
        topHighlight.setColorFilter(colorFilter);
        bottomShadow.setColorFilter(colorFilter);
        strokePaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return android.graphics.PixelFormat.TRANSLUCENT;
    }

    @Override
    public boolean isStateful() { return true; }

    @Override
    protected boolean onStateChange(int[] state) {
        boolean checked = false;
        boolean pressed = false;
        for (int s : state) {
            if (s == android.R.attr.state_checked || s == android.R.attr.state_selected) checked = true;
            if (s == android.R.attr.state_pressed) pressed = true;
        }
        setChecked(checked);
        if (pressed) press(); else release();
        return true;
    }

    /* ==================== 工具 ==================== */

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    /** 两个 sRGB 颜色按 fraction 线性插值。 */
    private static int lerpColor(int a, int b, float t) {
        t = clamp(t, 0f, 1f);
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF, aa = (a >> 24) & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF, ba = (b >> 24) & 0xFF;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        int al = Math.round(aa + (ba - aa) * t);
        return (al << 24) | (r << 16) | (g << 8) | bl;
    }
}
