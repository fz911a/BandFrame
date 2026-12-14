package io.github.fragtion.statusback;

import android.content.ContentResolver;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.libxposed.api.XposedInterface.ExceptionMode;

/** Replaces the artwork shown in the home status bar after SystemUI chooses each icon. */
final class MobileIconHook {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String MOBILE = SYSTEM_UI + ".statusbar.pipeline.mobile.ui.";
    private static final String ICON = SYSTEM_UI + ".common.shared.model.Icon";
    private static final String DATA = "stat_sys_data_connected_";
    // Indices 0–2 keep the settings values used by previous APKs.
    private static final int FIRST_FIXED_5G = 3;
    private static final int FIRST_CARRIER_5G = 7;
    private static final String[] FIXED_5G = {
        "5g", "5g_one_shaped_chn", "5g_plus", "5ga_chn", "5g_uc_tmo", "5g_uwb_vzw",
        "5g_plus_att", "5g_plus_uscc"
    };
    private static final String[][] PAIRED_5G = {
        {"5g", "5g_plus"},
        {"5g_one_shaped_chn", "5g_plus_one_shaped"},
        {"5g", "5g_plus"},
        {"5g_one_shaped_chn", "5ga_chn"},
        {"5g_tmo", "5g_uc_tmo"},
        {"5g_vzw", "5g_uwb_vzw"},
        {"5g_att", "5g_plus_att"},
        {"5g_uscc", "5g_plus_uscc"}
    };
    private static final String[][] PAIRED_LTE = {
        {"lte", "lte_plus"},
        {"4g", "4g_plus"},
        {"4g_chn", "4g_plus_chn"},
        {"4g_lte_ltn", "4g_lte_plus_ltn"},
        {"lte_kt", "lte_plus_kt"},
        // These carriers have no separate 4G+ art in this firmware.
        {"4g_tmo", "4g_plus"},
        {"4g_vzw", "4g_plus"},
        {"4g_att", "4g_plus"},
        {"4g_uscc", "4g_plus"}
    };
    private static final String[] ROAMING = {
        "stat_sys_roaming", "stat_sys_roaming_large", "stat_sys_roaming_updated"
    };
    // Some builds select these resources through the roaming pipeline instead.
    private static final Set<String> ROAMING_ARTWORK = new HashSet<>(Arrays.asList(
        ROAMING[0], ROAMING[1], ROAMING[2], "stat_sys_signal_roam_cdma",
        "stat_sys_signal_roam_sprint", "stat_sys_signal_roam_sw", "stat_sys_signal_roaming"));
    private static final Pattern SIGNAL = Pattern.compile("stat_sys_signal_(5level_)?([0-5])");

    private enum Target { BADGE, SIGNAL, ROAMING }

    private final Map<ImageView, Target> views = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<ImageView, TrafficArrows> traffic = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<String> reported = Collections.synchronizedSet(new HashSet<>());
    private final Method bindMobile;
    private final Method bindIcon;
    private final Field location;
    private final Field resourceId;
    private final Field description;
    private final Class<?> resourceIcon;
    private final Constructor<?> newResource;
    private final Constructor<?> newLoaded;
    private volatile int nrStyle;
    private volatile boolean fixedNrBadge;
    private volatile int lteStyle;
    private volatile SignalStyle signalStyle = SignalStyle.DEFAULT;
    private volatile int roamingStyle;

    MobileIconHook(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> mobileBinder = cl.loadClass(MOBILE + "binder.MobileIconBinder");
        Class<?> model = cl.loadClass(MOBILE + "viewmodel.LocationBasedMobileViewModel");
        Class<?> logger = cl.loadClass(MOBILE + "MobileViewLogger");
        bindMobile = mobileBinder.getDeclaredMethod("bind$default", ViewGroup.class, model, logger);
        location = StatusBackModule.field(model, "location");

        Class<?> icon = cl.loadClass(ICON);
        Class<?> desc = cl.loadClass(SYSTEM_UI + ".common.shared.model.ContentDescription");
        Class<?> iconBinder = cl.loadClass(SYSTEM_UI + ".common.ui.binder.IconViewBinder");
        resourceIcon = cl.loadClass(ICON + "$Resource");
        Class<?> loadedIcon = cl.loadClass(ICON + "$Loaded");
        bindIcon = iconBinder.getDeclaredMethod("bind", icon, ImageView.class);
        resourceId = StatusBackModule.field(resourceIcon, "resId");
        description = StatusBackModule.field(resourceIcon, "contentDescription");
        newResource = resourceIcon.getConstructor(int.class, desc);
        newLoaded = loadedIcon.getConstructor(Drawable.class, desc);
    }

