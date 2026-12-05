package com.max2idea.android.limbo.ui.glass;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * 给底部导航栏（layout/bottom_nav.xml 里 id=bottom_nav 的那个 FrameLayout）铺一层液态玻璃，
 * 并把底栏做成参考实现（LiquidBottomTabs）那套可拖动的胶囊。
 *
 * 层次（从下到上）：
 *   0 LiquidGlassView  整块玻璃，只渲染一帧
 *   1 SpecularView     高光跟手
 *   2 NavThumb         会跑的胶囊（选中指示器，按下去鼓、甩起来扁）
 *   3 LinearLayout     四个 tab（背景透明，文字/图标浮在胶囊上）
 *
 * 动画（全在 NavDrag 里，参数照抄参考项目）：
 *   - 按下：胶囊弹到 1.36 倍（scaleX ζ0.6、scaleY ζ0.7 分开跑），整条内容放大 8%；
 *   - 横向拖：胶囊按格宽连续滑，整条底栏做最多 4dp 的惯性偏移（EaseOutCubic）；
 *   - 松手：胶囊落到最近的格子，落地后才收小（等 value 到目标 2.5% 以内）；
 *   - 速度挤压：甩得越快，胶囊横向拉得越长、纵向越扁。
 *
 * 底栏玻璃每 1 秒重新抓一次背后画面再渲染一帧（refreshSoft），保证背后内容变化时
 * 玻璃不会一直停在旧截图；窗口不可见或 View detach 时自动停掉，不持续占 CPU。
 * 首次布局和外部手动重画走 refreshInternal（PixelCopy）。
 */
public final class LiquidGlassBottomNav {

    private static final String TAG = "LiquidGlassBottomNav";

    /** 底栏玻璃定时重抓背景的间隔（毫秒）。 */
    /** 背景重抓间隔：0.04s（≈25fps），点击/拖动时玻璃跟手实时更新。 */
    private static final long REFRESH_INTERVAL_MS = 40L;

    /** 布局里底部导航的 id 名，运行时按名字取，避免依赖 R.id。 */
    private static final String NAV_ID_NAME = "bottom_nav";

    private static final WeakHashMap<View, State> STATES = new WeakHashMap<View, State>();

    private LiquidGlassBottomNav() {
    }

    private static final class State {
        LiquidGlassView glass;
        SpecularView spec;
        NavThumb thumb;
        NavDrag drag;
        View bar;
        Bitmap backdrop;

        /** 导航条里的 tab 们，以及每一格的中心 x（相对底栏容器）。 */
        View[] items = new View[0];
        float[] slotCx = new float[0];
        float slotHalfW;
        float thumbCy;
        float thumbHalfH;
        /** bar 在容器里的左上角：胶囊/高光是按 bar 的矩形铺的，坐标要从容器坐标减掉它。 */
        float originX;
        float originY;

        int slop;
        boolean dragging;
        float downX;
        float lastX;
        long lastNs;

        /** 正在抓背景（防重入）。 */
        boolean capturing;
        /** 0.04s 重抓背景的定时任务，detach 时移除。 */
        Runnable periodic;
        /** 宿主 Activity（弱引用），点击时立即重抓一帧用。 */
        WeakReference<Activity> hostRef;
    }

    /**
     * Activity 入口：setContentView 之后调用。
     * 找不到 bottom_nav 时静默返回，不影响其他界面。
     */
    public static void install(Activity host) {
        if (host == null) return;
        GlassConfig.markApplied(host);
        if (!GlassConfig.isEnabled(host)) return;
        final WeakReference<Activity> ref = new WeakReference<Activity>(host);

        View decor = host.getWindow() != null ? host.getWindow().getDecorView() : null;
        if (decor == null) return;

        decor.post(new Runnable() {
            public void run() {
                Activity a = ref.get();
                if (a == null) return;
                View nav = findNav(a);
                if (nav == null) {
                    Log.d(TAG, "bottom_nav not found, skip");
                    return;
                }
                attach(a, nav);
            }
        });
    }

