package io.github.fragtion.statusback;

import android.app.ActivityManager;
import android.app.Application;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.SubscriptionManager;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;

/** Owns a background diagnostic session only while its status-bar badge is enabled. */
final class ServiceModeBackground implements ServiceConnection {
    static final String SEC_PHONE = "com.sec.phone";
    static final String START_MODE = BuildConfig.APPLICATION_ID + ".START_CARRIER_MONITOR";
    private static final String RESUME_MODE = BuildConfig.APPLICATION_ID + ".RESUME_CARRIER_MONITOR";
    private static final String SCREEN_CLIENT = "screenClient";
    private static final String SCREEN_PAUSED_AT = "screenPausedAt";
    private static final ComponentName SERVICE = new ComponentName(SEC_PHONE, SEC_PHONE + ".SecPhoneService");
    private static final int QUERY_DONE = 1008;
    private static final int CLOSE_DONE = 1009;
    // Stock 0011 requests. Selector 4 can open a stack-selection menu on dual-SIM phones.
    private static final byte[] OPEN_SCREEN = {1, 1, 0, 8, 4, 4, 0, 0};
    private static final byte[] READ_SCREEN = {1, 1, 0, 8, 4, 0, 0, 1};
    private static final byte[] CLOSE_SCREEN = {1, 2, 0, 6, 4, 4};
    private static final byte[] READ_SELECTED_SCREEN = {1, 3, 0, 7, 4, 0, 1};
    private static final long POLL_MS = 1500;
    private static final long AFTER_SELECTION_MS = 200;
    private static final long RETRY_MS = 5000;
    private static final long CLOSE_GRACE_MS = 750;
    private static final long HANDOFF_DELAY_MS = 2000;
    private static final long STOCK_VISIBILITY_CHECK_MS = 2500;
    private static final long HOST_RECOVERY_INTERVAL_MS = 30000;
    private static ServiceModeBackground instance;
    private static boolean vendorHookInstalled;

