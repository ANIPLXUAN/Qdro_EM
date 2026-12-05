package com.max2idea.android.limbo.ui.glass;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/**
 * 液态玻璃参数表。口径对齐 kyant0/Backdrop（iOS 26 Liquid Glass 的公开复刻）。
 *
 * 整条效果链的顺序是固定的，顺序错了就"不对"：
 *
 *   vibrancy(饱和度 ×1.5) → 高斯模糊 8dp → 倒角折射(band + amount) → 色散 → 白边 → 内阴影
 *
 * 三个关键认知（和上一版实现最大的差别）：
 *
 *  1) 折射量必须跟着控件尺寸走。iOS 的 amount 是 24dp 起步、卡片可以到 48dp，
 *     但前提是卡片够大。如果控件短边还不到 2×amount，整块面积都落在折射带里，
 *     出来的就是"糊成一坨"而不是"一块玻璃"——所以统一在 fit() 里按短边钳一次。
 *  2) 折射带 band 是"从边缘往里多深开始弯折"，不是圆角。dock 与卡片都取 24dp，
 *     和圆角(20~24dp)差不多大，这样整圈边缘是渐变曲面，不会在圆角处出现折痕。
 *  3) 饱和度是往上提（×1.5），不是往下压。玻璃是"看清"，不是"灰掉"。
 *
 * 单位一律 dp，进 shader 前乘 k = min(density, 2)。倍率封顶 2× 是硬约束：
 * 3× 屏上不封顶，单帧采样量直接翻倍，渲染时间肉眼可见。
 *
 * 分档参数（dp）：
 *
 *   控件            圆角  band  amount  模糊  depth  色散   白边   底色(夜/日)
 *   底部 Dock       24    24    24      8     0      0      0.5    0.40 / 0.18
 *   卡片            20    24    32      8     1      0.15   0.5    0.26 / 0.12
 *   弹窗            22    24    28      8     1      0.12   0.5    0.30 / 0.12
 *   胶囊按钮        12    12    12      2     0      0      0.5    0.30 / 0.14
 *   开关旋钮        5     5     10      8     0      0.25   0.75   0.34 / 0.16
 */
final class GlassStyle {

    float radiusPx;      // 圆角，px（几何尺寸，按 dp 走，不封顶）
    float bandPx;        // 折射带高度：从边缘往里多深开始弯折
    float refractPx;     // 边缘最大折射位移（向内）
    float depthFx;       // 0/1：整块当凸透镜（卡片、弹窗），边缘额外朝中心偏
    float blurPx;        // 内部模糊半径
    float disp;          // 色散强度 0~1，∝ (x·y)/(半宽·半高)，四角最强
    float rimWidthPx;    // 白边可见宽度
    float rim;           // 白边强度
    float rimFalloff;    // 白边沿线衰减指数，1 = |cos|，四角暗、四边亮
    float sat;           // 饱和度（vibrancy）
    float innerPx;       // 内阴影半径（给"厚度"）
    float innerAmount;   // 内阴影强度
    float shadowPx;      // 外阴影半径（只有全屏的 GlassCards 能画）
    float shadowAmount;  // 外阴影强度
    float[] tint = new float[]{1f, 1f, 1f};
    float tintAmount;    // 底色占比
    float[] light = new float[]{-0.55f, -0.83f}; // 左上受光
    float zoom;          // 兼容旧字段，默认 0（有 zoom 会破坏边缘对齐）

    private GlassStyle() {
    }

    /* ---------------- 基础 ---------------- */

    private static GlassStyle base(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);