    /** 按 id 名找 bottom_nav；找不到再退回按类名找 BottomNavigationView。 */
    private static View findNav(Activity host) {
        try {
            int id = host.getResources().getIdentifier(
                    NAV_ID_NAME, "id", host.getPackageName());
            if (id != 0) {
                View v = host.findViewById(id);
                if (v != null) return v;
            }
        } catch (Throwable t) {
            Log.w(TAG, "resolve id failed: " + t);
        }
        View decor = host.getWindow() != null ? host.getWindow().getDecorView() : null;
        if (decor != null) {
            View v = findBottomNavByClass(decor);
            if (v != null) return v;
        }
        return null;
    }

    private static View findBottomNavByClass(View v) {
        if (v == null) return null;
        String name = v.getClass().getName();
        if (name != null && name.indexOf("BottomNavigationView") >= 0) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findBottomNavByClass(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static void attach(final Activity host, View navView) {
        if (STATES.containsKey(navView)) return;
        if (!(navView instanceof ViewGroup)) return;

        final ViewGroup nav = (ViewGroup) navView;
        View bar = nav.getChildCount() > 0 ? nav.getChildAt(0) : null;

        ViewGroup.LayoutParams srcLp = bar != null ? bar.getLayoutParams() : null;
        FrameLayout.LayoutParams nlp;
        if (srcLp instanceof ViewGroup.MarginLayoutParams) {
            nlp = new FrameLayout.LayoutParams((ViewGroup.MarginLayoutParams) srcLp);
        } else {
            // 兜底也**不能**写 MATCH_PARENT：bottom_nav 是 wrap_content，
            // 里面出现 MATCH_PARENT 的子 View 会把整个容器撑成整屏高，
            // 把 content_container(0dp + weight) 挤成 0 —— 导航条就跑到屏幕最上面去了。
            // 这里直接照抄 bottom_nav.xml 的 60dp 高 + 10/6/10/0 边距。
            float d = nav.getResources().getDisplayMetrics().density;
            nlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.round(60f * d));
            nlp.leftMargin = Math.round(10f * d);
            nlp.rightMargin = Math.round(10f * d);
            nlp.topMargin = Math.round(6f * d);
        }

        final LiquidGlassView glass = new LiquidGlassView(nav.getContext());
        nav.addView(glass, 0, nlp);

        // 高光跟手：压在玻璃之上、胶囊之下，按下时从触点晕开
        final SpecularView spec = new SpecularView(nav.getContext());
        nav.addView(spec, 1, new FrameLayout.LayoutParams(nlp));

        // 会跑的胶囊：**必须和玻璃一样，用 bar 的矩形（60dp + margin）**，
        // 绝对不能用 MATCH_PARENT ——
        // bottom_nav 是 wrap_content 的 FrameLayout，里面塞一个 MATCH_PARENT 高的子 View，
        // FrameLayout 量 wrap_content 时会把 MATCH_PARENT 子 View 量成"可用高度"，
        // 于是 bottom_nav 自己变成整屏高，把上面的 content_container(0dp+weight) 挤成 0，
        // 结果就是：导航条跑到屏幕最上方，内容区全黑。（这就是截图里那个样子）
        final NavThumb thumb = new NavThumb(nav.getContext());
        nav.addView(thumb, 2, new FrameLayout.LayoutParams(nlp));

        // 容器与导航条都改成透明，让玻璃透出来
        nav.setBackgroundColor(Color.TRANSPARENT);
        if (bar != null) {
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setElevation(0f);
            // tab 自己的 selected 胶囊撤掉：选中指示器换成那一颗会跑的 NavThumb。
            // 不撤的话会和胶囊叠成两层，拖到中途会出现"两个半透明块交叉"
            if (bar instanceof ViewGroup) {
                ViewGroup bg = (ViewGroup) bar;
                for (int i = 0; i < bg.getChildCount(); i++) {
                    bg.getChildAt(i).setBackground(null);
                }
            }
        }

        final State st = new State();
        st.glass = glass;
        st.spec = spec;
        st.thumb = thumb;
        st.bar = bar;
        st.hostRef = new WeakReference<Activity>(host);
        try {
            st.slop = ViewConfiguration.get(nav.getContext()).getScaledTouchSlop();
        } catch (Throwable t) {
            st.slop = Math.round(8f * nav.getResources().getDisplayMetrics().density);
        }

        // 拖拽/回弹的物理，全部回调到这颗胶囊和底栏
        st.drag = new NavDrag(nav, new NavDrag.Host() {
            public void onFrame(float value, float sx, float sy, float lean, float press) {
                applyFrame(st, value, sx, sy, lean, press);
            }
        });

        STATES.put(navView, st);

        hookTouch(nav);

        // 起每秒重抓背景的循环；View detach / Activity 销毁时会自己停
        startPeriodic(host, st);

        // 尺寸真的变了（转屏 / 换语言 / 换 theme）就重量一次格子中心，否则胶囊会停在上一个位置
        if (bar != null) {
            bar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                public void onLayoutChange(View v, int l, int t, int r, int b,
                                           int ol, int ot, int or, int ob) {
                    if (r - l == or - ol && b - t == ob - ot) return;
                    if (r - l <= 0 || b - t <= 0) return;
                    updateGeometry(st);
                }
            });
        }

