package com.max2idea.android.limbo.ui.glass;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import com.limbo.emu.lib.R;

import java.util.WeakHashMap;

/**
 * 底部导航的选中态：胶囊背景由 nav_item_pill 的 selected 状态负责，
 * 这里统一图标/文字颜色、字重和缩放反馈，主界面和设置页共用。
 *
 * 动效口径（对齐 iOS 的 tab 反馈，和上一版最大的差别）：
 *   上一版是"按下去 + 一条 ζ0.55 的弹簧衰减"，两个方向同一条曲线，
 *   看起来是一张图在缩放，没有"被手指捏住"的质感。
 *   现在是：按下 90ms easeOutCubic 压到 (1.052, 0.944)，松手换 ζ0.5 / k420 的弹簧回弹，
 *   横向过冲、纵向稳，X/Y 用的不是同一条时间线。
 */
public final class NavStyle {

    /** 按下耗时：再短就"闪"，再长就跟不上手指。 */
    private static final long DOWN_MS = 90L;
    /** 松手回弹总时长，覆盖弹簧 5.5 个时间常数（ζ0.5/k420 ≈ 530ms）。 */
    private static final long TOTAL_MS = 640L;

    /** 按下时的挤压量：横向 +5.2%、纵向 -5.6%，纵横不对称才像果冻。 */
    private static final float PRESS_SX = 0.052f;
    private static final float PRESS_SY = -0.056f;

    /** 每个 tab 的"静止"缩放（1.0 或选中态的 1.06），按压在这个基准上叠。 */
    private static final WeakHashMap<View, Float> REST = new WeakHashMap<View, Float>();

    private NavStyle() {
    }

    public static void apply(View item, boolean active) {
        if (item == null) return;
        item.setSelected(active);
        // 选中项报给底栏：那颗会跑的胶囊滑过去（没有装玻璃的底栏时是空操作）
        if (active) LiquidGlassBottomNav.notifySelected(item);

        ImageView icon = findIcon(item);
        TextView label = findLabel(item);
        int color = item.getContext().getResources().getColor(
                active ? R.color.colorPrimary : R.color.text_secondary);

        if (icon != null) {
            icon.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        }
        if (label != null) {
            label.setTextColor(color);
            label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }

        // 选中态用同一条弹簧曲线（ζ1 不过冲），不要用 animate() 的固定时长
        cancelPress(item);
        final View v = item;
        final float from = item.getScaleX();
        final float to = active ? 1.06f : 1f;
        REST.put(item, Float.valueOf(to));
        final ValueAnimator anim = Springs.run(from, to, 0f, 700f, 1f, new Springs.Step() {
            public void onStep(float s) {
                v.setScaleX(s);
                v.setScaleY(s);
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator a) {
                v.setScaleX(to);
                v.setScaleY(to);
            }
        });
        item.setTag(anim);
    }

    /**
     * 点击反馈：像手指按在果冻上——先压下去，再松手回弹。
     *
     * 只用一条动画，但分两段：
     *   [0, 90ms)      easeOutCubic 压到最扁，符合"按下"的心理模型；
     *   [90ms, 640ms]  ζ0.5 / k420 的弹簧从最扁回到 1，会轻微过冲再晃一下。
     * 两段在 90ms 处接得住（p 都等于 1），不会看到断点。
     */
    public static void press(final View item) {
        if (item == null) return;
        // 装了玻璃底栏的话，按压反馈由 NavDrag 负责（胶囊鼓起来 + 整条内容放大），
        // 这里再叠一层 item 缩放就是两个弹簧抢同一块像素，看着抖
        if (LiquidGlassBottomNav.isInstalledFor(item)) return;
        cancelPress(item);
        item.animate().cancel();

        // 基准缩放用 apply() 记下的静止值：选中的 tab 本身是 1.06，
        // 直接在它上面叠挤压，不会出现"按下反而变小"
        Float rest = REST.get(item);
        final float restX = rest != null ? rest.floatValue() : 1f;
        final float restY = restX;
        item.setScaleX(restX);
        item.setScaleY(restY);

        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(TOTAL_MS);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                float ms = ((Float) a.getAnimatedValue()).floatValue() * TOTAL_MS;
                float p;
                if (ms < DOWN_MS) {
                    float u = ms / (float) DOWN_MS;
                    float inv = 1f - u;
                    p = 1f - inv * inv * inv;               // easeOutCubic
                } else {
                    p = springBack((ms - DOWN_MS) / 1000f);
                }
                item.setScaleX(restX * (1f + PRESS_SX * p));
                item.setScaleY(restY * (1f + PRESS_SY * p));
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator a) {
                item.setScaleX(restX);
                item.setScaleY(restY);
                item.setTag(null);
            }
        });
        item.setTag(anim);
    }

    /** 从 1 衰减到 0 的欠阻尼弹簧（ζ0.5 / k420），t 单位秒。 */
    private static float springBack(float t) {
        float w0 = (float) Math.sqrt(420f);
        float z = 0.5f;
        float wd = w0 * (float) Math.sqrt(1f - z * z);
        float e = (float) Math.exp(-z * w0 * t);
        return e * ((float) Math.cos(wd * t) + (z * w0 / wd) * (float) Math.sin(wd * t));
    }

    private static void cancelPress(View item) {
        Object tag = item.getTag();
        if (tag instanceof ValueAnimator) {
            try {
                ((ValueAnimator) tag).cancel();
            } catch (Throwable ignored) {
            }
            item.setTag(null);
        }
    }

    private static ImageView findIcon(View root) {
        if (root instanceof ImageView) return (ImageView) root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ImageView) return (ImageView) c;
                if (c instanceof ViewGroup) {
                    ImageView r = findIcon(c);
                    if (r != null) return r;
                }
            }
        }
        return null;
    }

    private static TextView findLabel(View root) {
        if (root instanceof TextView && !(root instanceof android.widget.EditText)) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof TextView) return (TextView) c;
                if (c instanceof ViewGroup) {
                    TextView r = findLabel(c);
                    if (r != null) return r;
                }
            }
        }
        return null;
    }
}
