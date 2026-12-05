package com.max2idea.android.limbo.socketvideo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 把 RFB 客户端推来的 ARGB 帧缓冲画到屏幕上，并负责把触摸/按键换算回
 * 「虚拟机坐标系」交给 {@link Listener}。
 *
 * <p>只做「等比缩放居中 + 局部重绘」：{@link #submitFrame} 只在 UI 线程
 * 调 {@code invalidate(rect)}，避免每帧整屏刷新。
 */
public class SocketVideoView extends View {

    /** 事件回调，坐标已经换算成 VM 像素坐标。 */
    public interface Listener {
        void onPointer(int buttonMask, int x, int y);

        void onKey(int keysym, boolean down);
    }

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bgPaint = new Paint();
    private final Rect dst = new Rect();
    private final Rect srcRect = new Rect();
    private final RectF letterbox = new RectF();

    private Bitmap bitmap;
    private int vmWidth;
    private int vmHeight;
    private Listener listener;
    private String statusText;
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int lastButtonMask;

    public SocketVideoView(Context context) {
        super(context);
        init();
    }

    public SocketVideoView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        bgPaint.setColor(Color.BLACK);
        statusPaint.setColor(0xFFB0B7C3);
        statusPaint.setTextSize(14f * getResources().getDisplayMetrics().scaledDensity);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setStatus(String text) {
        this.statusText = text;
        invalidate();
    }

    /**
     * 尺寸变化（ServerInit 或 DesktopSize 伪编码）。
     */
    public void onDesktopSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        if (bitmap != null) {
            bitmap.recycle();
        }
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        vmWidth = width;
        vmHeight = height;
        requestLayout();
        invalidate();
    }

    /**
     * 提交一帧。必须来自 UI 线程（Activity 里已经 post 过来）。
     *
     * @param argb  ARGB 像素，y*width+x
     * @param rect  {x, y, w, h} 变化区域
     */
    public void submitFrame(int[] argb, int width, int height, int[] rect) {
        if (bitmap == null || bitmap.isRecycled()
                || bitmap.getWidth() != width || bitmap.getHeight() != height) {
            onDesktopSize(width, height);
            if (bitmap == null) return;
        }
        // setPixels 的 stride 必须用位图自身的宽度，不能用外层传进来的 width
        // （两者在 DesktopSize 与帧并发时会短暂不一致，用错会整帧错位甚至越界）
        final int stride = bitmap.getWidth();
        try {
            bitmap.setPixels(argb, rect[1] * width + rect[0], stride,
                    rect[0], rect[1], rect[2], rect[3]);
        } catch (IllegalArgumentException e) {
            // 帧和 rect 对不上（竞态），整帧重画一次兜底
            bitmap.setPixels(argb, 0, stride, 0, 0, stride, bitmap.getHeight());
            rect = new int[]{0, 0, stride, bitmap.getHeight()};
        }

        if (dst.isEmpty()) {
            invalidate();
            return;
        }
        float sx = dst.width() / (float) vmWidth;
        float sy = dst.height() / (float) vmHeight;
        // 变化区域 → View 坐标
        srcRect.set(
                dst.left + (int) (rect[0] * sx),
                dst.top + (int) (rect[1] * sy),
                dst.left + (int) ((rect[0] + rect[2]) * sx),
                dst.top + (int) ((rect[1] + rect[3]) * sy));
        invalidate(srcRect.left, srcRect.top, srcRect.right + 1, srcRect.bottom + 1);
    }

    public boolean hasFrame() {
        return bitmap != null && !bitmap.isRecycled();
    }

    /**
     * 当前帧里是否存在非黑像素。
     *
     * <p>用来区分「QEMU 真的在推画面」和「推了一片黑」——后者常见于
     * 虚拟机还没开始显示、或用了 egl-headless 但 GPU 没真正出图的情况。
     * 只做稀疏采样，不必扫全图。
     */
    public boolean hasNonBlackContent() {
        if (bitmap == null || bitmap.isRecycled()) return false;
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) return false;
        // 采样 16x16 个格点，够快也够敏感
        int stepX = Math.max(1, w / 16);
        int stepY = Math.max(1, h / 16);
        try {
            for (int y = 0; y < h; y += stepY) {
                for (int x = 0; x < w; x += stepX) {
                    if ((bitmap.getPixel(x, y) & 0x00FFFFFF) != 0) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

        if (bitmap != null && !bitmap.isRecycled() && vmWidth > 0 && vmHeight > 0) {
            computeDst();
            // 等比缩放，边缘用 FILTER 保证看文字时不糊
            canvas.drawBitmap(bitmap, null, dst, paint);
        }

        if (statusText != null && !statusText.isEmpty()) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float tw = statusPaint.measureText(statusText);
            canvas.drawText(statusText, cx - tw / 2f, cy, statusPaint);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeDst();
    }

    private void computeDst() {
        int vw = getWidth();
        int vh = getHeight();
        if (vmWidth <= 0 || vmHeight <= 0 || vw <= 0 || vh <= 0) {
            dst.setEmpty();
            return;
        }
        float scale = Math.min(vw / (float) vmWidth, vh / (float) vmHeight);
        int dw = Math.round(vmWidth * scale);
        int dh = Math.round(vmHeight * scale);
        int left = (vw - dw) / 2;
        int top = (vh - dh) / 2;
        dst.set(left, top, left + dw, top + dh);
        letterbox.set(dst);
    }

    /** 屏幕坐标 → VM 像素坐标；点落在黑边上返回 null。 */
    private int[] toVm(float x, float y) {
        if (dst.isEmpty()) return null;
        if (x < dst.left || x > dst.right || y < dst.top || y > dst.bottom) return null;
        int vx = (int) ((x - dst.left) / (float) (dst.right - dst.left) * vmWidth);
        int vy = (int) ((y - dst.top) / (float) (dst.bottom - dst.top) * vmHeight);
        vx = Math.max(0, Math.min(vmWidth - 1, vx));
        vy = Math.max(0, Math.min(vmHeight - 1, vy));
        return new int[]{vx, vy};
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        if (listener == null || dst.isEmpty()) {
            return super.onTouchEvent(e);
        }
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN: {
                int[] p = toVm(e.getX(), e.getY());
                if (p == null) return true;
                lastButtonMask = 1;
                listener.onPointer(1, p[0], p[1]);
                requestFocus();
                return true;
            }
            case android.view.MotionEvent.ACTION_MOVE: {
                int[] p = toVm(e.getX(), e.getY());
                if (p == null) return true;
                listener.onPointer(lastButtonMask, p[0], p[1]);
                return true;
            }
            case android.view.MotionEvent.ACTION_UP: {
                int[] p = toVm(e.getX(), e.getY());
                if (p != null) listener.onPointer(0, p[0], p[1]);
                lastButtonMask = 0;
                return true;
            }
            case android.view.MotionEvent.ACTION_CANCEL: {
                if (lastButtonMask != 0) listener.onPointer(0,
                        (int) ((e.getX() - dst.left) / Math.max(1, dst.width()) * vmWidth),
                        (int) ((e.getY() - dst.top) / Math.max(1, dst.height()) * vmHeight));
                lastButtonMask = 0;
                return true;
            }
            default:
                return true;
        }
    }

    /** 释放位图，Activity 销毁时调用。 */
    public void release() {
        if (bitmap != null) {
            bitmap.recycle();
            bitmap = null;
        }
        vmWidth = vmHeight = 0;
        dst.setEmpty();
    }
}
