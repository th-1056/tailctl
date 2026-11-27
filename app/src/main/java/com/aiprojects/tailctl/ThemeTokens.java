package com.aiprojects.tailctl;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Google Material Design 3 (Material You) design tokens and component factories.
 * Uses Android 12+ dynamic wallpaper palette when available, falling back to Google Blue M3.
 */
public final class ThemeTokens {
    public final boolean isDark;

    public final int surface;
    public final int surfaceContainerLow;
    public final int surfaceContainer;
    public final int surfaceContainerHigh;
    public final int navBarBg;

    public final int primary;
    public final int onPrimary;
    public final int primaryContainer;
    public final int onPrimaryContainer;

    public final int secondaryContainer;
    public final int onSecondaryContainer;

    public final int onSurface;
    public final int onSurfaceVariant;
    public final int outlineVariant;

    public final int greenBg;
    public final int greenFg;
    public final int amberBg;
    public final int amberFg;
    public final int errorBg;
    public final int errorFg;
    public final int codeBg;
    public final int codeFg;

    private final float density;

    public ThemeTokens(Context ctx) {
        this.density = ctx.getResources().getDisplayMetrics().density;
        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        this.isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);

        boolean hasDynamic = Build.VERSION.SDK_INT >= 31;
        if (isDark) {
            surface              = dyn(ctx, hasDynamic, android.R.color.system_neutral1_900, 0xFF111318);
            surfaceContainerLow  = blend(surface, 0xFFFFFFFF, 0.04f);
            surfaceContainer     = blend(surface, 0xFFFFFFFF, 0.08f);
            surfaceContainerHigh = blend(surface, 0xFFFFFFFF, 0.13f);
            navBarBg             = blend(surface, 0xFFFFFFFF, 0.06f);

            primary              = dyn(ctx, hasDynamic, android.R.color.system_accent1_200, 0xFFA8C7FA);
            onPrimary            = dyn(ctx, hasDynamic, android.R.color.system_accent1_800, 0xFF062E6F);
            primaryContainer     = dyn(ctx, hasDynamic, android.R.color.system_accent1_700, 0xFF0842A0);
            onPrimaryContainer   = dyn(ctx, hasDynamic, android.R.color.system_accent1_100, 0xFFD3E3FD);

            secondaryContainer   = dyn(ctx, hasDynamic, android.R.color.system_accent2_700, 0xFF394457);
            onSecondaryContainer = dyn(ctx, hasDynamic, android.R.color.system_accent2_100, 0xFFD7E3F7);

            onSurface            = dyn(ctx, hasDynamic, android.R.color.system_neutral1_100, 0xFFE3E2E6);
            onSurfaceVariant     = dyn(ctx, hasDynamic, android.R.color.system_neutral2_200, 0xFFC4C6D0);
            outlineVariant       = dyn(ctx, hasDynamic, android.R.color.system_neutral2_700, 0xFF44474F);

            greenBg              = 0xFF173824;
            greenFg              = 0xFF81C995;
            amberBg              = 0xFF3E2D12;
            amberFg              = 0xFFFDD663;
            errorBg              = 0xFF4B1D1B;
            errorFg              = 0xFFF2B8B5;
            codeBg               = 0xFF0B0D11;
            codeFg               = 0xFFD5DAE3;
        } else {
            surface              = dyn(ctx, hasDynamic, android.R.color.system_neutral1_10, 0xFFF8F9FA);
            surfaceContainerLow  = 0xFFFFFFFF;
            surfaceContainer     = dyn(ctx, hasDynamic, android.R.color.system_neutral1_50, 0xFFF0F4F9);
            surfaceContainerHigh = dyn(ctx, hasDynamic, android.R.color.system_neutral1_100, 0xFFE6ECF5);
            navBarBg             = dyn(ctx, hasDynamic, android.R.color.system_neutral1_50, 0xFFF0F4F9);

            primary              = dyn(ctx, hasDynamic, android.R.color.system_accent1_600, 0xFF0B57D0);
            onPrimary            = 0xFFFFFFFF;
            primaryContainer     = dyn(ctx, hasDynamic, android.R.color.system_accent1_100, 0xFFD3E3FD);
            onPrimaryContainer   = dyn(ctx, hasDynamic, android.R.color.system_accent1_900, 0xFF041E49);

            secondaryContainer   = dyn(ctx, hasDynamic, android.R.color.system_accent2_100, 0xFFC2E7FF);
            onSecondaryContainer = dyn(ctx, hasDynamic, android.R.color.system_accent2_900, 0xFF001D35);

            onSurface            = dyn(ctx, hasDynamic, android.R.color.system_neutral1_900, 0xFF1F1F1F);
            onSurfaceVariant     = dyn(ctx, hasDynamic, android.R.color.system_neutral2_700, 0xFF444746);
            outlineVariant       = dyn(ctx, hasDynamic, android.R.color.system_neutral2_200, 0xFFC4C7C5);

            greenBg              = 0xFFE6F4EA;
            greenFg              = 0xFF137333;
            amberBg              = 0xFFFEF7E0;
            amberFg              = 0xFFB06000;
            errorBg              = 0xFFFCE8E6;
            errorFg              = 0xFFB3261E;
            codeBg               = 0xFF1C1F26;
            codeFg               = 0xFFE6EDF3;
        }
    }

    private static int dyn(Context ctx, boolean enabled, int resId, int fallback) {
        if (!enabled) return fallback;
        try {
            return ctx.getResources().getColor(resId, ctx.getTheme());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int blend(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.rgb(r, g, b);
    }

    public int dp(float dp) {
        return Math.round(dp * density);
    }

    public Drawable roundedRect(int fillColor, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    public Drawable outlinedRect(int fillColor, int strokeColor, float strokeDp, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    public Drawable rippleRounded(int fillColor, float radiusDp) {
        int rippleColor = isDark ? 0x28FFFFFF : 0x1F000000;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), roundedRect(fillColor, radiusDp), null);
    }

    public Drawable rippleOutlined(int fillColor, int strokeColor, float radiusDp) {
        int rippleColor = isDark ? 0x28FFFFFF : 0x1F000000;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), outlinedRect(fillColor, strokeColor, 1f, radiusDp), null);
    }

    public LinearLayout card(Context ctx, int bgColor, float radiusDp, int padH, int padV) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(roundedRect(bgColor, radiusDp));
        ll.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        return ll;
    }

    public TextView sectionHeader(Context ctx, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(primary);
        tv.setPadding(dp(4), dp(14), dp(4), dp(8));
        return tv;
    }

    public TextView pillButton(Context ctx, String label, int bgColor, int fgColor, boolean outlined) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setTextColor(fgColor);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(16), dp(9), dp(16), dp(9));
        btn.setBackground(outlined
                ? rippleOutlined(bgColor, outlineVariant, 20f)
                : rippleRounded(bgColor, 20f));
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    public TextView badge(Context ctx, String text, int bgColor, int fgColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(fgColor);
        tv.setPadding(dp(9), dp(3), dp(9), dp(3));
        tv.setBackground(roundedRect(bgColor, 12f));
        return tv;
    }

    public View spacer(Context ctx, int widthDp, int heightDp) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)));
        return v;
    }
}
