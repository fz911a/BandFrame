package io.github.fragtion.statusback;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.util.LruCache;

import java.lang.reflect.Constructor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Supplies separate rounded masks at the original bounds of each Samsung signal layer. */
final class StackedSignalPainter {
    private static final Pattern SIGNAL = Pattern.compile("stat_sys_signal_(5bar_)?dual([12])_([0-5])");

    private final Constructor<?> imageBitmap;
    private final Constructor<?> bitmapPainter;
    private final LruCache<String, Object> painters = new LruCache<>(64);

    StackedSignalPainter(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> image = cl.loadClass("androidx.compose.ui.graphics.AndroidImageBitmap");
        Class<?> imageType = cl.loadClass("androidx.compose.ui.graphics.ImageBitmap");
        Class<?> painter = cl.loadClass("androidx.compose.ui.graphics.painter.BitmapPainter");
        Class<?> marker = cl.loadClass("kotlin.jvm.internal.DefaultConstructorMarker");
        imageBitmap = image.getConstructor(Bitmap.class);
        bitmapPainter = painter.getConstructor(imageType, long.class, long.class, int.class, marker);
    }

    Object create(Context context, int id) throws ReflectiveOperationException {
        if (id == 0) return null;
        Resources resources = context.getResources();
        try {
            String name = resources.getResourceEntryName(id);
            Matcher matcher = SIGNAL.matcher(name);
            if (!matcher.matches() || !"com.android.systemui".equals(resources.getResourcePackageName(id))) {
                return null;
            }
            int count = matcher.group(1) == null ? 4 : 5;
            boolean upper = "1".equals(matcher.group(2));
            int level = Integer.parseInt(matcher.group(3));
            if (level > count) return null;
            Drawable original = context.getDrawable(id);
            if (original == null) return null;
            int width = original.getIntrinsicWidth();
            int height = original.getIntrinsicHeight();
            if (width <= 0 || height <= 0) return null;

            String key = name + ":" + width + ":" + height;
            Object cached = painters.get(key);
            if (cached != null) return cached;
            Bitmap bitmap = drawBars(count, level, upper, width, height);
            // The synthetic constructor defaults to a zero offset and the full bitmap size.
            Object painter = bitmapPainter.newInstance(imageBitmap.newInstance(bitmap), 0L, 0L, 6, null);
            painters.put(key, painter);
            Log.i(StatusBackModule.TAG, "Stacked rounded signal: " + name);
            return painter;
        } catch (Resources.NotFoundException e) {
            return null;
        }
    }

    private Bitmap drawBars(int count, int level, boolean upper, int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        float step = width * 0.92f / count;
        float barWidth = step * 0.64f;
        // Match the stock layer split: the upper bars end around 68%, the lower row starts at 75%.
        float baseline = height * (upper ? 0.68f : 0.93f);
        for (int i = 0; i < count; i++) {
            float x = width * 0.04f + step * i + (step - barWidth) / 2f;
            float barHeight = height * (upper ? 0.19f + 0.40f * i / (count - 1) : 0.18f);
            float radius = Math.min(barHeight, barWidth) / 2f;
            paint.setAlpha(i < level ? 255 : 84);
            canvas.drawRoundRect(x, baseline - barHeight, x + barWidth, baseline, radius, radius, paint);
        }
        return bitmap;
    }
}
