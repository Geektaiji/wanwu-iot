package com.geektaiji.c3hub;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 纯 framework 的小型 UI 工具箱：卡片、标签、数字、胶囊按钮。 */
final class UiKit {

    static final int BG      = 0xFF0B0E12;
    static final int CARD    = 0xFF151A20;
    static final int CARD_HI = 0xFF1B222A;
    static final int LINE    = 0xFF242C36;
    static final int TXT     = 0xFFE9EEF4;
    static final int DIM     = 0xFF8A94A2;
    static final int FAINT   = 0xFF525C68;
    static final int ACCENT  = 0xFF35D6A4;
    static final int ACCENT_BG = 0x2635D6A4;
    static final int DANGER  = 0xFFEF5350;
    static final int WARN    = 0xFFFFB74D;
    static final int BLUE    = 0xFF4CB8FF;

    private UiKit() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(c, 15), dp(c, 11), dp(c, 15), dp(c, 13));
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(c, 18));
        g.setStroke(dp(c, 1), LINE);
        l.setBackground(g);
        return l;
    }

    static LinearLayout.LayoutParams cardLp(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        return lp;
    }

    static TextView label(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(DIM);
        t.setTextSize(11);
        t.setLetterSpacing(0.12f);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView big(Context c, int sp) {
        TextView t = new TextView(c);
        t.setTextColor(TXT);
        t.setTextSize(sp);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        return t;
    }

    static TextView medium(Context c, int sp, int color) {
        TextView t = new TextView(c);
        t.setTextColor(color);
        t.setTextSize(sp);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView sub(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(DIM);
        t.setTextSize(12);
        t.setIncludeFontPadding(false);
        return t;
    }

    static Button pill(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9));
        b.setStateListAnimator(null);
        b.setBackground(pillBg(c, false, false));
        b.setTextColor(DIM);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        // 系统字体放大时（2x）按钮高度固定会把文字压扁，这里让字号自适应可用空间
        b.setSingleLine(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            b.setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        return b;
    }

    static GradientDrawable pillBg(Context c, boolean on, boolean warn) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(c, 13));
        if (on) {
            g.setColor(warn ? 0x2EFFB74D : ACCENT_BG);
            g.setStroke(dp(c, 1), warn ? WARN : ACCENT);
        } else {
            g.setColor(0xFF1B222A);
            g.setStroke(dp(c, 1), LINE);
        }
        return g;
    }

    /** 统一选中/未选中样式。 */
    static void setPill(Button b, boolean on) {
        Context c = b.getContext();
        b.setBackground(pillBg(c, on, false));
        b.setTextColor(on ? ACCENT : DIM);
    }

    static GradientDrawable roundRect(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static GradientDrawable circle(Context c, int color, int sizeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setSize(dp(c, sizeDp), dp(c, sizeDp));
        return g;
    }

    static View divider(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 1)));
        v.setLayoutParams(lp);
        return v;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams w(Context c, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        return lp;
    }

    static LinearLayout.LayoutParams wrap(Context c) {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams match(Context c) {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
