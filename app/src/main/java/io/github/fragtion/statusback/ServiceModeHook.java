package io.github.fragtion.statusback;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.telephony.SubscriptionManager;
import android.util.Log;
import android.widget.ArrayAdapter;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;

/** Observes Samsung's visible ServiceMode session and hands it back on pause. */
final class ServiceModeHook {
    static final String PACKAGE = "com.sec.android.RilServiceModeApp";
    static final String PHONE_PROCESS = "com.android.phone";
    static final String ACTION = BuildConfig.APPLICATION_ID + ".SERVICE_MODE_CARRIERS";
    static final String FROM_COLLECTOR = "from_collector";
    static final String NR_DC_CARRIERS = "nr_dc_carriers";
    static final String STANDALONE_NR = "standalone_nr";
    static final long VALID_MS = 8000;
    private static final String ACTIVITY = PACKAGE + ".ServiceModeApp";
    private static boolean installed;

    private ServiceModeHook() {}

    static void watchSharedProcess(StatusBackModule module) throws NoSuchMethodException {
        Method resume = Activity.class.getDeclaredMethod("onResume");
        module.hook(resume).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object activity = chain.getThisObject();
            if (ACTIVITY.equals(activity.getClass().getName())) install(module, activity.getClass().getClassLoader());
            return chain.proceed();
        });
    }

    static synchronized void install(StatusBackModule module, ClassLoader loader) {
        if (installed) return;
        try {
            Class<?> activityClass = loader.loadClass(ACTIVITY);
            Class<?> handlerClass = activityClass.getDeclaredField("t").getType();
            Field owner = StatusBackModule.field(handlerClass, "a");
            Field adapter = StatusBackModule.field(activityClass, "q");
            Method handle = handlerClass.getDeclaredMethod("handleMessage", Message.class);
            Field replyMessenger = StatusBackModule.field(activityClass, "u");
            Method pause = activityClass.getDeclaredMethod("onPause");
            module.hook(pause).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Activity activity = (Activity) chain.getThisObject();
                long pausedAt = SystemClock.elapsedRealtimeNanos();
                Object result = chain.proceed();
                if ("0011".equals(activity.getIntent().getStringExtra("keyString"))
                        && replyMessenger.get(activity) instanceof Messenger messenger) {
                    ServiceModeBackground.resumeAfterScreen(activity, messenger.getBinder(), pausedAt);
                }
                return result;
            });
            module.hook(handle).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Message message = (Message) chain.getArg(0);
                Object result = chain.proceed();
                try {
                    if (message.what == 1008) {
                        Activity activity = (Activity) owner.get(chain.getThisObject());
                        if ("0011".equals(activity.getIntent().getStringExtra("keyString"))) {
                            Bundle data = message.peekData();
                            byte[] frame = data == null ? null : data.getByteArray("response");
                            if (frame != null && frame.length > 0 && data.getInt("error") == 0) {
                                ServiceModeSample sample = ServiceModeSample.parse(frame);
                                if (sample == null && adapter.get(activity) instanceof ArrayAdapter<?> rows) {
                                    StringBuilder screen = new StringBuilder();
                                    for (int i = 0; i < rows.getCount(); i++) screen.append(rows.getItem(i)).append('\n');
                                    sample = ServiceModeSample.parseScreen(screen);
                                }
                                publish(activity, sample);
                            }
                        }
                    }
                } catch (IllegalAccessException | RuntimeException e) {
                    Log.w(StatusBackModule.TAG, "Could not read the ServiceMode screen reply", e);
                }
                return result;
            });
            installed = true;
            Log.i(StatusBackModule.TAG, "Observing Samsung ServiceMode screen replies.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(StatusBackModule.TAG, "ServiceMode screen observer unavailable.", e);
        }
    }

    static boolean publish(Context context, ServiceModeSample sample) {
        return publish(context, sample, false);
    }

    static boolean publish(Context context, ServiceModeSample sample, boolean fromCollector) {
        if (sample == null) return false;
        int subId = SubscriptionManager.getActiveDataSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(subId)
                || SubscriptionManager.getSlotIndex(subId) != sample.slot) return false;
        Intent reply = new Intent(ACTION).setPackage("com.android.systemui")
            .putExtra("sub", subId)
            .putExtra("sample", sample.payload())
            .putExtra(NR_DC_CARRIERS, sample.nrDcCarriers)
            .putExtra(STANDALONE_NR, sample.standaloneNr)
            .putExtra(FROM_COLLECTOR, fromCollector);
        try {
            context.sendBroadcast(reply, MainActivity.PERM,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            return true;
        } catch (RuntimeException e) {
            Log.w(StatusBackModule.TAG, "向 SystemUI 发送载波数据失败", e);
            return false;
        }
    }
}
