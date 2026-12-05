package com.max2idea.android.limbo.ui.glass;

import android.view.View;

/**
 * 底栏拖拽 / 回弹的物理（参考实现 DampedDragAnimation 的 Java 版）。
 *
 * 五条独立弹簧，参数照抄 kyant0 那套（ζ = dampingFraction，k = stiffness）：
 *
 *   value    ζ=1.0  k=1000  → 胶囊在两项之间滑行。必须 ζ=1，过冲会看着像"弹错格"
 *   velocity ζ=0.5  k=300   → 手指速度的衰减，只用来做挤压
 *   press    ζ=1.0  k=1000  → 按下/松开进度
 *   scaleX   ζ=0.6  k=250   → 横向挤压，冲过头
 *   scaleY   ζ=0.7  k=250   → 纵向挤压，回得稳
 *
 * 这里不用闭式解，用逐帧积分的 {@link Springs.Axis}：闭式解在 ζ=1 时分母为 0（上一版踩过），
 * 而且积分版能接住"上一次还没停的速度"，连点不会跳。
 *
 * 两个只有参考实现才有的细节（照搬）：
 *   1) 松手后**不立刻**缩小：等 value 落到目标 2.5% 以内才收，否则胶囊会"边飞边缩"，
 *      看起来像两张图叠在一起；
 *   2) 速度挤压：scaleX /= 1 - clamp(v/10*0.75, ±0.2)、scaleY *= 1 - clamp(v/10*0.25, ±0.2)。
 *      甩得越快横向拉得越长 —— 这是"有惯性"的全部来源，缺了它多快的甩动都一个样。
 */
final class NavDrag {

    interface Host {
        /**
         * 每帧回调。
         *
         * @param value  0..n-1 的浮点下标（胶囊该在哪一格）
         * @param scaleX 已含速度挤压的横向缩放
         * @param scaleY 已含速度挤压的纵向缩放
         * @param lean   整条底栏的惯性偏移（px，最大 4dp）
         * @param press  按下进度 0..1
         */
        void onFrame(float value, float scaleX, float scaleY, float lean, float press);
    }

    /* ---- 五条弹簧：k = stiffness，d = 2ζ√k ---- */
    private static final float K_VALUE = 1000f;
    private static final float D_VALUE = 63.2f;    // ζ=1.0
    private static final float K_PRESS = 1000f;
    private static final float D_PRESS = 63.2f;    // ζ=1.0
    private static final float K_SX = 250f;
    private static final float D_SX = 19.0f;       // ζ=0.6
    private static final float K_SY = 250f;
    private static final float D_SY = 22.1f;       // ζ=0.7
    private static final float K_VEL = 300f;
    private static final float D_VEL = 17.3f;      // ζ=0.5
    /** 惯性偏移回弹，参考实现用 spring(1f, 300f)。 */
    private static final float K_LEAN = 300f;
    private static final float D_LEAN = 34.6f;

    /** 按下时胶囊放大到多少。参考实现是 78/56≈1.39（56dp 的胶囊鼓到 78dp），这里取 1.36。 */
    static final float PRESSED_SCALE = 1.36f;
    /** 松手后允许缩小的时机：value 落到目标的 2.5% 以内。 */
    private static final float SETTLE_FRACTION = 0.025f;
    /** 整条底栏的最大惯性偏移。 */
    static final float LEAN_DP = 4f;

    private final View host;
    private final Host callback;
    private final float dp;

    private final Springs.Axis value = new Springs.Axis(0f);
    private final Springs.Axis press = new Springs.Axis(0f);
    private final Springs.Axis scaleX = new Springs.Axis(1f);
    private final Springs.Axis scaleY = new Springs.Axis(1f);
    private final Springs.Axis velocity = new Springs.Axis(0f);
    private final Springs.Axis lean = new Springs.Axis(0f);

    private int count = 1;
    private float slotW = 1f;
    private boolean pendingRelease;
    private boolean running;
    private long lastNs;

    NavDrag(View host, Host callback) {
        this.host = host;
        this.callback = callback;
        this.dp = host.getResources().getDisplayMetrics().density;
    }

    /* ---------------- 外部调用 ---------------- */

    void configure(int count, float slotWidthPx) {
        this.count = Math.max(1, count);
        this.slotW = Math.max(1f, slotWidthPx);
    }

    /** 直接把胶囊放到第 index 项，不带动画（初次绑定用）。 */
    void snapTo(int index) {
        value.snap(clamp(index, 0, count - 1));
        press.snap(0f);
        scaleX.snap(1f);
        scaleY.snap(1f);
        velocity.snap(0f);
        lean.snap(0f);
        pendingRelease = false;
        emit();
    }

    /** 从外部改了选中项（点按钮/代码切页）：胶囊滑过去。 */
    void animateTo(int index) {
        float target = clamp(index, 0, count - 1);
        value.setTarget(target);
        press.setTarget(1f);
        scaleX.setTarget(PRESSED_SCALE);
        scaleY.setTarget(PRESSED_SCALE);
        // 外部切页不是甩出来的，速度归零，别让挤压残留
        velocity.setTarget(0f);
        pendingRelease = true;
        start();
    }

