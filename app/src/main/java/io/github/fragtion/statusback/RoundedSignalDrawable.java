package io.github.fragtion.statusback;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class RoundedSignalDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int bars;
    private final int level;
    private final int width;
    private final int height;
    private int alpha = 255;
    private ColorFilter colorFilter;
    private ColorFilter tintFilter;
    private ColorStateList tint;
    private PorterDuff.Mode tintMode = PorterDuff.Mode.SRC_IN;

    RoundedSignalDrawable(int bars, int level, int width, int height) {
        this.bars = bars;
        this.level = level;
        this.width = width;
        this.height = height;
        paint.setColor(Color.WHITE);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float spacing = bounds.width() * 0.92f / bars;
        float barWidth = spacing * 0.65f;
        float bottom = bounds.bottom - bounds.height() * 0.12f;
        paint.setColorFilter(colorFilter == null ? tintFilter : colorFilter);
        for (int bar = 0; bar < bars; bar++) {
            float left = bounds.left + bounds.width() * 0.04f
                + spacing * bar + (spacing - barWidth) / 2;
            float barHeight = bounds.height() * (0.24f + 0.53f * bar / (bars - 1));
            paint.setAlpha(bar < level ? alpha : alpha / 3);
            float radius = barWidth * 0.33f;
            canvas.drawRoundRect(left, bottom - barHeight, left + barWidth, bottom,
                radius, radius, paint);
        }
    }

    @Override public int getIntrinsicWidth() { return width; }
    @Override public int getIntrinsicHeight() { return height; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getAlpha() { return alpha; }

    @Override public void setAlpha(int alpha) {
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        colorFilter = filter;
        invalidateSelf();
    }

    @Override public void setTintList(ColorStateList tint) {
        this.tint = tint;
        updateTint(getState());
    }

    @Override public void setTintMode(PorterDuff.Mode mode) {
        tintMode = mode;
        updateTint(getState());
    }

    @Override public boolean isStateful() {
        return tint != null && tint.isStateful();
    }

    @Override protected boolean onStateChange(int[] state) {
        if (!isStateful()) return false;
        updateTint(state);
        return true;
    }

    private void updateTint(int[] state) {
        tintFilter = tint == null || tintMode == null ? null
            : new PorterDuffColorFilter(tint.getColorForState(state, tint.getDefaultColor()), tintMode);
        invalidateSelf();
    }
}
