package com.max2idea.android.limbo.ui.glass;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.View;

import java.util.WeakHashMap;

/**
 * 页面切换的动效（对外的一层薄封装）。
 *
 * 为什么要有这个类：{@link Springs} 是包内可见的，而切页逻辑在 LimboActivity（另一个包），
 * 直接把 Springs 开出去会把整条参数链露给外面。这里只开两个语义化入口：
 *
 *   slideIn(v, fromX)   从 fromX 滑到 0，同时淡入
 *   slideOut(v, toX, cb) 淡出并滑到 toX，结束后回调（调用方自己判 token）
 *
 * 曲线口径和参考项目一致：位移用"有点过冲"的弹簧（ζ0.9 / k280），
 * 透明度用临界阻尼的快速弹簧（ζ1 / k700）——淡入淡出比位移快一点，
 * 才不会出现"位置还在走、画面已经实了"的割裂感。
 */
public final class GlassMotion {

    /** 位移弹簧：ζ 0.9（几乎不过冲，最后 1px 会轻轻贴上去）。 */
    private static final float K_X = 280f;
    private static final float Z_X = 0.9f;
    /** 入场透明度：临界阻尼，干脆。 */
    private static final float K_IN = 700f;
    /** 出场透明度：比入场更急，退场不能抢戏。 */
    private static final float K_OUT = 820f;

    /** 每个 View 上正在跑的两个动画，切换时要一起掐掉，否则 alpha/translation 会互相打架。 */
    private static final WeakHashMap<View, ValueAnimator[]> RUNNING =
            new WeakHashMap<View, ValueAnimator[]>();

    private GlassMotion() {
    }

    /** 入场：先摆到起点（不可见），再滑进来。 */
    public static void slideIn(View v, float fromX) {
        if (v == null) return;
        cancel(v);
        v.setVisibility(View.VISIBLE);
        v.setAlpha(0f);
        v.setTranslationX(fromX);

        ValueAnimator x = Springs.run(fromX, 0f, 0f, K_X, Z_X, new Springs.Step() {
            public void onStep(float val) {
                v.setTranslationX(val);
            }
        });
        ValueAnimator a = Springs.run(0f, 1f, 0f, K_IN, 1f, new Springs.Step() {
            public void onStep(float val) {
                v.setAlpha(val);
            }
        });
        RUNNING.put(v, new ValueAnimator[]{x, a});
    }

    /**
     * 出场：淡出 + 滑走，结束后回调。
     * 回调里务必自己判一次 token（连点两个 tab 时旧动画的收尾会把新页面 GONE 掉）。
     */
    public static void slideOut(final View v, float toX, final Runnable onEnd) {
        if (v == null) return;
        cancel(v);

        final boolean[] done = new boolean[]{false};
        float fromX = v.getTranslationX();
        ValueAnimator x = Springs.run(fromX, toX, 0f, 400f, 1f, new Springs.Step() {
            public void onStep(float val) {
                v.setTranslationX(val);
            }
        });
        ValueAnimator a = Springs.run(v.getAlpha(), 0f, 0f, K_OUT, 1f, new Springs.Step() {
            public void onStep(float val) {
                v.setAlpha(Math.max(0f, val));
            }
        });
        // cancel() 也会触发 onAnimationEnd，所以要用 done 挡一次：
        // 被新动画打断时不该执行收尾（收尾会把 v 设 GONE）
        a.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            public void onAnimationCancel(Animator anim) {
                cancelled = true;
            }

            public void onAnimationEnd(Animator anim) {
                if (cancelled || done[0]) return;
                done[0] = true;
                if (onEnd != null) onEnd.run();
            }
        });
        RUNNING.put(v, new ValueAnimator[]{x, a});
    }

    /** 掐掉这个 View 上的切页动画（切换、连点、销毁时都要调）。 */
    public static void cancel(View v) {
        if (v == null) return;
        ValueAnimator[] arr = RUNNING.remove(v);
        if (arr == null) return;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == null) continue;
            try {
                arr[i].cancel();
            } catch (Throwable ignored) {
            }
        }
    }
}
