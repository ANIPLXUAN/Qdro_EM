package com.max2idea.android.limbo.ui.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 底栏上那颗会跑的胶囊（对应参考实现 LiquidBottomTabs 里那个独立的 thumb 层）。
 *
 * 为什么要单独一层：原来"选中"是每一项自己画 nav_item_pill 的 selected 背景，
 * 切换是瞬时的、两项之间没有过渡。把它提出来变成一颗唯一的胶囊之后：
 *   - 它能在两项之间连续滑（NavDrag 的 value 是浮点下标）；
 *   - 按下去会鼓起来、被甩的时候会被拉扁（NavDrag 的挤压）；
 *   - 中途跨越两项时胶囊宽度也是插值的，不会"跳一下换格子"。
 *
 * 视觉口径对齐 iOS 26 Liquid Glass：胶囊是**中性白玻璃**，不跟主题蓝走。
 *   - 底色是很淡的白（0x24 → 按压 0x3D），描边是亮一档的白（0x66 → 0x99）；
 *   - 高光只铺上半部，像玻璃盖受光，而不是整块泛白；
 *   - 底部内侧压一条暗边，给厚度；
 *   - 按下再叠一层左上角径向柔光，读作"被指腹压亮的凸透镜"。
 */
final class NavThumb extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float cx;
    private float cy;
    private float halfW;
    private float halfH;
    private float sx = 1f;
    private float sy = 1f;
    private float press;
    /** 圆角上限：原 nav_item_pill.xml 写的是 22dp，这里必须一致，否则静止态一眼看出换过 */
    private final float radius;

    NavThumb(Context ctx) {
        super(ctx);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        float d = ctx.getResources().getDisplayMetrics().density;
        radius = CornerStyle.isEnabled(ctx) ? 22f * d : 0f;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(0.75f * d, 1f));
        stroke.setColor(0xFFFFFFFF);
        gloss.setStyle(Paint.Style.FILL);
        shade.setStyle(Paint.Style.FILL);
        glow.setStyle(Paint.Style.FILL);
    }

    /** 几何位置（px，相对底栏容器）。cx 是胶囊中心，halfW 是"一格"的半宽。 */
    void setGeometry(float cx, float cy, float halfW, float halfH) {
        if (this.cx == cx && this.cy == cy && this.halfW == halfW && this.halfH == halfH) return;
        this.cx = cx;
        this.cy = cy;
        this.halfW = halfW;
        this.halfH = halfH;
        invalidate();
    }

    void setScale(float sx, float sy) {
        if (this.sx == sx && this.sy == sy) return;
        this.sx = sx;
        this.sy = sy;
        invalidate();
    }

    /**
     * 按下进度 0..1。
     * iOS 里胶囊按下会"变成玻璃"：底色变实、描边变亮、正面压一层高光。
     */
    void setPress(float p) {
        if (this.press == p) return;
        this.press = p;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (halfW <= 0f || halfH <= 0f) return;
        float hw = halfW * sx;
        float hh = halfH * sy;
        rect.set(cx - hw, cy - hh, cx + hw, cy + hh);
        // 圆角：跟随 22dp（和原 drawable 一致），但不超过半高/半宽
        float r = Math.min(radius, Math.min(hh, hw));

        fill.setAlpha(Math.round(0x24 + (0x3D - 0x24) * press));
        stroke.setAlpha(Math.round(0x66 + (0x99 - 0x66) * press));
        canvas.drawRoundRect(rect, r, r, fill);
        canvas.drawRoundRect(rect, r, r, stroke);

        // 上半部竖向高光：只在"盖子"上，给玻璃盖的形
        LinearGradient g = new LinearGradient(rect.left, rect.top, rect.left, rect.centerY(),
                argb(0.12f + 0.18f * press), argb(0f), Shader.TileMode.CLAMP);
        gloss.setShader(g);
        canvas.drawRoundRect(rect, r, r, gloss);
        gloss.setShader(null);

        // 底部内侧暗边：玻璃厚度
        LinearGradient sh = new LinearGradient(rect.left, rect.centerY(), rect.left, rect.bottom,
                argb(0f), argb(0.10f), Shader.TileMode.CLAMP);
        shade.setShader(sh);
        canvas.drawRoundRect(rect, r, r, shade);
        shade.setShader(null);

        // 按下时左上柔光：像一颗被指腹压亮的凸透镜
        if (press > 0.01f) {
            float gr = Math.max(hw, hh) * 1.1f;
            RadialGradient rg = new RadialGradient(rect.left + hw * 0.6f, rect.top + hh * 0.5f, gr,
                    argb(0.18f * press), argb(0f), Shader.TileMode.CLAMP);
            glow.setShader(rg);
            canvas.drawRoundRect(rect, r, r, glow);
            glow.setShader(null);
        }
    }

    private static int argb(float a) {
        int ia = (int) (Math.max(0f, Math.min(1f, a)) * 255f);
        return (ia << 24) | 0x00FFFFFF;
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        return false;
    }
}
