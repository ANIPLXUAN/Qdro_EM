package com.max2idea.android.limbo.ui.glass;

import android.animation.ValueAnimator;
import android.view.animation.LinearInterpolator;

/**
 * 阻尼弹簧。全 app 的动效只用这一套曲线，不再混用 animate() 的固定时长。
 *
 * 参数口径照 iOS 的 spring(response:dampingFraction:) 折算：
 *   - stiffness 越大回得越快（≈ 1/response²）；
 *   - damping 是阻尼比：1 = 临界阻尼不冲过头，0.6~0.7 = 轻微过冲，0.5 以下会晃两下；
 *   - velocity 是初速度，会被接住——甩得越快冲得越远，所以同一个动作因手速不同而不同。
 *
 * 位移公式（欠阻尼阶跃响应）：
 *   x(t) = 1 - e^(-ζωt) * ( cos(ωd·t) + ζω/ωd · sin(ωd·t) )
 * 传入 velocity 时再叠一项 e^(-ζωt)·sin(ωd·t)/ωd · v0。
 *
 * 三条曲线是分开的，不能合并成一条（iOS 就是这么做的）：
 *   - 位置/按压：ζ=1    k=1000  → 干脆，不过冲
 *   - 形变 X    ：ζ=0.6  k=250   → 横向略冲过头
 *   - 形变 Y    ：ζ=0.7  k=250   → 纵向回得稳一点
 * X/Y 用不同阻尼，挤压才会"活"，否则两个方向同步缩放，看着像一张图在缩放。
 */
final class Springs {

    /** 单值回调。 */
    interface Step {
        void onStep(float v);
    }

    /** 双值回调（X/Y 分开跑两条弹簧）。 */
    interface Pair {
        void onStep(float x, float y);
    }

    private Springs() {
    }

    static ValueAnimator run(float from, float to, float velocity,
                             float stiffness, float damping, Step step) {
        float w0 = (float) Math.sqrt(stiffness);
        // ζ 必须严格小于 1：等于 1 时 ωd=0，下面要除以 ωd，会算出 NaN（视图直接消失）
        float zeta = Math.min(0.999f, Math.max(0.25f, damping));
        // 约 5.5 个时间常数后基本静止；下限 240ms 是手感底线，再快就"闪"了
        long duration = (long) Math.max(240f, Math.min(900f, 5.5f / (zeta * w0) * 1000f));

        final float span = to - from;
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(duration);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                float t = ((Float) a.getAnimatedValue()).floatValue() * duration / 1000f;
                float wd = w0 * (float) Math.sqrt(1f - zeta * zeta);
                float e = (float) Math.exp(-zeta * w0 * t);
                float base = 1f - e * ((float) Math.cos(wd * t)
                        + (zeta * w0 / wd) * (float) Math.sin(wd * t));
                float kick = velocity * e * (float) Math.sin(wd * t) / wd;
                step.onStep(from + span * base + kick);
            }
        });
        anim.start();
        return anim;
    }

    /**
     * 两个方向各跑一条弹簧，参数可以不同——按压缩放必须这样：
     * 横向 ζ 小一点（冲过头）、纵向 ζ 大一点（回得稳），看起来才像被手指捏了一下。
     *
     * @return {xAnim, yAnim}，调用方负责 cancel
     */
    static ValueAnimator[] run2(final float fx, final float tx, final float fy, final float ty,
                                float kx, float zx, float ky, float zy, final Pair step) {
        final float[] cur = new float[]{fx, fy};

        ValueAnimator ax = run(fx, tx, 0f, kx, zx, new Step() {
            public void onStep(float v) {
                cur[0] = v;
                step.onStep(cur[0], cur[1]);
            }
        });
        ValueAnimator ay = run(fy, ty, 0f, ky, zy, new Step() {
            public void onStep(float v) {
                cur[1] = v;
                step.onStep(cur[0], cur[1]);
            }
        });
        return new ValueAnimator[]{ax, ay};
    }

    static void cancel(ValueAnimator[] anims) {
        if (anims == null) return;
        for (int i = 0; i < anims.length; i++) {
            if (anims[i] != null) {
                try {
                    anims[i].cancel();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 只关心 0→1 的进度，带一点过冲，用于面板长出来。 */
    static ValueAnimator grow(float stiffness, float damping, Step step) {
        return run(0f, 1f, 0f, stiffness, damping, step);
    }

    /* ==================================================================
     * 逐帧积分版：需要"接住上一次的速度"时用它（高光跟手、拖拽跟手）
     * ================================================================== */

    /** 一个自由度的二阶弹簧状态。 */
    static final class Axis {
        float value;
        float target;
        float velocity;

        Axis(float value) {
            this.value = value;
            this.target = value;
        }

        void setTarget(float t) {
            target = t;
        }

        void snap(float v) {
            value = v;
            target = v;
            velocity = 0f;
        }

        /** 半隐式欧拉一步。dt 建议 1/60。返回 true 表示还没停下。 */
        boolean step(float stiffness, float damping, float dt) {
            float a = (target - value) * stiffness - velocity * damping;
            velocity += a * dt;
            value += velocity * dt;
            return Math.abs(target - value) > 0.01f || Math.abs(velocity) > 0.01f;
        }
    }
}