        GlassStyle s = new GlassStyle();
        s.sat = 1.5f;
        s.zoom = 0f;
        s.rimFalloff = 1f;
        s.light[0] = -0.55f;
        s.light[1] = -0.83f;
        s.depthFx = 0f;
        s.disp = 0f;
        s.rimWidthPx = 0.5f * k;
        s.rim = night ? 0.50f : 0.55f;
        s.innerPx = 24f * k;
        s.innerAmount = 0.15f;
        s.shadowPx = 24f * k;
        s.shadowAmount = 0.10f;
        s.blurPx = 8f * k;
        if (night) {
            setTint(s, 0x141720);
            s.tintAmount = 0.34f;
        } else {
            setTint(s, 0xFFFFFF);
            s.tintAmount = 0.14f;
        }
        return s;
    }

    /** 卡片默认（旧调用点 GlassStyle.from(...) 走这里）。 */
    static GlassStyle from(Context ctx) {
        return card(ctx);
    }

    /* ---------------- 分档 preset ---------------- */

    /** 圆角跟随总开关：关掉圆角时玻璃本身也是直角。 */
    private static float radius(Context ctx, float dp) {
        return CornerStyle.isEnabled(ctx) ? dp * ctx.getResources().getDisplayMetrics().density : 0f;
    }

    /** 底部 Dock / 导航栏：厚边、强弯折、不色散（整条太大，色散会显脏）。 */
    static GlassStyle dock(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);
        GlassStyle s = base(ctx);
        s.radiusPx = radius(ctx, 24f);
        s.bandPx = 24f * k;
        s.refractPx = 24f * k;
        s.blurPx = 8f * k;
        s.disp = 0f;
        s.rimWidthPx = 0.5f * k;
        s.rim = night ? 0.50f : 0.55f;
        s.innerPx = 24f * k;
        s.innerAmount = 0.14f;
        s.tintAmount = night ? 0.40f : 0.18f;
        return s;
    }

    /** 卡片 / 列表块 / 工具条：depth 打开，边缘多一层朝中心的偏移，像一块厚玻璃。 */
    static GlassStyle card(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);
        GlassStyle s = base(ctx);
        s.radiusPx = radius(ctx, 20f);
        s.bandPx = 24f * k;
        s.refractPx = 32f * k;
        s.depthFx = 1f;
        s.blurPx = 8f * k;
        s.disp = 0.15f;
        s.rimWidthPx = 0.5f * k;
        s.rim = night ? 0.46f : 0.52f;
        s.innerPx = 24f * k;
        s.innerAmount = 0.15f;
        s.shadowPx = 24f * k;
        // 外阴影只在卡片这套参数上开：HIG 里是 24dp / 10%，给大了整片列表发灰
        s.shadowAmount = night ? 0.16f : 0.10f;
        s.tintAmount = night ? 0.26f : 0.12f;
        return s;
    }

    /** 弹窗：比卡片更透一点，否则盖住底下内容看不出是玻璃。 */
    static GlassStyle dialog(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);
        GlassStyle s = base(ctx);
        s.radiusPx = radius(ctx, 22f);
        s.bandPx = 24f * k;
        s.refractPx = 28f * k;
        s.depthFx = 1f;
        s.blurPx = 8f * k;
        s.disp = 0.12f;
        s.rimWidthPx = 0.5f * k;
        s.rim = night ? 0.48f : 0.55f;
        s.innerPx = 24f * k;
        s.innerAmount = 0.15f;
        s.tintAmount = night ? 0.30f : 0.12f;
        return s;
    }

    /** 小胶囊按钮：尺寸小，模糊只能给 2dp，给多了整颗糊掉。 */
    static GlassStyle button(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);
        GlassStyle s = base(ctx);
        s.radiusPx = radius(ctx, 12f);
        s.bandPx = 12f * k;
        s.refractPx = 12f * k;
        s.blurPx = 2f * k;
        s.disp = 0f;
        s.rimWidthPx = 0.5f * k;
        s.rim = night ? 0.52f : 0.58f;
        s.innerPx = 8f * k;
        s.innerAmount = 0.10f;
        s.tintAmount = night ? 0.30f : 0.14f;
        return s;
    }

    /** 开关旋钮：按下才"长"出折射（见 LiquidToggle 的做法），色散给足才像料。 */
    static GlassStyle knob(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        float k = Math.min(d, 2f);
        boolean night = isNight(ctx);
        GlassStyle s = base(ctx);
        s.radiusPx = radius(ctx, 5f);
        s.bandPx = 5f * k;
        s.refractPx = 10f * k;
        s.blurPx = 8f * k;
        s.disp = 0.25f;
        s.rimWidthPx = 0.75f * k;
        s.rim = night ? 0.55f : 0.65f;
        s.innerPx = 6f * k;
        s.innerAmount = 0.12f;
        s.tintAmount = night ? 0.34f : 0.16f;
        return s;
    }

    /* ---------------- 尺寸钳位 ---------------- */

    /**
     * 按控件短边把 band / amount 收进来。
     *
     * 只给"尺寸不定"的控件用（卡片、列表块），固定尺寸的 preset 已经调好了。
     * 经验值：band 不超过短边一半，amount 不超过短边的 0.42——
     * 超过这个比例，边缘的折射带会在中间撞上，画面就从"玻璃"变成"糊"。
     */
    GlassStyle fit(float w, float h) {
        float m = Math.min(w, h);
        if (m <= 0f) return this;
        float bandMax = Math.max(m * 0.5f, 2f);
        if (bandPx > bandMax) bandPx = bandMax;
        float refMax = Math.max(m * 0.42f, 2f);
        if (refractPx > refMax) refractPx = refMax;
        float radMax = m * 0.5f;
        if (radiusPx > radMax) radiusPx = radMax;
        if (innerPx > m * 0.35f) innerPx = m * 0.35f;
        return this;
    }

    /** 按压时临时加色散：手指按下去边缘彩边变明显，是 iOS 那种"活的"细节。 */
    GlassStyle withPressDispersion(float extra) {
        disp = Math.min(0.6f, disp + extra);
        return this;
    }

    /* ---------------- 小工具 ---------------- */

    static boolean isNight(Context ctx) {
        return (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static void setTint(GlassStyle s, int color) {
        s.tint[0] = Color.red(color) / 255f;
        s.tint[1] = Color.green(color) / 255f;
        s.tint[2] = Color.blue(color) / 255f;
    }
}