        // 等玻璃真正量出宽高后再抓背景，否则拿到的是 0x0 区域
        glass.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    public void onGlobalLayout() {
                        if (glass.getWidth() <= 0 || glass.getHeight() <= 0) return;
                        if (!glass.isAttachedToWindow()) return;
                        try {
                            glass.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        } catch (Throwable ignored) {
                        }
                        updateGeometry(st);
                        refreshInternal(host, st);
                    }
                });
    }

    /* ---------------- 几何：每一格的中心 ---------------- */

    /**
     * 量出每一格的中心，喂给 NavDrag；顺便把胶囊对齐到当前选中项。
     * 布局变了（旋转、换语言、换 theme）就再调一次。
     */
    private static void updateGeometry(State st) {
        if (st == null || !(st.bar instanceof ViewGroup)) return;
        ViewGroup bar = (ViewGroup) st.bar;
        int n = bar.getChildCount();
        if (n == 0) return;

        st.items = new View[n];
        st.slotCx = new float[n];
        st.originX = bar.getLeft();
        st.originY = bar.getTop();
        float halfW = 0f;
        float cy = 0f;
        float halfH = 0f;
        for (int i = 0; i < n; i++) {
            View it = bar.getChildAt(i);
            st.items[i] = it;
            // bar 是容器的直接子 View，所以 bar.getLeft() 才是相对容器的偏移
            st.slotCx[i] = bar.getLeft() + it.getLeft() + it.getWidth() / 2f;
            halfW = it.getWidth() / 2f;
            cy = bar.getTop() + it.getTop() + it.getHeight() / 2f;
            halfH = it.getHeight() / 2f;
        }
        st.slotHalfW = halfW;
        st.thumbCy = cy;
        st.thumbHalfH = halfH;

        float slotW = n > 1 ? Math.abs(st.slotCx[1] - st.slotCx[0]) : bar.getWidth();
        if (slotW <= 0f) slotW = 1f;
        st.drag.configure(n, slotW);

        int sel = 0;
        for (int i = 0; i < n; i++) {
            if (st.items[i].isSelected()) {
                sel = i;
                break;
            }
        }
        st.drag.snapTo(sel);
    }

    /** NavDrag 每帧回来：摆胶囊 + 底栏惯性偏移 + 按下放大。 */
    private static void applyFrame(State st, float value, float sx, float sy,
                                   float lean, float press) {
        if (st == null) return;
        int n = st.slotCx == null ? 0 : st.slotCx.length;
        if (n == 0) return;

        int i0 = (int) Math.floor(value);
        if (i0 < 0) i0 = 0;
        if (i0 > n - 1) i0 = n - 1;
        int i1 = Math.min(i0 + 1, n - 1);
        float f = value - i0;
        if (f < 0f) f = 0f;
        if (f > 1f) f = 1f;
        float cx = st.slotCx[i0] + (st.slotCx[i1] - st.slotCx[i0]) * f + lean;

        if (st.thumb != null) {
            // 胶囊这一层和 bar 一样大，所以画面坐标要减掉 bar 的左上角
            st.thumb.setGeometry(cx - st.originX, st.thumbCy - st.originY,
                    st.slotHalfW, st.thumbHalfH);
            st.thumb.setScale(sx, sy);
            st.thumb.setPress(press);
        }
        if (st.bar != null) {
            // 整条内容最多偏 4dp：不是跟手，是"被甩了一下"的余量
            st.bar.setTranslationX(lean);
            float s = 1f + 0.08f * press;
            st.bar.setScaleX(s);
            st.bar.setScaleY(s);
        }
    }

    /* ---------------- 触摸：点击 + 横拖切页 ---------------- */

    /**
     * 给导航条里每个可点区域挂触摸监听。
     *
     * 没拖动时一律 return false，点击事件照常走原逻辑（只借 DOWN/UP 做按压和高光）；
     * 一旦横向超过 slop 就吃掉后续事件，改成"拖到哪页就是哪页"，
     * 松手时对被拖到的那一项 performClick()，等于手指划过去点了一下。
     */
    private static void hookTouch(View v) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View view, MotionEvent e) {
                View navView = findNavRoot(view);
                if (navView == null) return false;
                State st = STATES.get(navView);
                if (st == null || st.drag == null) return false;

                int action = e.getActionMasked();
                boolean consume = false;
                if (action == MotionEvent.ACTION_DOWN) {
                    st.downX = e.getRawX();
                    st.lastX = st.downX;
                    st.lastNs = System.nanoTime();
                    st.dragging = false;
                    st.drag.press();
                    refreshNow(st);
                    moveSpecular(st, navView, e);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float x = e.getRawX();
                    long now = System.nanoTime();
                    float dt = (now - st.lastNs) / 1e9f;
                    if (!st.dragging && Math.abs(x - st.downX) > st.slop) {
                        // 越过 slop 才开算位移，否则起手那一下会"跳一格"
                        st.dragging = true;
                        st.lastX = x;
                        st.lastNs = now;
                    } else if (st.dragging) {
                        st.drag.dragBy(x - st.lastX, dt);
                        st.lastX = x;
                        st.lastNs = now;
                    }
                    consume = st.dragging;
                    moveSpecular(st, navView, e);
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    boolean wasDrag = st.dragging;
                    st.dragging = false;
                    // 拖动过就由这里接管点击：落到哪一格就点哪一格，然后吃掉 UP，
                    // 否则原始 view 还会再走一次 performClick → 切两次页
                    consume = wasDrag;
                    int target = st.drag.release(wasDrag);
                    if (target >= 0 && target < st.items.length && st.items[target] != null) {
                        View t = st.items[target];
                        t.performClick();
                        // performClick 不会自己复位 pressed；被吃掉的 UP 也不会送到它，
                        // 不复位的话目标那一格会一直亮着
                        t.setPressed(false);
                    }
                    if (wasDrag) {
                        // 被吃掉的 UP 不会送到原 view，手动把 pressed 清掉
                        view.setPressed(false);
                    }
                    if (st.spec != null) st.spec.release();
                    refreshNow(st);
                }
                return consume;
            }
        });
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hookTouch(g.getChildAt(i));
            }
        }
    }

    /** 点击/松手时立刻重抓一帧（不必等下一次 40ms 定时）。 */
    private static void refreshNow(State st) {
        if (st == null || st.hostRef == null) return;
        Activity a = st.hostRef.get();
        if (a == null) return;
        refreshSoft(a, st);
    }

    private static void moveSpecular(State st, View nav, MotionEvent e) {        if (st == null || st.spec == null) return;
        try {
            int[] nl = new int[2];
            nav.getLocationOnScreen(nl);
            // 高光层也是按 bar 的矩形铺的，减掉 bar 的偏移，否则光斑永远偏 10dp/6dp
            st.spec.point(e.getRawX() - nl[0] - st.originX,
                    e.getRawY() - nl[1] - st.originY, true, nav.getHeight() * 1.2f);
        } catch (Throwable ignored) {
        }
    }

    /** 往上找到带玻璃的那个容器（就是 bottom_nav 本身）。 */
    private static View findNavRoot(View v) {
        View cur = v;
        int guard = 0;
        while (cur != null && guard++ < 16) {
            State st = STATES.get(cur);
            if (st != null && st.glass != null) return cur;
            if (!(cur.getParent() instanceof View)) return null;
            cur = (View) cur.getParent();
        }
        return null;
    }

    /**
     * 选中项变了（点按钮/代码切页）：胶囊滑过去，不重抓玻璃。
     * NavStyle.apply() 里 active 的那一项会调到这里。
     */
    public static void notifySelected(View item) {
        State st = stateOf(item);
        if (st == null || st.drag == null || st.items == null) return;
        for (int i = 0; i < st.items.length; i++) {
            if (st.items[i] == item) {
                st.drag.animateTo(i);
                return;
            }
        }
    }

    /**
     * 这一项是不是挂在"有胶囊"的底栏上。
     * 是的话按压反馈交给 NavDrag（胶囊会鼓、内容会放大），不要再叠一层 item 缩放，
     * 两个弹簧同时作用在同一块像素上会显得抖。
     */
    public static boolean isInstalledFor(View item) {
        State st = stateOf(item);
        return st != null && st.drag != null;
    }

    private static State stateOf(View v) {
        if (v == null) return null;
        View cur = v;
        int guard = 0;
        while (cur != null && guard++ < 16) {
            State st = STATES.get(cur);
            if (st != null) return st;
            if (!(cur.getParent() instanceof View)) return null;
            cur = (View) cur.getParent();
        }
        return null;
    }

    /** 外部可手动重画（例如切换页签、换主题后）。 */
    public static void refresh(Activity host) {
        if (host == null) return;
        View nav = findNav(host);
        if (nav == null) return;
        State st = STATES.get(nav);
        if (st == null) {
            attach(host, nav);
            return;
        }
        refreshInternal(host, st);
    }

    private static void refreshInternal(final Activity host, final State st) {
        if (st == null || st.glass == null) return;
        if (st.capturing) return;
        st.capturing = true;

        st.glass.setVisibility(View.INVISIBLE);
        if (st.bar != null) st.bar.setVisibility(View.INVISIBLE);
        // 胶囊也要藏：它是"活"的一层，不能烘进背景截图，否则会出现两层胶囊叠在一起的鬼影
        if (st.thumb != null) st.thumb.setVisibility(View.INVISIBLE);
        // tab 的图标/文字也临时 alpha 0 —— NavThumb 是独立一层玻璃，不能把 tab 内容折进它的背景截图
        final float[] oldTabAlpha = buryTabAlpha(st);

        // Dock 口径：band 24dp / amount 24dp / 模糊 8dp / depth 关 / 色散 0
        // 底栏只有 60dp 高，色散在大面积上会显脏，所以 dock 不色散；
        // 折射带 24dp 意味着上下一共 48dp 都在弯折——整条边缘是连续曲面，没有"直边"
        final GlassStyle style = GlassStyle.dock(host);
        style.fit(st.glass.getWidth(), st.glass.getHeight());
        final View decor = host.getWindow() != null ? host.getWindow().getDecorView() : null;
        if (decor == null) {
            st.capturing = false;
            unburyTabAlpha(st, oldTabAlpha);
            st.glass.setVisibility(View.VISIBLE);
            if (st.bar != null) st.bar.setVisibility(View.VISIBLE);
            if (st.thumb != null) st.thumb.setVisibility(View.VISIBLE);
            return;
        }

        int[] gl = new int[2];
        st.glass.getLocationInWindow(gl);
        int gw = st.glass.getWidth();
        int gh = st.glass.getHeight();

        ScreenCapture.captureRect(host.getWindow(), decor, new Rect(gl[0], gl[1], gl[0] + gw, gl[1] + gh),
                new ScreenCapture.Callback() {
                    public void onCaptured(Bitmap bitmap, int w, int h) {
                        st.capturing = false;
                        // tab alpha 恢复 + bar/thumb/glass VISIBLE 恢复在同一调用栈里，
                        // 屏幕上不会出现"tab 消失"的中间帧
                        unburyTabAlpha(st, oldTabAlpha);
                        if (st.bar != null) st.bar.setVisibility(View.VISIBLE);
                        if (st.thumb != null) st.thumb.setVisibility(View.VISIBLE);
                        st.glass.setVisibility(View.VISIBLE);
                        if (bitmap == null || bitmap.isRecycled()) return;

                        Bitmap old = st.backdrop;
                        st.backdrop = bitmap;
                        // 区域截图就是这块玻璃的范围，归一化坐标直接 0..1
                        st.glass.setBackdrop(bitmap, 0f, 0f, 1f, 1f, style);

                        if (old != null && !old.isRecycled()) {
                            // 旧图可能还在给上一帧做纹理，延后一拍再回收
                            st.glass.postDelayed(new RecycleTask(old), 200L);
                        }
                    }
                });
    }

    /* ---------------- 每秒重抓背景 ---------------- */

    /**
     * 起一个每 {@link #REFRESH_INTERVAL_MS} 重抓一次底栏背后画面的循环。
     * 用 Activity 的弱引用，Activity 销毁 / finishing 时自己停；View detach 时移除回调。
     * 前台窗口不可见（getWindowVisibility != VISIBLE）时只空转不抓图，省电。
     */
    private static void startPeriodic(final Activity host, final State st) {
        if (st == null || st.glass == null || st.periodic != null) return;
        final WeakReference<Activity> hostRef = new WeakReference<Activity>(host);
        final LiquidGlassView glass = st.glass;
        st.periodic = new Runnable() {
            public void run() {
                if (st.periodic != this) return;
                Activity a = hostRef.get();
                if (a == null || a.isFinishing()
                        || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1
                        && a.isDestroyed())) {
                    st.periodic = null;
                    return;
                }
                if (!glass.isAttachedToWindow()) {
                    st.periodic = null;
                    return;
                }
                refreshSoft(a, st);
                if (st.periodic == this && glass.isAttachedToWindow()) {
                    glass.postDelayed(this, REFRESH_INTERVAL_MS);
                } else {
                    st.periodic = null;
                }
            }
        };
        glass.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                Runnable p = st.periodic;
                if (p != null) glass.postDelayed(p, REFRESH_INTERVAL_MS);
            }

            public void onViewDetachedFromWindow(View v) {
                Runnable p = st.periodic;
                if (p != null) glass.removeCallbacks(p);
            }
        });
        glass.postDelayed(st.periodic, REFRESH_INTERVAL_MS);
    }

    /**
     * 每秒一次的背景重抓：软件 draw 同步抓 decor 里玻璃所在的矩形，
     * 抓之前把玻璃/底栏/胶囊临时 alpha 置 0，draw 完立刻恢复（都在同一调用栈里），
     * 所以下一帧显示时 alpha 已是原值 —— 不会像 PixelCopy 异步那样闪一下。
     */
    private static void refreshSoft(Activity host, State st) {
        if (host == null || st == null || st.glass == null) return;
        if (st.capturing) return;
        if (!GlassConfig.isEnabled(host)) return;
        final LiquidGlassView glass = st.glass;
        if (glass.getWindowVisibility() != View.VISIBLE) return;
        if (!glass.isAttachedToWindow()) return;
        final int gw = glass.getWidth();
        final int gh = glass.getHeight();
        if (gw <= 0 || gh <= 0) return;
        final View decor = host.getWindow() != null ? host.getWindow().getDecorView() : null;
        if (decor == null) return;

        int[] gl = new int[2];
        glass.getLocationInWindow(gl);
        final Rect src = new Rect(gl[0], gl[1], gl[0] + gw, gl[1] + gh);
        if (src.width() <= 0 || src.height() <= 0) return;

        st.capturing = true;
        final float oldGlass = glass.getAlpha();
        final float oldBar = st.bar != null ? st.bar.getAlpha() : 1f;
        final float oldThumb = st.thumb != null ? st.thumb.getAlpha() : 1f;
        final float[] oldTabAlpha = buryTabAlpha(st);
        Bitmap bmp = null;
        try {
            glass.setAlpha(0f);
            if (st.bar != null) st.bar.setAlpha(0f);
            if (st.thumb != null) st.thumb.setAlpha(0f);
            bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.translate(-src.left, -src.top);
            c.clipRect(src);
            decor.draw(c);
        } catch (Throwable t) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            bmp = null;
        } finally {
            unburyTabAlpha(st, oldTabAlpha);
            glass.setAlpha(oldGlass);
            if (st.bar != null) st.bar.setAlpha(oldBar);
            if (st.thumb != null) st.thumb.setAlpha(oldThumb);
            st.capturing = false;
        }
        if (bmp == null || bmp.isRecycled()) return;

        final GlassStyle style = GlassStyle.dock(host);
        style.fit(gw, gh);
        Bitmap old = st.backdrop;
        st.backdrop = bmp;
        // 区域截图就是这块玻璃的范围，归一化坐标直接 0..1
        glass.setBackdrop(bmp, 0f, 0f, 1f, 1f, style);
        if (old != null && !old.isRecycled()) {
            // 旧图可能还在给上一帧做纹理，延后一拍再回收
            glass.postDelayed(new RecycleTask(old), 200L);
        }
    }

    /* ---------------- Tab 图标/文字临时 alpha 0 ---------------- */

    /**
     * 抓底栏背景前把 tab 的 icon/text alpha 置 0，避免 NavThumb 玻璃里折射出 tab 鬼影。
     * draw 完恢复（调用方用 try/finally 保证）。
     */
    private static float[] buryTabAlpha(State st) {
        if (st == null || st.items == null) return null;
        int total = 0;
        for (View item : st.items) {
            if (item instanceof ViewGroup) total += ((ViewGroup) item).getChildCount();
        }
        if (total == 0) return null;
        float[] old = new float[total];
        int k = 0;
        for (View item : st.items) {
            if (!(item instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) item;
            for (int i = 0; i < g.getChildCount() && k < total; i++) {
                View child = g.getChildAt(i);
                old[k++] = child.getAlpha();
                child.setAlpha(0f);
            }
        }
        return old;
    }

    private static void unburyTabAlpha(State st, float[] old) {
        if (st == null || st.items == null || old == null) return;
        int k = 0;
        for (View item : st.items) {
            if (!(item instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) item;
            for (int i = 0; i < g.getChildCount() && k < old.length; i++) {
                g.getChildAt(i).setAlpha(old[k++]);
            }
        }
    }

    private static final class RecycleTask implements Runnable {
        private final Bitmap bmp;

        RecycleTask(Bitmap bmp) {
            this.bmp = bmp;
        }

        public void run() {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }
}
