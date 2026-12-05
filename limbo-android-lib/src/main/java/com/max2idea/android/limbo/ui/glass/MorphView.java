package com.max2idea.android.limbo.ui.glass;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 菜单的"水珠长成菜单"过程（融合 + 形变）。
 *
 * 不做两张图交叉淡化，而是让**同一块玻璃**从按钮的矩形一路插值到菜单的矩形：
 * 位置、宽高、圆角同时弹簧过渡，中途顺着生长方向被拉长，到位再回弹——
 * 看起来就是从按钮里被拽出来的一滴，而不是凭空弹出。
 *
 * 和上一版相比改了三处（上一版是"纵向 6% 均匀拉长"，所以不管往哪边长都是同一个形变）：
 *
 *  1) 拉伸方向跟着生长方向走：向下展开就朝下拽、向右展开就朝右拽；
 *     横纵不同步，才像有粘性的液体；
 *  2) 只拉"前缘"那条边，靠按钮的那条边不动 —— 这是"还连着"的关键，
 *     两边一起拉长就变成了单纯的缩放；
 *  3) 拉伸量按位移量缩放：小菜单小形变，大菜单才甩得开，不会所有弹出都一个样。
 */
final class MorphView extends View {

    /** 最大拉伸比例（相对于目标尺寸）。 */
    private static final float STRETCH = 0.055f;
    /** 拉长的同时横向收窄多少（体积守恒的错觉）。 */
    private static final float NECK = 0.42f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF now = new RectF();

    private final RectF from = new RectF();
    private final RectF to = new RectF();
    private float fromRadius;
    private float toRadius;
    private float progress;
    private float alpha = 1f;
    private ValueAnimator anim;

    MorphView(Context ctx) {
        super(ctx);
        setWillNotDraw(false);
        fill.setStyle(Paint.Style.FILL);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(ctx.getResources().getDisplayMetrics().density);
        rim.setColor(0x66FFFFFF);
    }

    void setColors(boolean night, float radiusFrom, float radiusTo) {
        fill.setColor(night ? 0xCC161A22 : 0xE6FFFFFF);
        rim.setColor(night ? 0x33FFFFFF : 0x99FFFFFF);
        fromRadius = radiusFrom;
        toRadius = radiusTo;
    }

    /** 从按钮矩形长到面板矩形；结束后自己从父容器移除。 */
    void play(RectF anchor, RectF target, float radiusAnchor, float radiusTarget,
              final Runnable onEnd) {
        from.set(anchor);
        to.set(target);
        fromRadius = radiusAnchor;
        toRadius = radiusTarget;
        progress = 0f;
        alpha = 1f;
        setAlpha(1f);
        setVisibility(VISIBLE);

        cancel();
        anim = Springs.run(0f, 1f, 0f, 150f, 0.78f, new Springs.Step() {
            public void onStep(float v) {
                progress = v;
                // 前段维持不透明，最后 35% 淡出，把画面交给真正的玻璃面板
                alpha = 1f - Math.max(0f, Math.min(1f, (v - 0.62f) / 0.38f));
                setAlpha(alpha);
                invalidate();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator a) {
                if (onEnd != null) onEnd.run();
            }
        });
    }

    void cancel() {
        if (anim != null) {
            try {
                anim.cancel();
            } catch (Throwable ignored) {
            }
            anim = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (from.isEmpty() || to.isEmpty()) return;

        float p = progress;
        float l = lerp(from.left, to.left, p);
        float t = lerp(from.top, to.top, p);
        float r = lerp(from.right, to.right, p);
        float b = lerp(from.bottom, to.bottom, p);

        // 生长方向：看哪条边走得远，就把"前缘"往那边拉
        float dx = to.right - from.right;
        float dy = to.bottom - from.bottom;
        boolean vertical = Math.abs(dy) >= Math.abs(dx);
        float moved = vertical ? Math.abs(dy) : Math.abs(dx);

        // 拉伸量按位移量缩放：小菜单小形变
        float scale = clamp(moved / 220f, 0.35f, 1.6f);
        float s = (float) Math.sin(clamp(p, 0f, 1f) * (float) Math.PI) * STRETCH * scale;

        if (vertical) {
            float extra = (b - t) * s;
            if (dy >= 0) b += extra; else t -= extra;      // 只动前缘
            float neck = (r - l) * s * NECK * 0.5f;
            l += neck;
            r -= neck;
        } else {
            float extra = (r - l) * s;
            if (dx >= 0) r += extra; else l -= extra;
            float neck = (b - t) * s * NECK * 0.5f;
            t += neck;
            b -= neck;
        }

        if (r - l < 2f) r = l + 2f;
        if (b - t < 2f) b = t + 2f;

        now.set(l, t, r, b);

        // 圆角：用 sqrt 提前收边，四角在"水珠"阶段就已经是圆的，不是最后一下才变圆
        float rp = (float) Math.sqrt(clamp(p, 0f, 1f));
        float rad = Math.min(Math.min(now.width(), now.height()) / 2f,
                lerp(fromRadius, toRadius, rp));

        path.reset();
        path.addRoundRect(now, rad, rad, Path.Direction.CW);
        canvas.drawPath(path, fill);
        if (alpha > 0.35f) canvas.drawPath(path, rim);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float lerp(float a, float b2, float p) {
        return a + (b2 - a) * p;
    }
}
