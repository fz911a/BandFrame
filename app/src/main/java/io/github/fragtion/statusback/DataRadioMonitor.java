package io.github.fragtion.statusback;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Log;

/** Updates the active data card's badge from fresh Samsung ServiceMode screens. */
final class DataRadioMonitor {
    private static final int NO_SUBSCRIPTION = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private static final String WAITING = "正在等待三星 ServiceMode 数据。选择任一状态栏载波样式即可启用亮屏后台采集。";

    private final Context context;
    private final CarrierStatusIcon indicator;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expireSample = this::showWaiting;
    private final ActiveDataListener activeData = new ActiveDataListener();
    private int subscription = NO_SUBSCRIPTION;
    private int indicatorStyle;
    private boolean accentEnabled;
    private long collectorValidUntil;
    private CarrierChannels channels;

    DataRadioMonitor(Context context, CarrierStatusIcon indicator) {
        this.context = context;
        this.indicator = indicator;
    }

    void start() {
        if (Build.VERSION.SDK_INT >= 34) listenToServiceMode();
        selectSubscription();
        try {
            TelephonyManager telephony = context.getSystemService(TelephonyManager.class);
            if (telephony != null) telephony.registerTelephonyCallback(context.getMainExecutor(), activeData);
        } catch (RuntimeException e) {
            Log.w(StatusBackModule.TAG, "Could not observe the active data subscription", e);
        }
    }

    void reloadIndicator(ContentResolver resolver) {
        indicatorStyle = MobileStyle.DATA_RADIO.read(resolver);
        accentEnabled = StatusBackSettings.isCarrierAccentEnabled(resolver);
        updateIndicator();
    }

    private void selectSubscription() {
        int active = SubscriptionManager.getActiveDataSubscriptionId();
        if (active != subscription) {
            subscription = active;
            main.removeCallbacks(expireSample);
        }
        showWaiting();
    }

    private void listenToServiceMode() {
        try {
            int phoneUid = context.getPackageManager().getPackageUid(ServiceModeHook.PACKAGE, 0);
            context.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context receiver, Intent intent) {
                    if (getSentFromUid() != phoneUid) return;
                    int active = SubscriptionManager.getActiveDataSubscriptionId();
                    if (intent.getIntExtra("sub", NO_SUBSCRIPTION) != active) return;
                    acceptSample(ServiceModeSample.fromPayload(intent.getStringExtra("sample")),
                        intent.getBooleanExtra(ServiceModeHook.FROM_COLLECTOR, false),
                        intent.getIntExtra(ServiceModeHook.NR_DC_CARRIERS, 0),
                        intent.getBooleanExtra(ServiceModeHook.STANDALONE_NR, false));
                }
            }, new IntentFilter(ServiceModeHook.ACTION), "android.permission.MODIFY_PHONE_STATE",
                main, Context.RECEIVER_EXPORTED);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            Log.w(StatusBackModule.TAG, "Could not receive Samsung ServiceMode samples", e);
        }
    }

    private void acceptSample(ServiceModeSample sample, boolean fromCollector,
            int nrDcCarriers, boolean standaloneNr) {
        int active = SubscriptionManager.getActiveDataSubscriptionId();
        if (active != subscription) selectSubscription();
        if (sample == null || !SubscriptionManager.isValidSubscriptionId(subscription)
                || sample.slot != SubscriptionManager.getSlotIndex(subscription)) return;
        long now = SystemClock.uptimeMillis();
        if (fromCollector) collectorValidUntil = now + ServiceModeHook.VALID_MS;
        else if (now < collectorValidUntil) return;
        main.removeCallbacks(expireSample);
        main.postDelayed(expireSample, ServiceModeHook.VALID_MS);
        CarrierChannels reported = new CarrierChannels();
        for (ServiceModeSample.Reading carrier : sample.readings) {
            reported.add(carrier.nr, carrier.primary, carrier.band, carrier.khz);
        }
        reported.setNrDcCarriers(nrDcCarriers);
        reported.setStandaloneNr(standaloneNr);
        if (sample.incomplete) reported.markIncompleteBandwidth();
        channels = reported;
        publish(cardTitle() + "\n数据来源 · 三星 ServiceMode\n" + channels.describe());
    }

    private void showWaiting() {
        collectorValidUntil = 0;
        channels = null;
        if (SubscriptionManager.isValidSubscriptionId(subscription)) publish(cardTitle() + "\n" + WAITING);
        else publish("当前没有活动的移动数据卡。");
    }

    private String cardTitle() {
        int slot = SubscriptionManager.getSlotIndex(subscription);
        return slot < 0 ? "当前数据卡" : "当前数据卡 · 卡 " + (slot + 1);
    }

    private void publish(String report) {
        RuntimeStatus.setCarrierReport(report);
        updateIndicator();
    }

    private void updateIndicator() {
        if (indicator == null) return;
        CarrierChannels.Badge badge = null;
        if (channels != null) {
            switch (indicatorStyle) {
                case 1: badge = channels.countBadge(); break;
                case 2: badge = channels.bandwidthBadge(); break;
                case 3: badge = channels.compactBadge(false); break;
                case 4: badge = channels.compactBadge(true); break;
                case 5: badge = channels.networkBadge(false); break;
                case 6: badge = channels.networkBadge(true); break;
                default: break;
            }
        }
        indicator.show(context, badge, accentEnabled);
    }

    private final class ActiveDataListener extends TelephonyCallback
            implements TelephonyCallback.ActiveDataSubscriptionIdListener {
        @Override public void onActiveDataSubscriptionIdChanged(int ignored) {
            if (SubscriptionManager.getActiveDataSubscriptionId() != subscription) selectSubscription();
        }
    }
}
