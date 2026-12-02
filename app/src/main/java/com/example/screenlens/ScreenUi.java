package com.example.screenlens;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ScreenUi {
    static final int BG = 0xFF101725;
    static final int PANEL = 0xFF192437;
    static final int LINE = 0xFF41516D;
    static final int TEXT = 0xFFF4F6FE;
    static final int MUTED = 0xFFC4CEDE;
    static final int ACCENT = 0xFFB6C5FF;
    static final int GOOD = 0xFF70E4AC;
    static final int WARNING = 0xFFFFCF77;

    private ScreenUi() {}

    static int dp(Context context, int count) {
        return Math.round(count * context.getResources().getDisplayMetrics().density);
    }

    static TextView label(Context context, String label, float size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(label);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setLineSpacing(dp(context, 2), 1f);
        return text;
    }

    static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    static void add(LinearLayout column, View view, int spacing) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(column.getContext(), spacing);
        column.addView(view, params);
    }

    static GradientDrawable shape(Context context, int fill, int radius, int outline) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(context, radius));
        if (outline != 0) background.setStroke(dp(context, 1), outline);
        return background;
    }

    static Button button(Context context, String label, boolean primary) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTextSize(16);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinimumHeight(dp(context, 50));
        button.setText(label);
        styleButton(button, primary);
        return button;
    }

    static void styleButton(Button button, boolean primary) {
        Context context = button.getContext();
        int fill = primary ? ACCENT : BG;
        int foreground = primary ? BG : ACCENT;
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, shape(context, fill, 12, Color.WHITE));
        background.addState(new int[0], shape(context, fill, 12, primary ? 0 : ACCENT));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44000000), background, null));
        button.setTextColor(foreground);
        button.setPaddingRelative(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 8));
    }

    static void icon(TextView view, int resource, int color) {
        Drawable icon = view.getContext().getDrawable(resource).mutate();
        icon.setTint(color);
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        view.setCompoundDrawablePadding(dp(view.getContext(), 9));
    }
}