    void install(StatusBackModule module) {
        module.hook(bindIcon).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object original = chain.getArg(0);
            ImageView view = (ImageView) chain.getArg(1);
            Target target = views.get(view);
            if (target == null) return chain.proceed();
            Object replacement = resourceIcon.isInstance(original) ? replacement(original, view, target) : original;
            Object result = replacement == original ? chain.proceed()
                : chain.proceed(new Object[] {replacement, view});
            if (target == Target.BADGE) {
                TrafficArrows arrows = traffic.get(view);
                if (arrows != null) {
                    arrows.setHidden(shouldHideActivity(replacement, view.getResources()));
                }
            }
            return result;
        });

        module.hook(bindMobile).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            ViewGroup root = (ViewGroup) chain.getArg(0);
            Object model = chain.getArg(1);
            boolean home = "HOME".equals(String.valueOf(location.get(model)));
            ImageView badge = track(root, "mobile_type", Target.BADGE, home);
            if (badge != null) {
                if (home) {
                    if (!traffic.containsKey(badge)) traffic.put(badge, new TrafficArrows(root));
                } else {
                    TrafficArrows arrows = traffic.remove(badge);
                    if (arrows != null) arrows.setHidden(false);
                }
            }
            track(root, "mobile_signal", Target.SIGNAL, home);
            track(root, "mobile_roaming", Target.ROAMING, home);
            track(root, "mobile_roaming_updated", Target.ROAMING, home);
            return chain.proceed();
        });
    }

    void reload(ContentResolver resolver) {
        nrStyle = MobileStyle.NR.read(resolver);
        fixedNrBadge = MobileStyle.NR_STATE.read(resolver) == 1;
        lteStyle = MobileStyle.LTE.read(resolver);
        signalStyle = SignalStyle.values()[MobileStyle.SIGNAL.read(resolver)];
        roamingStyle = MobileStyle.ROAMING.read(resolver);
        Log.i(StatusBackModule.TAG, "Mobile styles: 5G=" + nrStyle + ", 4G=" + lteStyle
            + ", signal=" + signalStyle);
    }

    private ImageView track(ViewGroup root, String name, Target target, boolean home) {
        View view = findView(root, name);
        if (!(view instanceof ImageView)) return null;
        if (home) views.put((ImageView) view, target);
        else views.remove(view);
        return (ImageView) view;
    }

    private static View findView(ViewGroup root, String name) {
        int id = root.getResources().getIdentifier(name, "id", SYSTEM_UI);
        return id == 0 ? null : root.findViewById(id);
    }

    private Object replacement(Object original, ImageView view, Target target)
            throws ReflectiveOperationException {
        SignalStyle signal = signalStyle;
        if (target == Target.SIGNAL && signal == SignalStyle.DEFAULT) return original;
        if (target == Target.BADGE) return replaceBadge(original, view.getResources(), "ImageView");
        if (target == Target.ROAMING) return replaceRoaming(original, view.getResources(), "普通");
        int id = resourceId.getInt(original);
        if (id == 0) return original;
        Resources resources = view.getResources();
        if (signal != SignalStyle.ROUNDED) {
            int substitute = replaceSignalResource(id, resources, signal, false);
            return substitute == id ? original : newResource.newInstance(substitute, description.get(original));
        }
        try {
            if (!SYSTEM_UI.equals(resources.getResourcePackageName(id))) return original;
            String name = resources.getResourceEntryName(id);
            Matcher matcher = SIGNAL.matcher(name);
            if (!matcher.matches()) return original;
            int bars = matcher.group(1) == null ? 4 : 5;
            int level = Integer.parseInt(matcher.group(2));
            if (level > bars) return original;
            Drawable stock = view.getContext().getDrawable(id);
            if (stock == null || stock.getIntrinsicWidth() <= 0 || stock.getIntrinsicHeight() <= 0) {
                return original;
            }
            Drawable rounded = new RoundedSignalDrawable(bars, level,
                stock.getIntrinsicWidth(), stock.getIntrinsicHeight());
            Object updated = newLoaded.newInstance(rounded, description.get(original));
            report(name + " -> rounded signal bars");
            return updated;
        } catch (Resources.NotFoundException e) {
            return original;
        }
    }

    boolean hasBadgeStyle() {
        return nrStyle != 0 || lteStyle != 0;
    }

    boolean hasRoundedSignalStyle() {
        return signalStyle == SignalStyle.ROUNDED;
    }

    boolean hasStackedSignalStyle() {
        return signalStyle.appliesToStacked();
    }

    int replaceStackedSignalResource(int id, Resources resources) {
        return replaceSignalResource(id, resources, signalStyle, true);
    }

    private int replaceSignalResource(int id, Resources resources, SignalStyle style, boolean stacked) {
        if (id == 0) return id;
        try {
            if (!SYSTEM_UI.equals(resources.getResourcePackageName(id))) return id;
            String source = resources.getResourceEntryName(id);
            String target = style.drawable(source, stacked);
            if (target == null || target.equals(source)) return id;
            int replacement = resources.getIdentifier(target, "drawable", SYSTEM_UI);
            if (replacement == 0) return id;
            report(source + " -> " + target);
            return replacement;
        } catch (Resources.NotFoundException e) {
            return id;
        }
    }

    boolean shouldHideActivity(Object badge, Resources resources) throws IllegalAccessException {
        if (nrStyle < FIRST_CARRIER_5G) return false;
        int id = badgeResourceId(badge);
        if (id == 0) return false;
        try {
            if (!SYSTEM_UI.equals(resources.getResourcePackageName(id))) return false;
            String name = resources.getResourceEntryName(id);
            return name.startsWith(DATA) && is5gBadge(name.substring(DATA.length()))
                && !name.startsWith(DATA + "5g_available");
        } catch (Resources.NotFoundException e) {
            return false;
        }
    }

    Object replaceRoaming(Object original, Resources resources, String renderer)
            throws ReflectiveOperationException {
        int style = roamingStyle;
        if (style == 0) return original;
        int id = badgeResourceId(original);
        if (id == 0) return original;
        try {
            if (!SYSTEM_UI.equals(resources.getResourcePackageName(id))) return original;
            String name = resources.getResourceEntryName(id);
            if (!ROAMING_ARTWORK.contains(name)) return original;
            String target = ROAMING[style - 1];
            int substitute = resources.getIdentifier(target, "drawable", SYSTEM_UI);
            if (substitute == 0) return original;
            RuntimeStatus.mark(renderer + "状态栏漫游标识", name + " → " + target);
            return substitute == id ? original : newResource.newInstance(substitute, description.get(original));
        } catch (Resources.NotFoundException e) {
            return original;
        }
    }

    Object replaceBadge(Object original, Resources resources, String renderer)
            throws ReflectiveOperationException {
        int id = badgeResourceId(original);
        int updated = replaceBadgeResource(id, resources, renderer);
        return updated == id ? original : newResource.newInstance(updated, description.get(original));
    }

    int badgeResourceId(Object icon) throws IllegalAccessException {
        return resourceIcon.isInstance(icon) ? resourceId.getInt(icon) : 0;
    }

    int replaceBadgeResource(int id, Resources resources, String renderer) {
        if (!hasBadgeStyle() || id == 0) return id;
        String diagnostic = "最近的移动徽标 · " + renderer;
        try {
            if (!SYSTEM_UI.equals(resources.getResourcePackageName(id))) {
                RuntimeStatus.mark(diagnostic, "保留非 SystemUI 资源");
                return id;
            }
            String name = resources.getResourceEntryName(id);
            String badge = badgeName(name);
            if (badge == null) {
                RuntimeStatus.mark(diagnostic, "保留原样 · " + name);
                report(renderer + " keeps " + name);
                return id;
            }
            String replacement = DATA + badge;
            int substitute = resources.getIdentifier(replacement, "drawable", SYSTEM_UI);
            if (substitute == 0 || substitute == id) {
                RuntimeStatus.mark(diagnostic, (substitute == 0 ? "未找到目标资源 · " : "已是所选资源 · ")
                    + replacement);
                report(renderer + " keeps " + name + " (requested " + replacement + ")");
                return id;
            }
            report(renderer + " " + name + " -> " + replacement);
            RuntimeStatus.mark(diagnostic, name + " → " + replacement);
            return substitute;
        } catch (Resources.NotFoundException e) {
            RuntimeStatus.mark(diagnostic, "原始资源无法解析");
            return id;
        }
    }

    private void report(String mapping) {
        if (reported.add(mapping)) Log.i(StatusBackModule.TAG, "Mobile drawable: " + mapping);
    }

    private String badgeName(String name) {
        if (!name.startsWith(DATA)) return null;
        String type = name.substring(DATA.length());
        int nr = nrStyle;
        if (nr >= FIRST_FIXED_5G && is5gBadge(type)) {
            int index = nr - FIRST_FIXED_5G;
            if (fixedNrBadge) return FIXED_5G[index];
            if (type.startsWith("5g_available")) return null;
            return PAIRED_5G[index][isEnhanced5gBadge(type) ? 1 : 0];
        }
        // The original paired styles apply to ordinary 5G and 5G+ only.
        if (nr == 1 || nr == 2) {
            switch (type) {
                case "5g":
                case "5g_chn":
                case "5g_one_shaped":
                case "5g_one_shaped_chn":
                    return nr == 1 ? "5g" : "5g_one_shaped_chn";
                case "5g_plus":
                case "5g_plus_enlarged":
                case "5g_plus_one_shaped":
                    return nr == 1 ? "5g_plus" : "5g_plus_one_shaped";
                default:
                    break;
            }
        }
        int lte = lteStyle;
        if (lte == 0) return null;
        if (type.equals("lte") || type.startsWith("lte_") || type.equals("4g") || type.startsWith("4g_")) {
            return PAIRED_LTE[lte - 1][type.contains("_plus") ? 1 : 0];
        }
        return null;
    }

    private static boolean is5gBadge(String type) {
        return type.equals("5g") || type.startsWith("5g_")
            || type.equals("5ga") || type.startsWith("5ga_");
    }

    private static boolean isEnhanced5gBadge(String type) {
        // These resources describe the carrier's displayed tier, not the modem's CA state.
        return type.equals("5g_plus") || type.startsWith("5g_plus_")
            || type.equals("5ga") || type.startsWith("5ga_")
            || type.equals("5g_uc_tmo") || type.equals("5g_uwb_vzw");
    }

    private static final class TrafficArrows {
        private final List<ArrowView> views = new ArrayList<>();
        private boolean hidden;

        TrafficArrows(ViewGroup root) {
            for (String name : new String[] {"data_activity", "mobile_in", "mobile_out"}) {
                View view = findView(root, name);
                if (view != null) views.add(new ArrowView(view));
            }
        }

        void setHidden(boolean hide) {
            if (hidden == hide) return;
            hidden = hide;
            for (ArrowView arrow : views) {
                View view = arrow.view.get();
                if (view == null) continue;
                if (hide) arrow.savedAlpha = view.getAlpha();
                view.setAlpha(hide ? 0f : arrow.savedAlpha);
            }
            RuntimeStatus.mark("普通状态栏数据箭头", hide ? "已隐藏当前 5G 徽标的箭头" : "已恢复系统箭头");
        }
    }

    private static final class ArrowView {
        final WeakReference<View> view;
        float savedAlpha;

        ArrowView(View view) {
            this.view = new WeakReference<>(view);
        }
    }
}
