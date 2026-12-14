package io.github.fragtion.statusback;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;

/** Styles the call badges supplied by the IMS service for either SIM. */
final class VoiceBadgeHook {
    private static final String IMS_SERVICE = "com.sec.imsservice";
    private static final int MERGE_STYLE = 3;
    private static final String[] VOLTE_ARTWORK = {
        "stat_sys_data_volte", "stat_notify_volte_service_avaliable"
    };
    private static final String[] VOLTE_FIRST = {
        "stat_sys_data_volte1", "stat_notify_volte_service_avaliable_1",
        "stat_sys_data_volte", "stat_notify_volte_service_avaliable"
    };
    private static final String[] VOLTE_SECOND = {
        "stat_sys_data_volte2", "stat_notify_volte_service_avaliable_2",
        "stat_sys_data_volte", "stat_notify_volte_service_avaliable"
    };
    private static final String[] VOLTE_DUAL = {"stat_sys_data_volte_dual"};
    private static final String[] HD_ARTWORK = {"stat_sys_data_hd_volte"};
    private static final String[] VOWIFI_FIRST = {"stat_sys_data_vowifi1", "stat_sys_data_vowifi_amx_1"};
    private static final String[] VOWIFI_SECOND = {"stat_sys_data_vowifi2", "stat_sys_data_vowifi_amx_2"};
    private static final String[] VOWIFI_SINGLE = {"stat_sys_phone_vowifi", "stat_sys_data_vowifi_amx"};
    private final Set<ViewGroup> homeGroups = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private final ThreadLocal<Boolean> addingHome = new ThreadLocal<>();
    private final Map<ViewGroup, MergedPair> mergedGroups = new WeakHashMap<>();
    private final Set<View> mergedPrimary = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<View> suppressedSecondary = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private volatile int style;
    private volatile boolean numberedWifiCalling;
    private int reportedStyle;
    private Class<?> iconViewClass;
    private Field slotField;
    private Field resourceIcon;
    private Field contentDescription;
    private Field iconStatus;
    private Field visible;
    private Field blocked;
    private Method update;
    private Constructor<?> scaleDrawable;
    private boolean mergeReady;

    void reload(ContentResolver resolver) {
        style = MobileStyle.VOICE.read(resolver);
        numberedWifiCalling = MobileStyle.WIFI_CALLING.read(resolver) != 0;
    }

