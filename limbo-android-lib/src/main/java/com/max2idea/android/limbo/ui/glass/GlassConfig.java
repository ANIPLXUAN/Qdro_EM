package com.max2idea.android.limbo.ui.glass;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.util.WeakHashMap;

/**
 * 液态玻璃总开关。
 *
 * 设置页里的"液态玻璃"复选框对应 {@link #PREF_KEY}，默认关闭。
 * 所有玻璃入口（底栏、卡片、弹窗、Spinner 下拉）在 install / apply 前先问一句这里，
 * 关掉之后就是原来的普通界面，不会残留抓图层或 GL 层。
 *
 * applied 记录的是"每个界面自己被创建时装的是哪个状态"：设置里切换后回到主界面，
 * onResume 只跟自己这份记录比对，不一致才 recreate。
 * 用全局单标记会出错——设置页自己也会调 install，会把标记改成新值，
 * 回到主界面时就以为已经是最新状态，旧玻璃层永远拆不掉。
 */
public final class GlassConfig {

    public static final String PREF_KEY = "liquidGlassEnabled";

    private static final WeakHashMap<Context, Boolean> APPLIED =
            new WeakHashMap<Context, Boolean>();

    private GlassConfig() {
    }

    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        return prefs.getBoolean(PREF_KEY, false);
    }

    /** 这个界面已经按当前偏好装过一次（install 入口调用，外部不需要管）。 */
    static void markApplied(Context ctx) {
        if (ctx == null) return;
        APPLIED.put(ctx, Boolean.valueOf(isEnabled(ctx)));
    }

    /** 偏好和这个界面装的状态不一致 → 调用方 recreate 一次。 */
    public static boolean needsReapply(Context ctx) {
        Boolean a = APPLIED.get(ctx);
        return a != null && a.booleanValue() != isEnabled(ctx);
    }
}
