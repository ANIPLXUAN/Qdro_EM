package com.max2idea.android.limbo.ui.glass;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ScaleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.view.View;
import android.view.ViewGroup;

import java.util.WeakHashMap;

/**
 * 圆角总开关。
 *
 * 开启（默认）：保持 XML drawable 里原来的圆角，什么都不做。
 * 关闭：把一个界面里所有 View 的 drawable 背景（含 selector / layer-list / ripple
 * 里嵌套的 shape）的圆角都改成 0，效果就是"全部直角"。
 *
 * 做法是遍历视图树、对每个背景 drawable 先 {@link Drawable#mutate()} 再改半径，
 * 这样只影响当前界面，不会把资源缓存里的 ConstantState 永久改方——
 * 之后重新打开开关、重建界面时又能拿回圆角。
 *
 * 每个 Activity 在进入前台后统一处理一次；设置里切换后由各页面自己重建。
 */
public final class CornerStyle {

    public static final String PREF_KEY = "roundedCornersEnabled";

    private static final WeakHashMap<Activity, Boolean> APPLIED =
            new WeakHashMap<Activity, Boolean>();

    private static boolean installed;

    private CornerStyle() {
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return true;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        return prefs.getBoolean(PREF_KEY, true);
    }

    /** 在 Application.onCreate 里调一次：所有 Activity 进入前台时统一处理。 */
    public static void install(Application app) {
        if (app == null || installed) return;
        installed = true;
        try {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                public void onActivityStarted(Activity activity) {
                }

                public void onActivityResumed(Activity activity) {
                    if (activity == null) return;
                    try {
                        apply(activity);
                        APPLIED.put(activity, Boolean.valueOf(isEnabled(activity)));
                    } catch (Throwable ignored) {
                    }
                }

                public void onActivityPaused(Activity activity) {
                }

                public void onActivityStopped(Activity activity) {
                }

                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                public void onActivityDestroyed(Activity activity) {
                    APPLIED.remove(activity);
                }
            });
        } catch (Throwable t) {
            installed = false;
        }
    }

    /** 开关变了、但这个界面还是按旧状态画的 → 调用方 recreate 一次。 */
    public static boolean needsReapply(Activity activity) {
        Boolean applied = APPLIED.get(activity);
        return applied != null && applied.booleanValue() != isEnabled(activity);
    }

    /** 处理一个界面的窗口（开关开启时什么都不做）。 */
    public static void apply(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor == null) return;
        apply(decor);
    }

    /** 处理一棵视图树（开关开启时什么都不做）。 */
    public static void apply(View root) {
        if (root == null) return;
        if (isEnabled(root.getContext())) return;
        walk(root);
    }

    private static void walk(View v) {
        Drawable bg = v.getBackground();
        if (bg != null) {
            try {
                Drawable d = bg.mutate();
                square(d);
                if (d != bg) v.setBackground(d);
            } catch (Throwable ignored) {
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walk(g.getChildAt(i));
            }
        }
    }

    /** 按资源取一个"已经改成直角"的 drawable（给弹出层这种不在视图树里的背景用）。 */
    public static Drawable squaredDrawable(Context ctx, int resId) {
        Drawable d = ctx.getResources().getDrawable(resId);
        d = d.mutate();
        square(d);
        return d;
    }

    /** 把一个 drawable 的圆角改成 0，支持常见容器类型。 */
    public static void square(Drawable d) {
        if (d == null) return;
        try {
            if (d instanceof GradientDrawable) {
                ((GradientDrawable) d).setCornerRadius(0f);
            } else if (d instanceof StateListDrawable) {
                StateListDrawable s = (StateListDrawable) d;
                for (int i = 0; i < s.getStateCount(); i++) {
                    square(s.getStateDrawable(i));
                }
            } else if (d instanceof LayerDrawable) {
                LayerDrawable l = (LayerDrawable) d;
                for (int i = 0; i < l.getNumberOfLayers(); i++) {
                    square(l.getDrawable(i));
                }
            } else if (d instanceof InsetDrawable) {
                square(((InsetDrawable) d).getDrawable());
            } else if (d instanceof ClipDrawable) {
                square(((ClipDrawable) d).getDrawable());
            } else if (d instanceof ScaleDrawable) {
                square(((ScaleDrawable) d).getDrawable());
            }
        } catch (Throwable ignored) {
        }
    }
}
