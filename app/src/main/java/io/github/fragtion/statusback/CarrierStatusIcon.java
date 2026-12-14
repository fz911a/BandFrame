package io.github.fragtion.statusback;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.UserHandle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Invoker;

/** Publishes one optional text icon through Samsung's status-bar controller. */
final class CarrierStatusIcon {
    static final String SLOT = "statusback_data_carrier";
    private static final Map<Icon, BadgeArtwork> ACCENT_ART = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile boolean accentHookInstalled;
    private final Object controller;
    private final Constructor<?> newHolder;
    private final Constructor<?> newIcon;
    private final Field iconField;
    private final Method setIcon;
    private final Method removeIcon;
    private final Object systemIcon;
    private final Object wrapContent;
    private CarrierChannels.Badge displayed;
    private boolean displayedAccent;
    private boolean failed;
    private boolean positionChecked;

    static void installAccent(StatusBackModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> view = loader.loadClass("com.android.systemui.statusbar.StatusBarIconView");
        Class<?> holder = loader.loadClass("com.android.systemui.statusbar.phone.StatusBarIconHolder");
        Class<?> status = holder.getDeclaredField("icon").getType();
        Field slot = StatusBackModule.field(view, "mSlot");
        Field iconField = StatusBackModule.field(status, "icon");
        Method getIcon = view.getDeclaredMethod("getIcon", status);
        module.hook(getIcon).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Drawable original = (Drawable) chain.proceed();
            if (original == null || !SLOT.equals(slot.get(chain.getThisObject()))) return original;
            BadgeArtwork artwork = ACCENT_ART.get(iconField.get(chain.getArg(0)));
            return artwork == null ? original : new AccentDrawable(original, artwork);
        });
        module.deoptimize(view.getDeclaredMethod("updateDrawable", boolean.class));
        accentHookInstalled = true;
    }

    static void installWidthFit(StatusBackModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> containerType = loader.loadClass("com.android.systemui.statusbar.phone.StatusIconContainer");
        Class<?> iconType = loader.loadClass("com.android.systemui.statusbar.StatusBarIconView");
        Field slot = StatusBackModule.field(iconType, "mSlot");
        Field measuredViews = StatusBackModule.field(containerType, "mMeasureViews");
        Field iconSpacing = StatusBackModule.field(containerType, "mIconSpacing");
        Field maxAvailable = StatusBackModule.field(containerType, "mMaxAvailableWidth");
        Field cutoutAvailable = StatusBackModule.field(containerType, "mCutoutRightSideAvailableWidth");
        Method measure = containerType.getDeclaredMethod("onMeasure", int.class, int.class);
        var measureOriginal = module.getInvoker(measure).setType(Invoker.Type.ORIGIN);
        module.hook(measure).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            ViewGroup container = (ViewGroup) chain.getThisObject();
            int widthSpec = (Integer) chain.getArg(0);
            if (container.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                    || View.MeasureSpec.getMode(widthSpec) == View.MeasureSpec.UNSPECIFIED) {
                return result;
            }

            int width = View.MeasureSpec.getSize(widthSpec);
            int max = maxAvailable.getInt(container);
            if (max > 0) width = Math.min(width, max);
            int cutout = cutoutAvailable.getInt(container);
            if (cutout > 0) width = Math.min(width, cutout);
            int remaining = width - container.getPaddingLeft() - container.getPaddingRight();
            int spacing = iconSpacing.getInt(container);
            List<?> views = (List<?>) measuredViews.get(container);
            // SystemUI places icons from right to left. Keep the battery and mobile group their full width.
            for (int index = views.size() - 1; index >= 0 && remaining > 0; index--) {
                View view = (View) views.get(index);
                int layoutWidth = view.getMeasuredWidth();
                remaining -= view.getPaddingStart() + view.getPaddingEnd();
                if (!iconType.isInstance(view) || !SLOT.equals(slot.get(view))) {
                    remaining -= layoutWidth + spacing;
                    continue;
                }

                if (!isNetworkBadge(view.getContentDescription())) break;
                int minWidth = Math.round(20 * view.getResources().getDisplayMetrics().density);
                int target = remaining - (index > 0 ? spacing : 0);
                ViewGroup.LayoutParams params = view.getLayoutParams();
                if (params.width != ViewGroup.LayoutParams.WRAP_CONTENT || target < minWidth
                        || target >= layoutWidth) break;
                // Re-run the stock measurement with a narrower badge so it fits before the cutout.
                ((ImageView) view).setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                params.width = target;
                view.forceLayout();
                try {
                    measureOriginal.invoke(container, widthSpec, chain.getArg(1));
                } finally {
                    params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    view.forceLayout();
                }
                break;
            }
            return result;
        });
        module.deoptimize(measure);
    }

    private static boolean isNetworkBadge(CharSequence description) {
        if (description == null) return false;
        String label = description.toString();
        return label.startsWith("数据卡 SA，") || label.startsWith("数据卡 NSA，") || label.startsWith("数据卡 NR-DC，");
    }

    CarrierStatusIcon(Object controller) throws ReflectiveOperationException {
        this.controller = controller;
        Class<?> controllerClass = controller.getClass();
        ClassLoader loader = controllerClass.getClassLoader();
        Class<?> holder = loader.loadClass("com.android.systemui.statusbar.phone.StatusBarIconHolder");
        iconField = StatusBackModule.field(holder, "icon");
        Class<?> icon = iconField.getType();
        Class<?> type = loader.loadClass(icon.getName() + "$Type");
        Class<?> shape = loader.loadClass(icon.getName() + "$Shape");
        newIcon = icon.getConstructor(UserHandle.class, String.class, Icon.class, int.class,
            int.class, CharSequence.class, type, shape);
        newHolder = holder.getDeclaredConstructor();
        newHolder.setAccessible(true);
        systemIcon = type.getField("SystemIcon").get(null);
        wrapContent = shape.getField("WRAP_CONTENT").get(null);
        setIcon = controllerClass.getMethod("setIcon", String.class, holder);
        removeIcon = controllerClass.getMethod("removeAllIconsForSlot", String.class);
    }

    void show(Context context, CarrierChannels.Badge badge, boolean accentEnabled) {
        String label = badge == null ? "" : badge.label;
        boolean useAccent = accentEnabled && accentHookInstalled && badge != null && badge.accentPrefixLength > 0;
        if (failed || (displayedAccent == useAccent && sameArtwork(displayed, badge))) return;
        try {
            if (badge == null) {
                removeIcon.invoke(controller, SLOT);
            } else {
                if (!positionChecked) positionBeforeMobile(context);
                Object holder = newHolder.newInstance();
                Object icon = newIcon.newInstance(UserHandle.getUserHandleForUid(0), context.getPackageName(),
                    artwork(context, badge, useAccent), 0, 0, "数据卡 " + label, systemIcon, wrapContent);
                iconField.set(holder, icon);
                setIcon.invoke(controller, SLOT, holder);
            }
            displayed = badge;
            displayedAccent = useAccent;
            RuntimeStatus.mark("数据卡状态栏", label.isEmpty() ? "已隐藏" : label);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            failed = true;
            try {
                removeIcon.invoke(controller, SLOT);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // The controller may have rejected the slot before inserting it.
            }
            RuntimeStatus.mark("数据卡状态栏", "更新失败 · " + e.getClass().getSimpleName());
            Log.w(StatusBackModule.TAG, "Could not update the data carrier status icon", e);
        }
    }

    private static boolean sameArtwork(CarrierChannels.Badge first, CarrierChannels.Badge second) {
        return first == second || (first != null && second != null
            && first.maxTextWidthDp == second.maxTextWidthDp && first.label.equals(second.label)
            && first.top.equals(second.top) && first.bottom.equals(second.bottom));
    }

    private void positionBeforeMobile(Context context) {
        positionChecked = true;
        try {
            Object iconList = StatusBackModule.field(controller.getClass(), "mStatusBarIconList").get(controller);
            Method getSlot = iconList.getClass().getMethod("getSlot", String.class);
            @SuppressWarnings("unchecked")
            List<Object> slots = (List<Object>) StatusBackModule.field(iconList.getClass(), "mSlots").get(iconList);
            Field name = StatusBackModule.field(getSlot.getReturnType(), "mName");
            Set<String> mobileSlots = mobileSlotNames(context.getResources());
            for (Object slot : slots) {
                String slotName = (String) name.get(slot);
                if (!mobileSlots.contains(slotName)) continue;
                Object badgeSlot = getSlot.invoke(iconList, SLOT);
                Method hasIcons = badgeSlot.getClass().getMethod("hasIconsInSlot");
                // Move the empty slot before SystemUI calculates the index of its first view.
                if (Boolean.FALSE.equals(hasIcons.invoke(badgeSlot)) && slots.remove(badgeSlot)) {
                    slots.add(slots.indexOf(slot), badgeSlot);
                    RuntimeStatus.mark("载波徽标位置", "紧邻移动网络图标组 · " + slotName);
                }
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(StatusBackModule.TAG, "Could not position the data carrier slot near mobile icons", e);
        }
        RuntimeStatus.mark("载波徽标位置", "未找到移动网络槽位，使用原位置");
    }

    private static Set<String> mobileSlotNames(Resources resources) {
        Set<String> names = new HashSet<>();
        for (String name : new String[] {"mobile", "mobile2", "stacked_mobile", "mobile_stacked"}) {
            names.add(name);
            int id = resources.getIdentifier("status_bar_" + name, "string", "android");
            if (id != 0) names.add(resources.getString(id));
        }
        if (Build.VERSION.SDK_INT == 37) {
            // One UI 9's standard SIM 1, SIM 2 and stacked mobile slot resources.
            for (int id : new int[] {0x01041053, 0x01041054, 0x01041063}) {
                try {
                    if (resources.getResourceEntryName(id).contains("mobile")) names.add(resources.getString(id));
                } catch (Resources.NotFoundException ignored) {
                    // Other Android 17 builds can use a different framework resource table.
                }
            }
        }
        return names;
    }

    private static Icon artwork(Context context, CarrierChannels.Badge badge, boolean useAccent) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        paint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        float density = metrics.density;
        int height = Math.round(15 * density);
        int padding = Math.max(1, Math.round(density));
        float maxTextWidth = badge.maxTextWidthDp * density;
        float topSize = (badge.maxTextWidthDp > 18 ? 8.5f : 9) * density;
        float bottomSize = 8.5f * density;
        Rect top = new Rect();
        Rect bottom = new Rect();
        // Keep each baseline independent of the letters and digits in its row.
        paint.setTextSize(topSize);
        paint.getTextBounds("H", 0, 1, top);
        int topCapHeight = -top.top;
        paint.setTextSize(bottomSize);
        paint.getTextBounds("H", 0, 1, bottom);
        int bottomCapHeight = -bottom.top;

        measureRow(paint, badge.top, topSize, maxTextWidth, top);
        float topScale = paint.getTextScaleX();
        measureRow(paint, badge.bottom, bottomSize, maxTextWidth, bottom);
        int width = Math.max(top.width(), bottom.width()) + 2 * padding;
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        image.setDensity(metrics.densityDpi);
        Canvas canvas = new Canvas(image);
        Bitmap accent = useAccent ? Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) : null;
        Canvas accentCanvas = accent == null ? null : new Canvas(accent);
        float gap = Math.max(1, density);
        float topBaseline = (height + topCapHeight - gap - bottomCapHeight) / 2;
        float bottomBaseline = topBaseline + gap + bottomCapHeight;
        drawRow(canvas, accentCanvas, paint, badge.bottom, bottom, width, bottomBaseline, bottomCapHeight,
            badge.bottom.length() - badge.accentSuffixLength, badge.bottom.length());
        paint.setTextSize(topSize);
        paint.setTextScaleX(topScale);
        drawRow(canvas, accentCanvas, paint, badge.top, top, width, topBaseline, topCapHeight,
            0, badge.accentPrefixLength);
        if (accent == null) return Icon.createWithBitmap(image);

        Bitmap fallback = image.copy(Bitmap.Config.ARGB_8888, true);
        accent.setDensity(metrics.densityDpi);
        new Canvas(fallback).drawBitmap(accent, 0, 0, null);
        Icon icon = Icon.createWithBitmap(fallback);
        ACCENT_ART.put(icon, new BadgeArtwork(image, accent));
        return icon;
    }

    private static void measureRow(Paint paint, String text, float size, float maxWidth, Rect bounds) {
        paint.setTextSize(size);
        paint.setTextScaleX(1);
        float width = paint.measureText(text);
        if (width > maxWidth) paint.setTextScaleX(maxWidth / width);
        paint.getTextBounds(text, 0, text.length(), bounds);
    }

    private static void drawRow(Canvas canvas, Canvas accent, Paint paint, String text, Rect bounds, int width,
            float baseline, int capHeight, int accentStart, int accentEnd) {
        float x = (width - bounds.width()) / 2f - bounds.left;
        if (accent != null && accentStart < accentEnd) {
            accent.drawText(text, accentStart, accentEnd, x + paint.measureText(text, 0, accentStart),
                baseline, paint);
            drawNumerals(canvas, paint, text, 0, accentStart, x, baseline, capHeight);
            drawNumerals(canvas, paint, text, accentEnd, text.length(), x, baseline, capHeight);
            return;
        }
        drawNumerals(canvas, paint, text, 0, text.length(), x, baseline, capHeight);
    }

    private static void drawNumerals(Canvas canvas, Paint paint, String text, int start, int end,
            float x, float baseline, int capHeight) {
        if (start >= end) return;
        int digit = text.indexOf('1', start);

        Rect one = new Rect();
        paint.getTextBounds("1", 0, 1, one);
        if (digit < 0 || digit >= end || one.height() == 0 || (one.height() == capHeight && one.bottom == 0)) {
            canvas.drawText(text, start, end, x + paint.measureText(text, 0, start), baseline, paint);
            return;
        }

        while (digit >= 0 && digit < end) {
            float digitX = x + paint.measureText(text, 0, digit);
            if (digit > start) {
                canvas.drawText(text, start, digit, x + paint.measureText(text, 0, start), baseline, paint);
            }
            int saved = canvas.save();
            // Fit the numeral's ink to the same cap height and baseline as the letters.
            canvas.scale(1, (float) capHeight / one.height(), digitX, baseline);
            canvas.drawText(text, digit, digit + 1, digitX, baseline - one.bottom, paint);
            canvas.restoreToCount(saved);
            start = digit + 1;
            digit = text.indexOf('1', start);
        }
        if (start < end) {
            canvas.drawText(text, start, end, x + paint.measureText(text, 0, start), baseline, paint);
        }
    }

    private record BadgeArtwork(Bitmap base, Bitmap accent) {}

    private static final class AccentDrawable extends Drawable {
        private static final int CYAN_ON_DARK = 0xFF08FFFF;
        private static final int BLUE_ON_LIGHT = 0xFF006B9E;
        private static final ColorFilter CYAN_FILTER = new PorterDuffColorFilter(CYAN_ON_DARK, PorterDuff.Mode.SRC_IN);
        private static final ColorFilter BLUE_FILTER = new PorterDuffColorFilter(BLUE_ON_LIGHT, PorterDuff.Mode.SRC_IN);

        private final BadgeArtwork artwork;
        private final Drawable original;
        private final Paint base = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint accent = new Paint(Paint.FILTER_BITMAP_FLAG);
        private int tint = Color.WHITE;
        private ColorFilter tintFilter;
        private ColorFilter explicitFilter;

        AccentDrawable(Drawable original, BadgeArtwork artwork) {
            this.original = original;
            this.artwork = artwork;
            accent.setColorFilter(CYAN_FILTER);
        }

        @Override public void draw(Canvas canvas) {
            canvas.drawBitmap(artwork.base(), null, getBounds(), base);
            canvas.drawBitmap(artwork.accent(), null, getBounds(), accent);
        }

        @Override public int getIntrinsicWidth() { return original.getIntrinsicWidth(); }
        @Override public int getIntrinsicHeight() { return original.getIntrinsicHeight(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

        @Override public void setAlpha(int alpha) {
            base.setAlpha(alpha);
            accent.setAlpha(alpha);
            invalidateSelf();
        }

        @Override public void setTintList(ColorStateList colors) {
            tint = colors == null ? Color.WHITE : colors.getDefaultColor();
            tintFilter = colors == null ? null : new PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN);
            setColorFilter(explicitFilter);
        }

        @Override public ColorFilter getColorFilter() {
            return explicitFilter;
        }

        @Override public void setColorFilter(ColorFilter filter) {
            explicitFilter = filter;
            base.setColorFilter(filter == null ? tintFilter : filter);
            int textColor = tint;
            if (filter instanceof ColorMatrixColorFilter matrixFilter) {
                ColorMatrix matrix = new ColorMatrix();
                matrixFilter.getColorMatrix(matrix);
                float[] values = matrix.getArray();
                if (values[0] == 0 && values[6] == 0 && values[12] == 0) {
                    textColor = Color.rgb((int) values[4], (int) values[9], (int) values[14]);
                }
            }
            accent.setColorFilter(Color.luminance(textColor) < 0.4 ? BLUE_FILTER : CYAN_FILTER);
            invalidateSelf();
        }
    }
}
