package io.github.fragtion.statusback;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;

/** Styles the Compose badge and both signal layers in the stacked home status bar. */
final class StackedMobileIconHook {
    private static final String STATUS_BAR = "com.android.systemui.statusbar.";
    private static final String PIPELINE = STATUS_BAR + "pipeline.";

    private final Map<View, Boolean> locations = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, WeakReference<View>> homeModels =
        Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<Object> hiddenActivity = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private final ThreadLocal<Context> signalContext = new ThreadLocal<>();
    private StackedSignalPainter signalPainter;
    private boolean reportedMissingBadge;

    void install(StatusBackModule module, ClassLoader cl, MobileIconHook icons)
            throws ReflectiveOperationException {
        Class<?> binder = cl.loadClass(PIPELINE + "mobile.ui.binder.StackedMobileIconBinder");
        Method bind = binder.getDeclaredMethod("bind",
            cl.loadClass(PIPELINE + "shared.ui.view.SingleBindableStatusBarComposeIconView"),
            cl.loadClass("dagger.Lazy"),
            cl.loadClass(PIPELINE + "mobile.ui.viewmodel.StackedMobileIconViewModelImpl$Factory"),
            cl.loadClass(PIPELINE + "mobile.ui.viewmodel.StackedMobileIconViewModelKairos$Factory"),
            cl.loadClass(STATUS_BAR + "phone.StatusBarLocation"),
            cl.loadClass(PIPELINE + "mobile.ui.util.MobileSignalIconResource"),
            cl.loadClass(STATUS_BAR + "phone.IndicatorScaleGardener"));

        Class<?> locals = cl.loadClass("androidx.compose.ui.platform.AndroidCompositionLocals_androidKt");
        Field localView = StatusBackModule.field(locals, "LocalView");
        Field localContext = StatusBackModule.field(locals, "LocalContext");
        Class<?> composer = cl.loadClass("androidx.compose.runtime.Composer");
        Method consume = composer.getMethod("consume",
            cl.loadClass("androidx.compose.runtime.CompositionLocal"));

        Class<?> stacked = cl.loadClass(PIPELINE + "shared.ui.composable.StackedMobileIconKt");
        Class<?> modifier = cl.loadClass("androidx.compose.ui.Modifier");
        Class<?> models = cl.loadClass(PIPELINE + "mobile.ui.viewmodel.StackedMobileIconViewModel");
        Class<?> signalResources = cl.loadClass(PIPELINE + "mobile.ui.util.MobileSignalIconResource");
        Class<?> scaleGardener = cl.loadClass(STATUS_BAR + "phone.IndicatorScaleGardener");
        Method drawStack = stacked.getDeclaredMethod("StackedMobileIcon",
            models, signalResources, scaleGardener, modifier, composer, int.class);
        Class<?> binding = cl.loadClass(PIPELINE
            + "mobile.ui.binder.StackedMobileIconBinder$bind$2$$ExternalSyntheticLambda2");
        Method bindModel = binding.getDeclaredMethod("invoke", Object.class, Object.class);
        Field boundModel = StatusBackModule.field(binding, "f$0");
        Field boundView = StatusBackModule.field(binding, "f$3");
        Class<?> initializer = cl.loadClass(PIPELINE
            + "mobile.ui.StackedMobileBindableIcon$initializer$1$$ExternalSyntheticLambda0");
        Method initView = initializer.getDeclaredMethod("invoke");

        Class<?> painters = cl.loadClass("androidx.compose.ui.res.PainterResources_androidKt");
        Method painterResource = painters.getDeclaredMethod("painterResource",
            int.class, composer, int.class);

        module.hook(bind).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            locations.put((View) chain.getArg(0), "HOME".equals(String.valueOf(chain.getArg(4))));
            return chain.proceed();
        });

        module.hook(bindModel).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object bindingInstance = chain.getThisObject();
            Object model = boundModel.get(bindingInstance);
            View view = (View) boundView.get(bindingInstance);
            if (isHome(view)) {
                homeModels.put(model, new WeakReference<>(view));
                RuntimeStatus.mark("双卡主状态栏绑定", "已观测到");
            } else {
                homeModels.remove(model);
                hiddenActivity.remove(model);
            }
            return chain.proceed();
        });

        for (String variant : new String[] {"Impl", "Kairos"}) {
            Class<?> model = cl.loadClass(models.getName() + variant);
            Method networkBadge = model.getDeclaredMethod("getNetworkTypeIcon");
            Method activityBadge = model.getDeclaredMethod("getActivityIcon");
            module.hook(networkBadge).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object original = chain.proceed();
                Object owner = chain.getThisObject();
                WeakReference<View> tracked = homeModels.get(owner);
                View home = tracked == null ? null : tracked.get();
                if (home == null) {
                    hiddenActivity.remove(owner);
                    return original;
                }
                if (icons.hasBadgeStyle() && original == null && !reportedMissingBadge) {
                    reportedMissingBadge = true;
                    Log.i(StatusBackModule.TAG, "Stacked model has no active-data network badge");
                }
                if (original == null) {
                    RuntimeStatus.mark("最近的移动徽标 · stacked model", "当前没有数据网络徽标");
                }
                Object replacement = icons.replaceBadge(original, home.getResources(), "stacked model");
                if (icons.shouldHideActivity(replacement, home.getResources())) {
                    if (hiddenActivity.add(owner)) {
                        RuntimeStatus.mark("双卡状态栏数据箭头", "已隐藏当前 5G 徽标的箭头");
                    }
                } else if (hiddenActivity.remove(owner)) {
                    RuntimeStatus.mark("双卡状态栏数据箭头", "已恢复系统箭头");
                }
                return replacement;
            });
            module.hook(activityBadge).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                return hiddenActivity.contains(chain.getThisObject()) ? null : chain.proceed();
            });
        }
        // Hook the getters before Compose captures them, and retain their calls on AOT builds.
        module.deoptimize(initView);
        module.deoptimize(drawStack);

        try {
            Method roamingImpl = cl.loadClass(models.getName() + "Impl").getDeclaredMethod("getRoamingIcon");
            Method roamingKairos = cl.loadClass(models.getName() + "Kairos").getDeclaredMethod("getRoamingIcon");
            for (Method roamingBadge : new Method[] {roamingImpl, roamingKairos}) {
                module.hook(roamingBadge).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object original = chain.proceed();
                    WeakReference<View> tracked = homeModels.get(chain.getThisObject());
                    View home = tracked == null ? null : tracked.get();
                    return home == null ? original : icons.replaceRoaming(original, home.getResources(), "双卡");
                });
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RuntimeStatus.mark("双卡漫游标识 Hook", "注册失败 · " + e.getClass().getSimpleName());
            Log.w(StatusBackModule.TAG, "Stacked roaming style unavailable.", e);
        }

        module.hook(painterResource).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            int id = (Integer) chain.getArg(0);
            Context context = signalContext.get();
            if (context != null) {
                if (!icons.hasRoundedSignalStyle()) {
                    int replacement = icons.replaceStackedSignalResource(id, context.getResources());
                    if (replacement != id) {
                        int changed = (Integer) chain.getArg(2);
                        return chain.proceed(new Object[] {replacement, chain.getArg(1), changed & ~0xE});
                    }
                    return chain.proceed();
                }
                // Keep the original Compose resource calls and their remembered state.
                Object original = chain.proceed();
                try {
                    Object painter = signalPainter.create(context, id);
                    return painter == null ? original : painter;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Log.w(StatusBackModule.TAG, "Could not draw rounded stacked signal.", e);
                    return original;
                }
            }
            return chain.proceed();
        });

        try {
            Method signal = stacked.getDeclaredMethod("StackedMobileIcon-YKxb1Os",
                cl.loadClass(PIPELINE + "mobile.ui.model.DualSim"), long.class, String.class,
                modifier, signalResources,
                boolean.class, cl.loadClass("com.android.systemui.common.shared.model.Icon$Resource"),
                Integer.class, float.class, float.class, composer, int.class);
            signalPainter = new StackedSignalPainter(cl);
            module.hook(signal).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (!icons.hasStackedSignalStyle()) return chain.proceed();
                Object composition = chain.getArg(10);
                View host = (View) consume.invoke(composition, localView.get(null));
                if (!isHome(host)) return chain.proceed();
                Context context = (Context) consume.invoke(composition, localContext.get(null));
                if (context == null) return chain.proceed();

                Context previous = signalContext.get();
                signalContext.set(context);
                try {
                    return chain.proceed();
                } finally {
                    if (previous == null) signalContext.remove();
                    else signalContext.set(previous);
                }
            });
            Log.i(StatusBackModule.TAG, "Installed stacked signal style hook.");
            RuntimeStatus.mark("双卡信号格 Hook", "已注册");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RuntimeStatus.mark("双卡信号格 Hook", "注册失败 · " + e.getClass().getSimpleName());
            Log.w(StatusBackModule.TAG, "Stacked signal style unavailable.", e);
        }

    }

    private boolean isHome(View host) {
        for (View view = host; view != null;) {
            Boolean home = locations.get(view);
            if (home != null) return home;
            ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return false;
    }
}