    void install(StatusBackModule module, ClassLoader cl, Class<?> manager)
            throws ReflectiveOperationException {
        Class<?> viewClass = cl.loadClass("com.android.systemui.statusbar.StatusBarIconView");
        iconViewClass = viewClass;
        Class<?> holder = cl.loadClass("com.android.systemui.statusbar.phone.StatusBarIconHolder");
        Class<?> iconClass = holder.getDeclaredField("icon").getType();
        slotField = StatusBackModule.field(viewClass, "mSlot");
        resourceIcon = StatusBackModule.field(iconClass, "icon");
        contentDescription = StatusBackModule.field(iconClass, "contentDescription");
        Field location = StatusBackModule.field(manager, "mLocation");
        Field group = StatusBackModule.field(manager, "mGroup");
        Method add = manager.getDeclaredMethod("addHolder", int.class, String.class, boolean.class, holder);
        Method get = viewClass.getDeclaredMethod("getIcon", iconClass);
        update = viewClass.getDeclaredMethod("updateDrawable", boolean.class);
        scaleDrawable = cl.loadClass("com.android.systemui.statusbar.ScalingDrawableWrapper")
            .getConstructor(Drawable.class, float.class);

        module.hook(add).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (!isImsSlot((String) chain.getArg(1))) return chain.proceed();
            Object owner = chain.getThisObject();
            boolean home = "HOME".equals(String.valueOf(location.get(owner)));
            ViewGroup parent = (ViewGroup) group.get(owner);
            if (home) homeGroups.add(parent);

            Boolean previous = addingHome.get();
            addingHome.set(home);
            try {
                Object result = chain.proceed();
                if (home) refreshMerge(parent);
                return result;
            } finally {
                if (previous == null) addingHome.remove();
                else addingHome.set(previous);
            }
        });

        module.hook(get).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Drawable original = (Drawable) chain.proceed();
            int choice = style;
            if ((choice == 0 && !numberedWifiCalling) || original == null || Build.VERSION.SDK_INT < 28) {
                return original;
            }
            View view = (View) chain.getThisObject();
            String slot = (String) slotField.get(view);
            if (!isImsSlot(slot)) return original;
            if (!Boolean.TRUE.equals(addingHome.get()) && !homeGroups.contains(view.getParent())) {
                return original;
            }

            Object status = chain.getArg(0);
            Context context = view.getContext();
            Icon icon = (Icon) resourceIcon.get(status);
            String name = resourceName(context, icon);
            String description = String.valueOf(contentDescription.get(status)).toLowerCase(Locale.ROOT);
            String diagnostic = "最近的通话徽标 · " + slot;
            if (numberedWifiCalling && canStyleWifiCalling(name, description)) {
                boolean second = "ims_volte2".equals(slot);
                Drawable wifiCalling = samsungArtwork(context, original, second ? VOWIFI_SECOND : VOWIFI_FIRST);
                String sim = second ? "2" : "1";
                if (wifiCalling == null) {
                    wifiCalling = withSimNumbers(context, samsungArtwork(context, original, VOWIFI_SINGLE), sim);
                }
                RuntimeStatus.mark(diagnostic, wifiCalling == null ? "未找到三星 VoWiFi 资源，保留系统徽标"
                    : "已显示三星 VoWiFi " + sim);
                return wifiCalling == null ? original : wifiCalling;
            }
            if (choice == 0) return original;
            if (!canStyleVoiceBadge(name, description)) {
                RuntimeStatus.mark(diagnostic, "保留系统徽标 · " + (name.isEmpty() ? "资源名不可读" : name));
                return original;
            }
            if (choice == MERGE_STYLE && mergedPrimary.contains(view)) {
                Drawable combined = combinedArtwork(context, original);
                if (combined != null) return combined;
            }
            String label = choice == 2 ? "HD" : ("ims_volte2".equals(slot) ? "VoLTE 2" : "VoLTE 1");
            String[] artwork = choice == 2 ? HD_ARTWORK
                : ("ims_volte2".equals(slot) ? VOLTE_SECOND : VOLTE_FIRST);
            Drawable updated = samsungArtwork(context, original, artwork);
            if (updated == null) {
                RuntimeStatus.mark(diagnostic, "此固件未找到三星 " + label + " 资源，保留系统徽标");
                return original;
            }
            RuntimeStatus.mark(diagnostic, "已使用三星 IMS " + label + " 资源");
            if (reportedStyle != choice) {
                reportedStyle = choice;
                Log.i(StatusBackModule.TAG, "VoLTE badge artwork: " + label);
            }
            return updated;
        });
        module.deoptimize(update);
        try {
            installMerge(module, cl, manager, holder, iconClass, group);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(StatusBackModule.TAG, "Could not install merged dual-SIM VoLTE layout", e);
            RuntimeStatus.mark("VoLTE 双卡合并", "布局 Hook 不可用 · " + e.getClass().getSimpleName());
        }
    }

    private void installMerge(StatusBackModule module, ClassLoader cl, Class<?> manager, Class<?> holder,
            Class<?> iconClass, Field group) throws ReflectiveOperationException {
        iconStatus = StatusBackModule.field(iconViewClass, "mIcon");
        visible = StatusBackModule.field(iconClass, "visible");
        blocked = StatusBackModule.field(iconViewClass, "mBlocked");
        Method iconVisible = iconViewClass.getDeclaredMethod("isIconVisible");
        Method setHolder = manager.getDeclaredMethod("onSetIconHolder", int.class, holder, boolean.class);
        Method remove = manager.getDeclaredMethod("onRemoveIcon", int.class);
        module.hook(iconVisible).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain ->
            style == MERGE_STYLE && suppressedSecondary.contains(chain.getThisObject())
                ? false : chain.proceed());
        for (Method event : new Method[] {setHolder, remove}) {
            module.hook(event).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                ViewGroup parent = (ViewGroup) group.get(chain.getThisObject());
                View before = parent.getChildAt((Integer) chain.getArg(0));
                Object result = chain.proceed();
                if (iconViewClass.isInstance(before) && homeGroups.contains(parent)
                        && isImsSlot((String) slotField.get(before))) {
                    refreshMerge(parent);
                }
                return result;
            });
        }
        Class<?> container = cl.loadClass("com.android.systemui.statusbar.phone.StatusIconContainer");
        module.deoptimize(container.getDeclaredMethod("onMeasure", int.class, int.class));
        module.deoptimize(container.getDeclaredMethod("onLayout", boolean.class,
            int.class, int.class, int.class, int.class));
        mergeReady = true;
    }

    private void refreshMerge(ViewGroup parent) {
        if (!mergeReady) return;
        MergedPair old = mergedGroups.get(parent);
        if (old == null && (style != MERGE_STYLE || iconStatus == null || Build.VERSION.SDK_INT < 28)) return;
        try {
            ImageView first = style == MERGE_STYLE ? activeBadge(parent, "ims_volte") : null;
            ImageView second = style == MERGE_STYLE ? activeBadge(parent, "ims_volte2") : null;
            if (old != null && first != null && second != null && old.matches(first, second)) {
                first.setContentDescription("双卡 VoLTE");
                return;
            }
            if (old != null) {
                mergedGroups.remove(parent);
                ImageView oldFirst = old.first.get();
                mergedPrimary.remove(oldFirst);
                suppressedSecondary.remove(old.second.get());
                if (oldFirst != null && oldFirst.getParent() == parent) {
                    Object status = iconStatus.get(oldFirst);
                    if (status != null) oldFirst.setContentDescription((CharSequence) contentDescription.get(status));
                    update.invoke(oldFirst, false);
                }
                parent.requestLayout();
                RuntimeStatus.mark("VoLTE 双卡合并", "已恢复各卡独立状态");
            }
            if (first == null || second == null || first.getDrawable() == null) return;
            Drawable combined = combinedArtwork(first.getContext(), first.getDrawable());
            if (combined == null) {
                RuntimeStatus.mark("VoLTE 双卡合并", "未找到可用的三星资源，保留分开显示");
                return;
            }
            first.setImageDrawable(combined);
            first.setContentDescription("双卡 VoLTE");
            mergedGroups.put(parent, new MergedPair(first, second));
            mergedPrimary.add(first);
            suppressedSecondary.add(second);
            parent.requestLayout();
            RuntimeStatus.mark("VoLTE 双卡合并", "两张卡已合并显示");
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(StatusBackModule.TAG, "Could not refresh the merged VoLTE badge", e);
        }
    }

    private ImageView activeBadge(ViewGroup parent, String slot) throws IllegalAccessException {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (!iconViewClass.isInstance(child) || !slot.equals(slotField.get(child))) continue;
            Object status = iconStatus.get(child);
            if (status == null || blocked.getBoolean(child) || !visible.getBoolean(status)) return null;
            String name = resourceName(child.getContext(), (Icon) resourceIcon.get(status));
            String desc = String.valueOf(contentDescription.get(status)).toLowerCase(Locale.ROOT);
            return canStyleVoiceBadge(name, desc) ? (ImageView) child : null;
        }
        return null;
    }

    private static boolean canStyleVoiceBadge(String name, String description) {
        if (isWifiCalling(name) || isWifiCalling(description) || name.contains("no_volte") || name.contains("no_hd")
                || name.contains("vo5g") || name.contains("vonr")) return false;
        return isVoiceBadge(name) || isVoiceBadge(description);
    }

    private Drawable combinedArtwork(Context context, Drawable original) {
        Drawable stock = samsungArtwork(context, original, VOLTE_DUAL);
        if (stock != null) return stock;
        return withSimNumbers(context, samsungArtwork(context, original, VOLTE_ARTWORK), "1,2");
    }

    private static Drawable withSimNumbers(Context context, Drawable logo, String sims) {
        if (logo == null || logo.getIntrinsicWidth() <= 0 || logo.getIntrinsicHeight() <= 0) return null;
        int baseWidth = logo.getIntrinsicWidth();
        int height = logo.getIntrinsicHeight();
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(height * 0.52f);
        int gap = Math.max(1, height / 12);
        Bitmap bitmap = Bitmap.createBitmap(baseWidth + gap + (int) Math.ceil(paint.measureText(sims)),
            height, Bitmap.Config.ARGB_8888);
        Resources resources = context.getResources();
        bitmap.setDensity(resources.getDisplayMetrics().densityDpi);
        Canvas canvas = new Canvas(bitmap);
        logo.setBounds(0, 0, baseWidth, height);
        logo.draw(canvas);
        canvas.drawText(sims, baseWidth + gap, (height - paint.ascent() - paint.descent()) / 2f, paint);
        return new BitmapDrawable(resources, bitmap);
    }

    private static final class MergedPair {
        final WeakReference<ImageView> first;
        final WeakReference<ImageView> second;

        MergedPair(ImageView first, ImageView second) {
            this.first = new WeakReference<>(first);
            this.second = new WeakReference<>(second);
        }

        boolean matches(ImageView a, ImageView b) {
            return first.get() == a && second.get() == b;
        }
    }

    private static boolean isImsSlot(String slot) {
        return "ims_volte".equals(slot) || "ims_volte2".equals(slot);
    }

    private static String resourceName(Context context, Icon icon) {
        if (icon == null || icon.getType() != Icon.TYPE_RESOURCE) return "";
        try {
            String owner = icon.getResPackage();
            if (owner == null || owner.isEmpty()) return "";
            Resources resources = owner.equals(context.getPackageName()) ? context.getResources()
                : context.getPackageManager().getResourcesForApplication(owner);
            return resources.getResourceEntryName(icon.getResId()).toLowerCase(Locale.ROOT);
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            return "";
        }
    }

    private static boolean isWifiCalling(String text) {
        return text.contains("wifi") || text.contains("wi-fi") || text.contains("wfc")
            || text.contains("vowlan") || text.contains("wlan") || text.contains("无线通话")
            || text.contains("無線通話");
    }

    private static boolean canStyleWifiCalling(String name, String description) {
        if (name.contains("no_vowifi") || name.contains("unregistered") || name.contains("disabled")
                || name.contains("cross_sim") || name.contains("crosssim")) return false;
        return isWifiCalling(name) || (name.isEmpty() && isWifiCalling(description));
    }

    private static boolean isVoiceBadge(String text) {
        return text.contains("volte") || text.contains("hd_voice") || text.contains("voice_hd")
            || text.contains("高清通话") || text.contains("高清语音") || text.contains("高畫質通話")
            || text.contains("hd voice") || text.contains("hd call") || text.contains("_hd_")
            || text.endsWith("_hd") || text.equals("hd");
    }

    private Drawable samsungArtwork(Context context, Drawable original, String[] names) {
        try {
            Resources resources = context.getPackageManager().getResourcesForApplication(IMS_SERVICE);
            for (String name : names) {
                int id = resources.getIdentifier(name, "drawable", IMS_SERVICE);
                if (id == 0) continue;
                Drawable icon = Icon.createWithResource(IMS_SERVICE, id).loadDrawable(context);
                if (icon == null) continue;
                int originalHeight = original.getIntrinsicHeight();
                int replacementHeight = icon.getIntrinsicHeight();
                if (originalHeight > 0 && replacementHeight > 0 && originalHeight != replacementHeight) {
                    float scale = (float) originalHeight / replacementHeight;
                    return (Drawable) scaleDrawable.newInstance(icon.mutate(), scale);
                }
                return icon.mutate();
            }
        } catch (PackageManager.NameNotFoundException | ReflectiveOperationException | RuntimeException e) {
            Log.w(StatusBackModule.TAG, "Could not load Samsung IMS status-bar artwork", e);
        }
        return null;
    }
}
