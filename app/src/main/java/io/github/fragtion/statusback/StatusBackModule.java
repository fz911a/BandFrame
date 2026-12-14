package io.github.fragtion.statusback;

import android.app.Application;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.ViewGroup;

import java.lang.ClassLoader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Lets chosen status-bar slots through Samsung's home-bar "simplification" gate
 * (StatusBarIconControllerImpl.hideBySimplification). The slot list lives in
 * Settings.Secure and is written by MainActivity; changes
 * apply live via a ContentObserver + refreshIconGroups().
 */
public final class StatusBackModule extends XposedModule {
    static final String TAG = "StatusBack";
    private static final String SLOT_IMS_1 = "ims_volte";
    private static final String SLOT_IMS_2 = "ims_volte2";

    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String PKG = "com.android.systemui.statusbar.phone.ui.";

    private static volatile Set<String> restore = parse(StatusBackSettings.DEFAULT_SLOTS);
    private static final Set<String> SEEN = Collections.synchronizedSet(new HashSet<>());
    private static Field locField, ctxField, groupField;
    private static final Set<Integer> displays = new HashSet<>();
    private static Method refresh;
    private static Object controller;
    private static boolean observing;
    private static MobileIconHook mobileIcons;
    private static VoiceBadgeHook voiceBadges;
    private static DataRadioMonitor radioMonitor;

    @Override public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        if (Build.VERSION.SDK_INT < 34) return;
        String process = param.getProcessName();
        try {
            if (ServiceModeBackground.SEC_PHONE.equals(process)) {
                Log.i(TAG, "已进入三星 SecPhone 进程 · " + BuildConfig.VERSION_NAME);
                ServiceModeBackground.install(this);
            } else if (ServiceModeHook.PHONE_PROCESS.equals(process)) {
                Log.i(TAG, "已进入电话主进程 · " + BuildConfig.VERSION_NAME);
                ServiceModeHook.watchSharedProcess(this);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "电话进程后台监听初始化失败", e);
        }
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        if (Build.VERSION.SDK_INT >= 34) {
            String pkg = param.getPackageName();
            if (ServiceModeBackground.SEC_PHONE.equals(pkg)) {
                try {
                    ServiceModeBackground.observeVendorSessions(this, param.getDefaultClassLoader());
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    Log.w(TAG, "三星诊断会话观察初始化失败", e);
                }
                return;
            }
            if (ServiceModeHook.PACKAGE.equals(pkg)) {
                ServiceModeHook.install(this, param.getDefaultClassLoader());
                return;
            }
        }
        if (!SYSTEM_UI.equals(param.getPackageName())) return;
        if (Build.VERSION.SDK_INT >= 28) {
            String process = Application.getProcessName();
            if (process != null && process.startsWith(SYSTEM_UI + ":")) return;
        }

