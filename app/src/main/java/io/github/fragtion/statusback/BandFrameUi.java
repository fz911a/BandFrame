package io.github.fragtion.statusback;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class BandFrameUi {
    static final int HEADER = 0xff222222;
    static final int ON_HEADER = 0xfff7f7f7;
    static final int ON_HEADER_MUTED = 0xffcdcdcd;

    private final Activity activity;
    final int background;
    final int surface;
    final int outline;
    final int text;
    final int muted;
    final int accent;
    final int highlight;
    final int controlRipple;
    final boolean dark;

    BandFrameUi(Activity activity) {
        this.activity = activity;
        dark = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        background = activity.getResources().getColor(R.color.bandframe_background);
        surface = dark ? 0xff1c1c1c : Color.WHITE;
        outline = dark ? 0xff363636 : 0xffdcdcdc;
        text = dark ? 0xfff2f2f2 : 0xff1b1b1b;
        muted = dark ? 0xffb8b8b8 : 0xff555555;
        accent = activity.getResources().getColor(R.color.bandframe_accent);
        highlight = dark ? 0xff303030 : 0xffe6e6e6;
        controlRipple = dark ? 0x22ffffff : 0x18000000;
    }

    int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout panel() {
        LinearLayout card = column();
        card.setBackground(shape(surface, 20, outline));
        card.setClipToOutline(true);
        return card;
    }

    TextView text(CharSequence value, int size, int color, String font) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(font, Typeface.NORMAL));
        return view;
    }

    TextView heading(int label) {
        TextView heading = text(activity.getText(label), 15, text, "sans-serif-medium");
        heading.setPadding(dp(4), dp(23), dp(4), dp(9));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        return heading;
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) shape.setStroke(dp(1), stroke);
        return shape;
    }

    RippleDrawable ripple(int fill, int radius, int stroke, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), shape(fill, radius, stroke), null);
    }

    boolean roomForColumns() {
        Configuration config = activity.getResources().getConfiguration();
        return config.screenWidthDp >= 350 && config.fontScale <= 1.2f;
    }

    void show(LinearLayout content) {
        int inset = dp(18);
        content.setPadding(inset, dp(16), inset, dp(28));
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
            activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
            activity.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackgroundColor(background);
        scroll.setFillViewport(true);
        scroll.addView(content, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        activity.setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = activity.getWindow().getInsetsController();
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (controller != null) controller.setSystemBarsAppearance(dark ? 0 : light, light);
        }
        scroll.requestApplyInsets();
    }

    ColorStateList switchThumb() {
        return new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
            new int[] {accent, muted});
    }

    ColorStateList switchTrack() {
        return new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
            new int[] {highlight, outline});
    }
}