    private final Context context;
    private final PowerManager power;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::onReply));
    private final Runnable tick = this::tick;
    private final Runnable timeout = this::onTimeout;
    private final Runnable release = this::release;
    private IBinder manualClient;
    private IBinder.DeathRecipient manualClientDeath;
    private IBinder closedClient;
    private long manualOpenedAt;
    private boolean stockHiddenOnPreviousCheck;
    private long resumeAfter;
    private Messenger service;
    private boolean bound;
    private boolean session;
    private boolean selectedStack;
    private boolean selectingStack;
    private boolean selectionAccepted;
    private boolean closing;
    private boolean waiting;
    private int requestNumber;
    private int emptyReads;
    private int unreadableSelectedPages;
    private boolean useBasicRefresh;
    private int subscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private String stage = "";
    private String lastPageReport = "";
    private String lastCarrierReport = "";
    private volatile String lastStockRequest = "";
    private volatile String lastStockReply = "";
    private String lastBackgroundRequest = "";
    private long lastHostRecovery = -HOST_RECOVERY_INTERVAL_MS;
    private Service startedService;
    private int startedId;

    private ServiceModeBackground(Context context) {
        this.context = context;
        power = context.getSystemService(PowerManager.class);
    }

    static void resumeAfterScreen(Context context, IBinder client, long pausedAt) {
        if (MobileStyle.DATA_RADIO.read(context.getContentResolver()) == 0) return;
        Bundle extras = new Bundle();
        extras.putBinder(SCREEN_CLIENT, client);
        extras.putLong(SCREEN_PAUSED_AT, pausedAt);
        try {
            context.startService(new Intent().setComponent(SERVICE)
                .putExtra("MODE", RESUME_MODE).putExtras(extras));
        } catch (RuntimeException e) {
            Log.w(StatusBackModule.TAG, "ServiceMode 退出时无法通知后台采集", e);
        }
    }

    static void install(StatusBackModule module) throws NoSuchMethodException {
        Method attach = Application.class.getDeclaredMethod("attach", Context.class);
        module.hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            startFromContext((Context) chain.getArg(0));
            return result;
        });
    }

    private static void startFromContext(Context context) {
        if (instance != null || !SEC_PHONE.equals(context.getPackageName())) return;
        Context app = context.getApplicationContext();
        instance = new ServiceModeBackground(app == null ? context : app);
        instance.start();
    }

    static synchronized void observeVendorSessions(StatusBackModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        if (vendorHookInstalled) return;
        Class<?> vendor = loader.loadClass(SERVICE.getClassName());
        Method invoke = vendor.getDeclaredMethod("invokeOemRilRequestRaw", Message.class);
        module.hook(invoke).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            if (instance != null) instance.observeExternalRequest((Message) chain.getArg(0));
            return chain.proceed();
        });
        module.hook(vendor.getDeclaredMethod("onCreate"))
            .setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                startFromContext((Context) chain.getThisObject());
                return result;
            });
        module.hook(vendor.getDeclaredMethod("onStartCommand", Intent.class, int.class, int.class))
            .setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                Intent intent = (Intent) chain.getArg(0);
                if (instance != null && instance.onStart(
                        (Service) chain.getThisObject(), (Integer) chain.getArg(2), intent)) {
                    return Service.START_STICKY;
                }
                return result;
            });
        module.hook(vendor.getDeclaredMethod("onDestroy"))
            .setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (instance != null) instance.onHostDestroyed((Service) chain.getThisObject());
                return result;
            });
        vendorHookInstalled = true;
        module.hook(vendor.getDeclaredMethod("responseRaw", Parcel.class, Message.class))
            .setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                if (instance != null) instance.traceStockReply((Message) chain.getArg(1));
                return result;
            });
    }

    private boolean onStart(Service host, int startId, Intent intent) {
        String mode = intent == null ? START_MODE : intent.getStringExtra("MODE");
        if (!START_MODE.equals(mode) && !RESUME_MODE.equals(mode)) return false;
        startedService = host;
        startedId = startId;
        if (RESUME_MODE.equals(mode)) {
            Bundle extras = intent.getExtras();
            IBinder client = extras.getBinder(SCREEN_CLIENT);
            if (client != null && extras.getLong(SCREEN_PAUSED_AT) >= manualOpenedAt) {
                finishExternalSession(client);
            }
        } else {
            stage("已收到 StatusBack 的后台启动请求");
            if (!waiting && !main.hasCallbacks(tick)) schedule(0);
        }
        return carrierEnabled();
    }

    private void onHostDestroyed(Service host) {
        if (host != startedService) return;
        startedService = null;
        if (!carrierEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastHostRecovery < HOST_RECOVERY_INTERVAL_MS) return;
        lastHostRecovery = now;
        stage("三星电话服务已结束，准备恢复后台采集");
        main.postDelayed(() -> {
            if (startedService != null || !carrierEnabled()) return;
            try {
                context.startService(new Intent().setComponent(SERVICE).putExtra("MODE", START_MODE));
            } catch (RuntimeException e) {
                Log.w(StatusBackModule.TAG, "三星电话服务自动恢复失败", e);
            }
        }, 500);
    }

    private void observeExternalRequest(Message message) {
        if (message.replyTo == null || replies.getBinder().equals(message.replyTo.getBinder())) return;
        Bundle bundle = message.peekData();
        byte[] request = bundle == null ? null : bundle.getByteArray("request");
        String diagnostic = describeRequest(message.what, request);
        if (diagnostic != null && !diagnostic.equals(lastStockRequest)) {
            lastStockRequest = diagnostic;
            Log.i(StatusBackModule.TAG, "ServiceMode 原厂请求 · " + diagnostic);
        }
        if (request == null || request.length < 6 || request[0] != 1 || request[2] != 0) return;
        boolean open = (request[1] == 1 && request.length == 8 && request[3] == 8)
            || (request[1] == 3 && diagnostic != null);
        boolean close = request[1] == 2 && request.length == 6 && request[3] == 6;
        if (!open && !close) return;
        IBinder client = message.replyTo.getBinder();
        boolean initialQuery = open && request[1] == 1 && request[5] != 0;
        if (Looper.myLooper() == main.getLooper()) setExternalSession(open, initialQuery, client);
        else main.post(() -> setExternalSession(open, initialQuery, client));
    }

    private void traceStockReply(Message message) {
        if (message.replyTo == null || replies.getBinder().equals(message.replyTo.getBinder())) return;
        Bundle data = message.peekData();
        if (data == null) return;
        String request = describeRequest(message.what, data.getByteArray("request"));
        if (request == null || message.what != QUERY_DONE) return;
        byte[] frame = data.getByteArray("response");
        String screen = ServiceModeSample.decodeScreen(frame);
        int active = SubscriptionManager.getActiveDataSubscriptionId();
        ServiceModeSample sample = carrierEnabled()
            ? ServiceModeSample.parseObservedScreen(screen, SubscriptionManager.getSlotIndex(active)) : null;
        if (sample != null) ServiceModeHook.publish(context, sample, true);
        String description = request + "，" + ServiceModeSample.screenHint(screen)
            + (sample == null ? "" : "，" + sample.carrierCounts() + "，" + ServiceModeSample.secondaryFieldHints(screen));
        if (description.equals(lastStockReply)) return;
        lastStockReply = description;
        Log.i(StatusBackModule.TAG, "ServiceMode 原厂回复 · " + description);
    }

    private static String describeRequest(int event, byte[] request) {
        if (request == null || request.length < 6 || request[0] != 1 || request[2] != 0
                || request[3] != request.length || request[4] < 0 || request[4] > 4) return null;
        String operation;
        if (event == QUERY_DONE && request.length == 8 && request[1] == 1
                && request[6] == 0 && request[5] == 4 && request[7] == 0) {
            operation = "打开基本信息";
        } else if (event == QUERY_DONE && request.length == 8 && request[1] == 1
                && request[5] == 0 && request[6] == 0 && request[7] == 1) {
            operation = "基本刷新";
        } else if (event == QUERY_DONE && request.length == 7 && request[1] == 3
                && request[6] == 0 && (request[5] == '1' || request[5] == '2')) {
            operation = "点击选项 " + (char) request[5];
        } else if (event == QUERY_DONE && request.length == 7 && request[1] == 3
                && request[5] == 0 && request[6] == 1) {
            operation = "选卡后刷新";
        } else if (event == CLOSE_DONE && request.length == 6 && request[1] == 2
                && request[5] == 4) {
            operation = "结束基本信息";
        } else {
            return null;
        }
        return operation + "，选择器 " + request[4];
    }

    private void setExternalSession(boolean open, boolean initialQuery, IBinder client) {
        if (open) {
            if (initialQuery) {
                manualOpenedAt = SystemClock.elapsedRealtimeNanos();
                stockHiddenOnPreviousCheck = false;
            }
            if (client.equals(manualClient)) return;
            // A late refresh from the paused Activity must not retake the session.
            if (!initialQuery && client.equals(closedClient)) return;
            detachManualClient();
            IBinder.DeathRecipient death = () -> main.post(() -> finishExternalSession(client));
            try {
                client.linkToDeath(death, 0);
            } catch (RemoteException ignored) {
                finishExternalSession(client);
                return;
            }
            manualClient = client;
            manualClientDeath = death;
            stockHiddenOnPreviousCheck = false;
            stage("后台暂停：原厂 ServiceMode 正在查询");
            // The original app now owns the modem session, so leave its close operation to it.
            session = false;
            stop();
            if (carrierEnabled() && (power == null || power.isInteractive())) schedule(STOCK_VISIBILITY_CHECK_MS);
        } else if (client.equals(manualClient)) {
            finishExternalSession(client);
        }
    }

    private void finishExternalSession(IBinder client) {
        finishExternalSession(client, "已收到原厂 ServiceMode 退出信号，准备恢复后台采集");
    }

    private void finishExternalSession(IBinder client, String reason) {
        if (manualClient != null && !client.equals(manualClient)) return;
        if (manualClient != null || !client.equals(closedClient)) {
            detachManualClient();
            closedClient = client;
            resumeAfter = SystemClock.uptimeMillis() + HANDOFF_DELAY_MS;
        }
        stage(reason);
        schedule(Math.max(0, resumeAfter - SystemClock.uptimeMillis()));
    }

    private void detachManualClient() {
        if (manualClient != null) {
            try {
                manualClient.unlinkToDeath(manualClientDeath, 0);
            } catch (java.util.NoSuchElementException ignored) {
                // Binder may already have removed a dead client.
            }
        }
        manualClient = null;
        manualClientDeath = null;
        stockHiddenOnPreviousCheck = false;
    }

    private void start() {
        ContentObserver settings = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) {
                schedule(0);
            }
        };
        context.getContentResolver().registerContentObserver(
            Settings.Secure.getUriFor(MobileStyle.DATA_RADIO.key), false, settings);
        context.getContentResolver().registerContentObserver(
            Settings.Secure.getUriFor(StatusBackSettings.FACTORY_KEY), false, settings);
        IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_ON);
        screen.addAction(Intent.ACTION_SCREEN_OFF);
        context.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context receiver, Intent intent) {
                schedule(0);
            }
        }, screen, null, main, Context.RECEIVER_NOT_EXPORTED);
        stage("后台采集已初始化");
        schedule(1000);
    }

    private void stage(String value) {
        if (value.equals(stage)) return;
        stage = value;
        Log.i(StatusBackModule.TAG, value);
    }

    private boolean enabled() {
        return manualClient == null && (power == null || power.isInteractive()) && carrierEnabled();
    }

    private boolean carrierEnabled() {
        return MobileStyle.DATA_RADIO.read(context.getContentResolver()) != 0;
    }

    private void schedule(long delay) {
        main.removeCallbacks(tick);
        main.postDelayed(tick, delay);
    }

    private void tick() {
        if (manualClient != null && carrierEnabled() && (power == null || power.isInteractive())) {
            boolean stockHidden = vendorScreenClosed();
            if (stockHidden && stockHiddenOnPreviousCheck) {
                finishExternalSession(manualClient, "已连续确认原厂页面离开，恢复后台采集");
            } else {
                stockHiddenOnPreviousCheck = stockHidden;
                schedule(STOCK_VISIBILITY_CHECK_MS);
            }
            return;
        }
        if (!enabled()) {
            stage(manualClient != null ? "后台暂停：原厂 ServiceMode 正在打开"
                : "后台暂停：已熄屏或载波徽标已关闭");
            stop();
            if (startedService != null && !carrierEnabled()) {
                startedService.stopSelfResult(startedId);
                startedService = null;
            }
            return;
        }
        long remaining = resumeAfter - SystemClock.uptimeMillis();
        if (remaining > 0) {
            schedule(remaining);
            return;
        }
        if (closing) {
            schedule(CLOSE_GRACE_MS);
            return;
        }
        int active = SubscriptionManager.getActiveDataSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(active)) {
            stage("正在等待有效的移动数据卡");
            stop();
            schedule(RETRY_MS);
            return;
        }
        if (session && active != subscription) {
            stop();
            schedule(2000);
            return;
        }
        subscription = active;
        if (!bound) {
            stage("正在连接三星 SecPhoneService");
            try {
                bound = context.bindService(new Intent().setComponent(SERVICE), this, Context.BIND_AUTO_CREATE);
            } catch (RuntimeException e) {
                Log.w(StatusBackModule.TAG, "Could not bind Samsung's diagnostic service", e);
            }
            if (!bound) {
                stage("三星诊断服务绑定失败，等待重试");
                schedule(RETRY_MS);
            }
            else main.postDelayed(timeout, RETRY_MS);
        } else if (service != null && !waiting) {
            byte[] request;
            if (!session) {
                stage("正在启动三星诊断会话");
                request = OPEN_SCREEN;
            } else {
                request = selectedStack && !useBasicRefresh ? READ_SELECTED_SCREEN : READ_SCREEN;
            }
            sendQuery(request);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean vendorScreenClosed() {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return false;
        try {
            for (ActivityManager.RunningTaskInfo task : manager.getRunningTasks(32)) {
                if (task.isVisible() && (vendorComponent(task.topActivity) || vendorComponent(task.baseActivity))) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException e) {
            stage("无法确认原厂 ServiceMode 是否离开，等待退出信号");
            return false;
        }
    }

    private static boolean vendorComponent(ComponentName component) {
        return component != null && ServiceModeHook.PACKAGE.equals(component.getPackageName());
    }

    private void sendQuery(byte[] request) {
        session = send(QUERY_DONE, request);
        waiting = session;
        if (waiting) main.postDelayed(timeout, RETRY_MS);
        else {
            release();
            schedule(RETRY_MS);
        }
    }

    private boolean send(int operation, byte[] request) {
        if (service == null) return false;
        Message message = Message.obtain(null, operation);
        message.arg1 = ++requestNumber;
        message.replyTo = replies;
        Bundle data = new Bundle();
        data.putByteArray("request", request);
        message.setData(data);
        try {
            service.send(message);
            String diagnostic = describeRequest(operation, request);
            if (diagnostic != null && !diagnostic.equals(lastBackgroundRequest)) {
                lastBackgroundRequest = diagnostic;
                Log.i(StatusBackModule.TAG, "ServiceMode 后台请求 · " + diagnostic);
            }
            return true;
        } catch (RemoteException e) {
            Log.w(StatusBackModule.TAG, "Samsung diagnostic connection ended", e);
            return false;
        }
    }

    private boolean onReply(Message message) {
        if (!waiting || message.what != QUERY_DONE || message.arg1 != requestNumber || closing) return true;
        waiting = false;
        boolean selectionReply = selectingStack;
        selectingStack = false;
        main.removeCallbacks(timeout);
        if (!enabled() || SubscriptionManager.getActiveDataSubscriptionId() != subscription) {
            schedule(0);
            return true;
        }
        Bundle data = message.peekData();
        if (data != null && data.getInt("error") == 0) {
            byte[] frame = data.getByteArray("response");
            if (frame != null && frame.length > 0) {
                emptyReads = 0;
                String screen = ServiceModeSample.decodeScreen(frame);
                int slot = SubscriptionManager.getSlotIndex(subscription);
                char menuKey = ServiceModeSample.menuKeyForSlot(screen, slot);
                if (selectionReply) selectionAccepted = menuKey == 0 && !screen.trim().isEmpty();
                StringBuilder failure = new StringBuilder();
                int queriedSlot = selectionAccepted && !selectionReply ? slot : -1;
                ServiceModeSample sample = menuKey == 0
                    ? ServiceModeSample.parseScreen(screen, queriedSlot, failure) : null;
                String page = "目标卡 " + (slot >= 0 ? slot + 1 : "未知") + "，"
                    + (menuKey != 0 ? "选卡菜单" : sample == null ? "未识别" : "载波详情");
                String pageShape = page + frame.length + (useBasicRefresh ? " · 基本刷新" : "")
                    + (menuKey == 0 ? failure : "");
                if (!pageShape.equals(lastPageReport)) {
                    lastPageReport = pageShape;
                    Log.i(StatusBackModule.TAG, "ServiceMode 页面诊断 · " + page + "，回复 "
                        + frame.length + " 字节，" + ServiceModeSample.screenHint(screen));
                    if (sample == null && menuKey == 0) {
                        Log.i(StatusBackModule.TAG, "ServiceMode 解析结果 · " + failure + "，"
                            + ServiceModeSample.carrierFieldHints(screen));
                        String notice = ServiceModeSample.singleLineNotice(screen);
                        if (!notice.isEmpty()) {
                            Log.i(StatusBackModule.TAG, "ServiceMode 单行提示 · " + notice);
                        }
                    }
                }
                if (menuKey != 0) {
                    if (!selectedStack) {
                        selectedStack = true;
                        selectingStack = true;
                        stage("已识别选卡菜单，正在进入数据卡 " + (slot + 1) + " 的详情页");
                        sendQuery(new byte[] {1, 3, 0, 7, 4, (byte) menuKey, 0});
                        return true;
                    }
                    stage("仍停留在三星选卡菜单，正在等详情页");
                } else if (sample == null) {
                    stage("三星已返回数据，未识别到当前数据卡的载波字段");
                } else if (ServiceModeHook.publish(context, sample, true)) {
                    stage("后台采集成功，已发送载波数据 · " + sample.carrierCounts());
                    String report = sample.carrierCounts() + (sample.standaloneNr ? "，SA" : "")
                        + "，" + ServiceModeSample.secondaryFieldHints(screen);
                    if (!report.equals(lastCarrierReport)) {
                        lastCarrierReport = report;
                        Log.i(StatusBackModule.TAG, "ServiceMode 聚合诊断 · " + report);
                    }
                } else {
                    stage("已解析载波，但卡槽校验或数据发送失败");
                }
                if (sample != null) unreadableSelectedPages = 0;
                else if (selectedStack && ++unreadableSelectedPages == 3) {
                    useBasicRefresh = true;
                    stage("选卡后尚无载波详情，改用三星基本刷新继续读取");
                }
                schedule(selectionReply ? AFTER_SELECTION_MS : POLL_MS);
                return true;
            }
        }
        stage(data == null ? "三星返回空回复" : "三星返回空数据或错误码 " + data.getInt("error"));
        if (++emptyReads < 3) schedule(POLL_MS);
        else onTimeout();
        return true;
    }

    private void onTimeout() {
        stage("三星诊断请求超时，等待重试");
        stop();
        if (enabled()) schedule(RETRY_MS);
    }

    private void stop() {
        main.removeCallbacks(tick);
        main.removeCallbacks(timeout);
        waiting = false;
        if (closing) return;
        if (session && send(CLOSE_DONE, CLOSE_SCREEN)) {
            session = false;
            closing = true;
            main.postDelayed(release, CLOSE_GRACE_MS);
            return;
        }
        release();
    }

    private void release() {
        main.removeCallbacks(release);
        main.removeCallbacks(timeout);
        closing = false;
        waiting = false;
        session = false;
        selectedStack = false;
        selectingStack = false;
        selectionAccepted = false;
        unreadableSelectedPages = 0;
        useBasicRefresh = false;
        lastPageReport = "";
        lastCarrierReport = "";
        lastBackgroundRequest = "";
        service = null;
        emptyReads = 0;
        if (bound) {
            bound = false;
            try {
                context.unbindService(this);
            } catch (IllegalArgumentException e) {
                Log.w(StatusBackModule.TAG, "Samsung diagnostic service was already disconnected", e);
            }
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!bound || closing) return;
        main.removeCallbacks(timeout);
        service = new Messenger(binder);
        stage("已连接三星 SecPhoneService");
        schedule(500);
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        release();
        if (enabled()) schedule(RETRY_MS);
    }

    @Override public void onBindingDied(ComponentName name) {
        onServiceDisconnected(name);
    }

    @Override public void onNullBinding(ComponentName name) {
        onServiceDisconnected(name);
    }
}
