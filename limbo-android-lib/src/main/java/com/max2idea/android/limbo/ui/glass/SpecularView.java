package com.max2idea.android.limbo.ui.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/**
 * 高光跟手：玻璃上的亮斑不是画死的，而是跟着触点走。
 *
 * 和上一版（直接 animate().alpha() 淡入淡出 + 位置瞬移）相比，这里换成两条二阶弹簧
 * 逐帧积分（{@link Springs.Axis}）：
 *
 *   - 位置：k=380 / 阻尼 30（ζ≈0.77）。手指移动时亮斑"追"过去，
 *     会略微滞后并轻轻过冲一点 —— 这是"光斑有质量"的来源，瞬移是没有的；
 *   - 强度：k=520 / 阻尼 44（ζ≈0.96），按下 80~120ms 内晕开、松手收回，不过冲。
 *
 * 用真实的帧间隔积分（不是固定 1/60），所以在 90Hz/120Hz 屏上手感一致。
 * 只在"还没停下"时继续要下一帧，静止后彻底不占 CPU。
 */
final class SpecularView extends View {

    /** 位置跟随：刚度 / 阻尼（阻尼 ≈ 2ζ√k，ζ0.77 略有过冲）。 */
    private static final float POS_K = 380f;
    private static final float POS_D = 30f;
    /** 亮度跟随：ζ≈0.96，基本不过冲，亮暗干净。 */
    private static final float GLOW_K = 520f;
    private static final float GLOW_D = 44f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Springs.Axis ax = new Springs.Axis(0f);
    private final Springs.Axis ay = new Springs.Axis(0f);
    private final Springs.Axis glow = new Springs.Axis(0f);
    private final Springs.Axis size = new Springs.Axis(0f);

    private boolean down;
    private boolean ticking;
    private long lastFrame;
    private boolean started;
    /** 按下时给"跟手"的最大半径（一般传控件高度的 1.2 倍）。 */
    private float maxRadius = 96f;

    private final Runnable tick = new Runnable() {
        public void run() {
            ticking = false;
            long now = System.nanoTime();
            float dt = lastFrame == 0 ? 1f / 60f : (now - lastFrame) / 1e9f;
            lastFrame = now;
            if (dt > 0.05f) dt = 0.05f;      // 掉帧时不要让弹簧"跳"
            if (dt < 0.004f) dt = 0.004f;

            boolean moving = ax.step(POS_K, POS_D, dt);
            moving |= ay.step(POS_K, POS_D, dt);
            moving |= glow.step(GLOW_K, GLOW_D, dt);
            moving |= size.step(GLOW_K, GLOW_D, dt);

            invalidate();
            if (moving) {
                ticking = true;
                postOnAnimation(this);
            } else {
                lastFrame = 0;
            }
        }
    };

    SpecularView(Context ctx) {
        super(ctx);
        setClickable(false);
        setFocusable(false);
        setWillNotDraw(false);
        paint.setColor(0xFFFFFFFF);
        core.setColor(0xFFFFFFFF);
    }

    /** 手指按下 / 移动：亮斑滑到这里，半径按到边缘的距离缩短。 */
    void point(float x, float y, boolean pressed, float radius) {
        down = pressed;
        maxRadius = Math.max(24f, radius);
        if (!started) {
            // 第一次出现：直接落在触点上，不要从屏幕角落飞过来
            ax.snap(x);
            ay.snap(y);
            size.snap(maxRadius * 0.55f);
            started = true;
        }
        ax.setTarget(x);
        ay.setTarget(y);
        size.setTarget(maxRadius);
        glow.setTarget(1f);
        startTick();
    }

    /** 松手：亮度收回，位置停在原地（不跟着回弹）。 */
    void release() {
        down = false;
        glow.setTarget(0f);
        size.setTarget(maxRadius * 0.6f);
        startTick();
    }

    private void startTick() {
        if (ticking) return;
        ticking = true;
        lastFrame = 0;
        postOnAnimation(tick);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float g = glow.value;
        if (g <= 0.01f || !started) return;

        float r = Math.max(8f, size.value);
        // 整体提亮：参考实现按下叠的是 8% 白，这里取 6%，避免整条底栏发灰
        paint.setShader(null);
        paint.setColor(argb(0.06f * g, 255));
        canvas.drawRect(0f, 0f, getWidth(), getHeight(), paint);
        paint.setColor(0xFFFFFFFF);

        // 外层：一大片柔光，负责"玻璃表面被照亮"
        float outer = down ? 0.15f : 0.11f;
        RadialGradient wide = new RadialGradient(ax.value, ay.value, r,
                new int[]{
                        argb(outer * g, 255),
                        argb(outer * 0.42f * g, 255),
                        argb(0f, 255)},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        paint.setShader(wide);
        canvas.drawCircle(ax.value, ay.value, r, paint);

        // 内层：贴着触点的一小团高光，负责"有厚度"
        float rc = r * 0.42f;
        RadialGradient hot = new RadialGradient(ax.value, ay.value, rc,
                new int[]{argb(0.08f * g, 255), argb(0f, 255)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        core.setShader(hot);
        canvas.drawCircle(ax.value, ay.value, rc, core);

        paint.setShader(null);
        core.setShader(null);
    }

    private static int argb(float a, int rgb) {
        int ia = (int) (Math.max(0f, Math.min(1f, a)) * 255f);
        return (ia << 24) | (rgb & 0x00FFFFFF);
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        return false;
    }
}
