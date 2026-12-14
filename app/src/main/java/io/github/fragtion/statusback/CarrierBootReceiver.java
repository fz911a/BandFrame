package io.github.fragtion.statusback;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Starts the selected carrier feature after boot using the app's existing Root grant. */
public final class CarrierBootReceiver extends BroadcastReceiver {
    private static final AtomicBoolean STARTING = new AtomicBoolean();
    private static final long START_INTERVAL_MS = 15000;
    private static volatile long lastStart = -START_INTERVAL_MS;

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) startWhenEnabled(context, goAsync());
    }

    static void startWhenEnabled(Context context, PendingResult pending) {
        if (MobileStyle.DATA_RADIO.read(context.getContentResolver()) == 0
                || SystemClock.elapsedRealtime() - lastStart < START_INTERVAL_MS
                || !STARTING.compareAndSet(false, true)) {
            if (pending != null) pending.finish();
            return;
        }
        lastStart = SystemClock.elapsedRealtime();
        new Thread(() -> {
            try {
                RootDiagnostics.Result result = RootDiagnostics.startCarrierWorker();
                if (!result.success) Log.w("StatusBack", "三星电话服务启动失败 · " + result.text);
            } catch (IOException e) {
                Log.w("StatusBack", "无法以 Root 启动三星电话服务", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                STARTING.set(false);
                if (pending != null) pending.finish();
            }
        }, "StatusBack-carrier-start").start();
    }
}