    /** 手指按下：弹起、放大。 */
    void press() {
        velocity.snap(0f);
        press.setTarget(1f);
        scaleX.setTarget(PRESSED_SCALE);
        scaleY.setTarget(PRESSED_SCALE);
        pendingRelease = false;
        start();
    }

    /**
     * 拖动。dx 是这一帧手指移动的像素（右为正）。
     * value 按格宽换算成"格"，lean 累积成惯性偏移。
     */
    void dragBy(float dx, float dtSec) {
        if (Math.abs(dx) < 0.01f) return;
        float target = clamp(value.target + dx / slotW, 0, count - 1);
        value.setTarget(target);
        // 惯性偏移最多攒一整条宽度，再多的反向拖动要先"还债"，这才是手感
        float lim = slotW * count;
        lean.snap(clamp(lean.value + dx, -lim, lim));
        if (dtSec > 0.0005f) {
            // 归一化成"每秒多少格"，挤压只关心这个量级
            float v = (dx / dtSec) / slotW;
            velocity.setTarget(v);
        }
        pendingRelease = false;
        start();
    }

    /**
     * 松手。
     *
     * @return 应该落到第几项（-1 表示没拖动过，交给原来的点击逻辑）
     */
    int release(boolean dragged) {
        // 松手就断掉"手指速度"：不归零的话挤压会一直挂着，胶囊永远是扁的
        velocity.setTarget(0f);
        lean.setTarget(0f);
        int target = Math.round(clamp(value.value, 0, count - 1));
        value.setTarget(target);
        // 两条路都等"落位再缩"：
        // 拖动松手后胶囊还是大的，一直滑到目标才收；这样紧接着 performClick 触发的
        // animateTo() 不会和它打架（否则会出现"收一下又弹起来"的双跳）
        pendingRelease = true;
        start();
        return dragged ? target : -1;
    }

    /* ---------------- 逐帧推进 ---------------- */

    private void start() {
        if (running) return;
        running = true;
        lastNs = 0L;
        host.postOnAnimation(tick);
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            running = false;
            long now = System.nanoTime();
            float dt = lastNs == 0L ? 1f / 60f : (now - lastNs) / 1e9f;
            lastNs = now;
            if (dt > 0.05f) dt = 0.05f;        // 掉帧时别让弹簧跳一大步

            // k=1000 时 ω≈31.6，一拍就积分到 ω·dt≈1.6，半隐式欧拉会抖。拆成 ≤8ms 的子步，
            // 掉帧也不会把弹簧算爆（这是逐帧积分版唯一的坑）。
            int sub = (int) Math.ceil(dt / 0.008f);
            if (sub < 1) sub = 1;
            float h = dt / sub;
            boolean moving = false;
            for (int i = 0; i < sub; i++) {
                moving |= value.step(K_VALUE, D_VALUE, h);
                moving |= press.step(K_PRESS, D_PRESS, h);
                moving |= scaleX.step(K_SX, D_SX, h);
                moving |= scaleY.step(K_SY, D_SY, h);
                moving |= velocity.step(K_VEL, D_VEL, h);
                moving |= lean.step(K_LEAN, D_LEAN, h);
            }

            value.value = clamp(value.value, 0, count - 1);

            // 等到位再收：这是参考实现里那个"release 要等 value 到目标 2.5%"的规矩
            if (pendingRelease) {
                float span = Math.max(1f, count - 1);
                if (Math.abs(value.value - value.target) < span * SETTLE_FRACTION) {
                    pendingRelease = false;
                    press.setTarget(0f);
                    scaleX.setTarget(1f);
                    scaleY.setTarget(1f);
                    moving = true;
                }
            }

            emit();

            if (moving) {
                running = true;
                host.postOnAnimation(this);
            } else {
                lastNs = 0L;
            }
        }
    };

    /** 把当前状态算成最终值发给 Host。 */
    private void emit() {
        if (callback == null) return;
        float vNorm = velocity.value / 10f;
        float fx = clamp(vNorm * 0.75f, -0.2f, 0.2f);
        float fy = clamp(vNorm * 0.25f, -0.2f, 0.2f);
        float sx = scaleX.value / (1f - fx);   // 甩得快 → 横向拉长
        float sy = scaleY.value * (1f - fy);   // 纵向同时收一点，体积守恒的错觉

        float width = Math.max(1f, slotW * count);
        float frac = clamp(lean.value / width, -1f, 1f);
        float a = Math.abs(frac);
        a = 1f - (1f - a) * (1f - a) * (1f - a);   // EaseOutCubic
        float sign = frac > 0f ? 1f : (frac < 0f ? -1f : 0f);
        float leanPx = LEAN_DP * dp * sign * a;

        callback.onFrame(value.value, sx, sy, leanPx, press.value);
    }

    /** 立刻重发一次（外部布局变化后刷新用）。 */
    void refresh() {
        emit();
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