        Log.i(TAG, "Module entered SystemUI");
        RuntimeStatus.mark("模块入口", "已进入 SystemUI");
        ClassLoader cl = param.getDefaultClassLoader();
        watchApplicationContext(cl, param.getApplicationInfo().className);
        Class<?> impl;
        Class<?> mgr;
        try {
            impl = cl.loadClass(PKG + "StatusBarIconControllerImpl");
            mgr = cl.loadClass(PKG + "IconManager");
            locField = field(mgr, "mLocation");
            ctxField = field(mgr, "mContext");
            try {
                refresh = impl.getDeclaredMethod("refreshIconGroups");
            } catch (NoSuchMethodException e) {
                refresh = impl.getDeclaredMethod("refreshIconGroups", int.class);
                groupField = field(mgr, "mGroup");
            }
            refresh.setAccessible(true);
            Method target = impl.getDeclaredMethod("hideBySimplification", mgr, String.class);
            target.setAccessible(true);

            hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    List<?> args = chain.getArgs();
                    Object manager = args.get(0);
                    String slot = args.get(1) instanceof String ? (String) args.get(1) : "";
                    if (CarrierStatusIcon.SLOT.equals(slot)) return !isHome(manager);
                    if (isHome(manager)) {
                        attach(manager, chain.getThisObject());
                        boolean show = restore.contains(slot);
                        if (SEEN.add(slot)) {
                            Log.i(TAG, "HOME slot: " + slot
                                + (show ? " -> allow" : " -> system default"));
                        }
                        if (show) return false;
                    }
                    return chain.proceed();
                });

            hookStackedImsVisibility(impl, mgr);
            RuntimeStatus.mark("隐藏图标 Hook", "已注册");
            Log.i(TAG, "Installed home status-bar slot hook in SystemUI.");
            log(Log.INFO, TAG, "Installed home status-bar slot hook in SystemUI.");
        } catch (Throwable t) {
            RuntimeStatus.mark("隐藏图标 Hook", "注册失败 · " + t.getClass().getSimpleName());
            Log.e(TAG, "Could not install slot hook; firmware class/method may differ.", t);
            log(Log.ERROR, TAG, "Could not install slot hook; firmware class/method may differ.", t);
            return;
        }

        try {
            MobileIconHook icons = new MobileIconHook(cl);
            icons.install(this);
            mobileIcons = icons;
            RuntimeStatus.mark("普通移动徽标 Hook", "已注册");
            Log.i(TAG, "Installed home mobile icon style hooks in SystemUI.");
            log(Log.INFO, TAG, "Installed home mobile icon style hooks in SystemUI.");
            try {
                new StackedMobileIconHook().install(this, cl, icons);
                RuntimeStatus.mark("双卡徽标 Hook", "已注册");
                Log.i(TAG, "Installed stacked mobile network badge hook.");
                log(Log.INFO, TAG, "Installed stacked mobile network badge hook.");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                RuntimeStatus.mark("双卡徽标 Hook", "注册失败 · " + e.getClass().getSimpleName());
                Log.w(TAG, "Stacked mobile network badge hook unavailable.", e);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RuntimeStatus.mark("普通移动徽标 Hook", "注册失败 · " + e.getClass().getSimpleName());
            Log.w(TAG, "Mobile icon styles are unavailable on this firmware.", e);
            log(Log.WARN, TAG, "Mobile icon styles are unavailable on this firmware.", e);
        }

        try {
            CarrierStatusIcon.installAccent(this, cl);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Carrier badge color hook unavailable", e);
        }
        try {
            CarrierStatusIcon.installWidthFit(this, cl);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Carrier badge width adjustment unavailable", e);
        }

        try {
            VoiceBadgeHook badges = new VoiceBadgeHook();
            badges.install(this, cl, mgr);
            voiceBadges = badges;
            RuntimeStatus.mark("VoLTE／HD／VoWiFi Hook", "已注册");
            Log.i(TAG, "Installed home IMS badge hook.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            String detail = e.getMessage();
            RuntimeStatus.mark("VoLTE／HD／VoWiFi Hook", "注册失败 · " + e.getClass().getSimpleName()
                + (detail == null ? "" : " · " + detail));
            Log.w(TAG, "VoLTE/HD badge hook unavailable.", e);
        }

        try {
            Method addGroup = impl.getDeclaredMethod("addIconGroup", mgr);
            hook(addGroup).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object manager = chain.getArg(0);
                if (isHome(manager)) attach(manager, chain.getThisObject());
                return chain.proceed();
            });
        } catch (NoSuchMethodException | RuntimeException | LinkageError e) {
            Log.i(TAG, "Using the slot hook to initialize settings observation.");
        }
    }

    private void watchApplicationContext(ClassLoader cl, String applicationClass) {
        if (applicationClass != null) {
            try {
                Method onCreate = cl.loadClass(applicationClass).getDeclaredMethod("onCreate");
                hook(onCreate).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    startRuntimeStatus((Context) chain.getThisObject());
                    return chain.proceed();
                });
                return;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Log.i(TAG, "Using Application.attach for diagnostics initialization.");
            }
        }
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            hook(attach).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Context context = (Context) chain.getArg(0);
                startRuntimeStatus(context);
                return result;
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.i(TAG, "Using home icon groups to start runtime diagnostics.");
        }
    }

    private static void startRuntimeStatus(Context context) {
        if (SYSTEM_UI.equals(context.getPackageName()) && (Build.VERSION.SDK_INT < 28
            || SYSTEM_UI.equals(Application.getProcessName()))) {
            RuntimeStatus.start(context);
        }
    }
    private void hookStackedImsVisibility(Class<?> controllerClass, Class<?> managerClass) {
        // One UI 9 also checks stacked-mobile visibility before adding the IMS slot to HOME.
        try {
            Method method = controllerClass.getDeclaredMethod(
                "hideByStackedMobileIcon", managerClass, String.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                String slot = (String) chain.getArg(1);
                if ((SLOT_IMS_1.equals(slot) || SLOT_IMS_2.equals(slot))
                    && restore.contains(slot) && isHome(chain.getArg(0))) {
                    return false;
                }
                return chain.proceed();
            });
        } catch (NoSuchMethodException ignored) {
            // Older firmware uses only the simplification check.
        } catch (RuntimeException | LinkageError e) {
            log(Log.WARN, TAG, "Could not install the stacked IMS visibility hook.", e);
        }
    }

    /** First HOME call: grab controller + Context, load config, watch for changes. */
    private static synchronized void attach(Object manager, Object owner) {
        try {
            controller = owner;
            if (groupField != null) {
                displays.add(displayId(manager));
            }
            if (observing) return;
            Context ctx = (Context) ctxField.get(manager);
            if (ctx == null) return;
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            RuntimeStatus.start(app);
            final ContentResolver cr = app.getContentResolver();
            reload(cr);
            Handler main = new Handler(Looper.getMainLooper());
            if (Build.VERSION.SDK_INT >= 31) main.post(() -> startRadioMonitor(app, owner));
            else RuntimeStatus.setCarrierReport("物理信道监听需要 Android 12 或更新版本。");
            Runnable applySettings = () -> {
                try {
                    reload(cr);
                    refreshGroups();
                    RuntimeStatus.mark("最近一次设置变更", "已刷新主状态栏");
                    Log.i(TAG, "Settings changed; refreshed status-bar icon groups");
                } catch (Throwable t) {
                    RuntimeStatus.mark("最近一次设置变更", "刷新失败 · " + t.getClass().getSimpleName());
                    Log.w(TAG, "Could not apply updated settings", t);
                }
            };
            ContentObserver observer = new ContentObserver(main) {
                @Override
                public void onChange(boolean selfChange) {
                    main.removeCallbacks(applySettings);
                    main.postDelayed(applySettings, 32);
                }
            };
            cr.registerContentObserver(Settings.Secure.getUriFor(StatusBackSettings.SLOTS_KEY), false, observer);
            cr.registerContentObserver(Settings.Secure.getUriFor(StatusBackSettings.FACTORY_KEY), false, observer);
            cr.registerContentObserver(Settings.Secure.getUriFor(StatusBackSettings.CARRIER_ACCENT_KEY),
                false, observer);
            for (MobileStyle style : MobileStyle.values()) {
                cr.registerContentObserver(Settings.Secure.getUriFor(style.key), false, observer);
            }
            observing = true;
            RuntimeStatus.mark("主状态栏设置监听", "已开始");
            Log.i(TAG, "Watching StatusBack settings for home icon groups");
        } catch (Throwable t) {
            RuntimeStatus.mark("主状态栏设置监听", "启动失败 · " + t.getClass().getSimpleName());
            Log.w(TAG, "attach failed", t);
        }
    }

    private static int displayId(Object manager) {
        try {
            ViewGroup group = (ViewGroup) groupField.get(manager);
            Display display = group == null ? null : group.getDisplay();
            if (display == null && group != null && Build.VERSION.SDK_INT >= 31
                && group.getContext().isUiContext()) {
                display = group.getContext().getDisplay();
            }
            return display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return Display.DEFAULT_DISPLAY;
        }
    }

    private static synchronized void refreshGroups() throws ReflectiveOperationException {
        if (controller == null) return;
        if (groupField == null) {
            refresh.invoke(controller);
            return;
        }
        for (Integer displayId : new HashSet<>(displays)) {
            refresh.invoke(controller, displayId);
        }
    }

    private static void reload(ContentResolver cr) {
        restore = parse(StatusBackSettings.restoreSlots(cr));
        if (mobileIcons != null) mobileIcons.reload(cr);
        if (voiceBadges != null) voiceBadges.reload(cr);
        if (radioMonitor != null) radioMonitor.reloadIndicator(cr);
        RuntimeStatus.mark("状态栏显示规则",
            StatusBackSettings.isFactoryDisplay(cr) ? "三星原厂" : "BandFrame 自定义");
        StringBuilder selection = new StringBuilder();
        for (MobileStyle style : MobileStyle.values()) {
            if (selection.length() != 0) selection.append("；");
            selection.append(style.title).append("=").append(style.choices[style.read(cr)]);
        }
        RuntimeStatus.mark("主进程读到的样式设置", selection.toString());
    }

    private static void startRadioMonitor(Context context, Object owner) {
        CarrierStatusIcon icon = null;
        try {
            icon = new CarrierStatusIcon(owner);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RuntimeStatus.mark("数据卡状态栏", "此固件的状态栏接口不可用");
            Log.w(TAG, "Could not initialize the data carrier status icon", e);
        }
        try {
            radioMonitor = new DataRadioMonitor(context, icon);
            radioMonitor.reloadIndicator(context.getContentResolver());
            radioMonitor.start();
        } catch (RuntimeException | LinkageError e) {
            RuntimeStatus.setCarrierReport("此固件的物理信道接口不可用。");
            Log.w(TAG, "Could not start the data carrier monitor", e);
        }
    }

    private static Set<String> parse(String s) {
        Set<String> out = new HashSet<>();
        if (s != null) {
            for (String p : s.split(",")) {
                p = p.trim();
                if (!p.isEmpty()) out.add(p);
            }
        }
        return out;
    }

    static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static boolean isHome(Object manager) {
        try {
            Object l = locField.get(manager);
            return l != null && "HOME".equals(l.toString());
        } catch (Throwable t) {
            return false;
        }
    }
}
