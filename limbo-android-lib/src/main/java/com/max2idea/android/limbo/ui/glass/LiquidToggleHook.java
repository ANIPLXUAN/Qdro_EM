package com.max2idea.android.limbo.ui.glass;

import android.app.Activity;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/**
 * 在 GlassConfig 开启时，把 Activity 里所有 android.widget.CheckBox 的原生
 * checkbox drawable 换成 {@link LiquidToggleDrawable}（iOS 26 Liquid Toggle 视觉）。
 *
 * 做法：
 *   1) Activity onResume 后 decor.post 遍历 ViewTree，找到每个 CheckBox；
 *   2) 存一份 (CheckBox → LiquidToggleDrawable) 的映射；
 *   3) 调 checkBox.setButtonDrawable(drawable) —— 换掉勾选框；
 *   4) 给 CheckBox 加一个 OnTouchListener，接管 ACTION_DOWN/MOVE/UP，
 *      支持拖动（knob 跟随手指），松开自动吸附到 0/1。
 *
 * 原生 CheckBox 的点击仍然走 performClick → OnCheckedChangeListener，
 * 所以上层业务代码完全不用改。
 */
public final class LiquidToggleHook {

    private static final Map<CheckBox, Hook> HOOKS = new HashMap<CheckBox, Hook>();

    private LiquidToggleHook() {
    }

    /** Activity 入口：decor 存在时跑换肤 + 手势 hook。 */
    public static void install(Activity host) {
        if (host == null) return;
        if (!GlassConfig.isEnabled(host)) return;
        View decor = host.getWindow() != null ? host.getWindow().getDecorView() : null;
        if (decor == null) return;
        decor.post(new Runnable() {
            public void run() {
                walk(host, decor);
            }
        });
    }

    public static void detach(Activity host) {
        if (host == null) return;
        for (Map.Entry<CheckBox, Hook> e : new HashMap<CheckBox, Hook>(HOOKS).entrySet()) {
            CheckBox cb = e.getKey();
            if (cb != null && cb.getContext() == host) {
                try {
                    cb.setOnTouchListener(null);
                } catch (Throwable ignored) {
                }
                HOOKS.remove(cb);
            }
        }
    }

    private static void walk(Activity host, View v) {
        if (v == null) return;
        if (v instanceof CheckBox) {
            apply(host, (CheckBox) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walk(host, g.getChildAt(i));
            }
        }
    }

    private static void apply(final Activity host, final CheckBox cb) {
        if (HOOKS.containsKey(cb)) return;
        LiquidToggleDrawable d = new LiquidToggleDrawable(host);
        d.setChecked(cb.isChecked());
        try {
            cb.setButtonDrawable(d);
        } catch (Throwable t) {
            // 少数 ROM 里 CheckBox 不是用 setButtonDrawable —— 静默跳过
            return;
        }
        // 保证开关不被行高压扁（按钮 drawable 超出 line 高度会被裁掉）
        try {
            int minH = d.getIntrinsicHeight()
                    + Math.round(8 * cb.getResources().getDisplayMetrics().density);
            if (cb.getMinimumHeight() < minH) cb.setMinHeight(minH);
        } catch (Throwable ignored) {
        }
        final Hook h = new Hook();
        h.drawable = d;
        h.cbRef = new WeakReference<CheckBox>(cb);
        HOOKS.put(cb, h);

        cb.setOnTouchListener(new View.OnTouchListener() {
            private float startFraction;
            private float dragStartX;

            public boolean onTouch(View view, MotionEvent e) {
                if (view != cb) return false;
                LiquidToggleDrawable d = h.drawable;
                if (d == null) return false;

                int action = e.getActionMasked();
                switch (action) {
                    case MotionEvent.ACTION_DOWN: {
                        d.press();
                        h.dragging = true;
                        startFraction = d.fraction;
                        dragStartX = e.getRawX();
                        // 拖动行程直接用 drawable 给的（track - knob - padding）
                        h.trackWidthPx = d.getKnobTravelPx();
                        // 先让原生 CheckBox down 跑（会 setState pressed）
                        return false;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        if (!h.dragging) return false;
                        float dx = e.getRawX() - dragStartX;
                        float totalTrack = Math.max(h.trackWidthPx, 1f);
                        float newFrac = clamp(startFraction + dx / totalTrack, 0f, 1f);
                        d.setDragFraction(newFrac);
                        // 拖动超过 4dp 就开始 consume 事件，拦截后续 UP 让 CheckBox 不自动 toggle
                        if (Math.abs(dx) > 4f) return true;
                        return false;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (!h.dragging) return false;
                        h.dragging = false;
                        float moved = Math.abs(e.getRawX() - dragStartX);
                        if (moved > 4f) {
                            // 有明显拖动：按最终 fraction 确定 on/off，再 snap 动画
                            boolean newValue = d.fraction >= 0.5f;
                            if (cb.isChecked() != newValue) cb.setChecked(newValue);
                            d.snap();
                            return true;
                        } else {
                            // 纯点按：让原生 CheckBox 的 toggle 逻辑跑（它会自己 setChecked）
                            d.release();
                            return false;
                        }
                    }
                }
                return false;
            }
        });
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static final class Hook {
        LiquidToggleDrawable drawable;
        WeakReference<CheckBox> cbRef;
        boolean dragging;
        float trackWidthPx;
        float knobWidthPx;
    }
}
