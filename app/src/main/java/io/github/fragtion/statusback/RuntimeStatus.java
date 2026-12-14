package io.github.fragtion.statusback;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** Module-owned diagnostic state, with an on-demand response over Settings.Secure. */
final class RuntimeStatus {
    static final String FILE = "statusback_runtime";
    static final String REQUEST = "statusback_diagnostics_request";
    static final String RESPONSE = "statusback_diagnostics_response";
    static final String PING = "io.github.fragtion.statusback.DIAGNOSTICS_PING";
    static final String PONG = "io.github.fragtion.statusback.DIAGNOSTICS_PONG";
    static final String REQUEST_ID = "request_id";
    static final String PAYLOAD = "payload";
    static final String CARRIER_REPORT = "carrierReport";
    private static final String PID_LABEL = "SystemUI 主进程 PID";
    private static final String VERSION_LABEL = "已加载模块版本";
    private static final Map<String, String> VALUES = new LinkedHashMap<>();
    private static SharedPreferences preferences;
    private static boolean listening;
    private static boolean receiving;
    private static String carrierReport;

    private RuntimeStatus() {}

    static synchronized void start(Context context) {
        VALUES.put(PID_LABEL, Integer.toString(Process.myPid()));
        VALUES.put(VERSION_LABEL, BuildConfig.VERSION_NAME);
        listen(context.getContentResolver());
        listenForBroadcast(context);
        if (preferences != null) return;
        try {
            Context storage = Build.VERSION.SDK_INT >= 24
                ? context.createDeviceProtectedStorageContext() : context;
            SharedPreferences destination = storage.getSharedPreferences(FILE, Context.MODE_PRIVATE);
            SharedPreferences.Editor editor = destination.edit().clear();
            for (Map.Entry<String, String> entry : VALUES.entrySet()) {
                editor.putString(entry.getKey(), entry.getValue());
            }
            editor.apply();
            preferences = destination;
        } catch (RuntimeException e) {
            Log.w("StatusBack", "Could not save runtime diagnostics", e);
        }
    }

    static void registerReceiver(Context context, BroadcastReceiver receiver, String action) {
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, MainActivity.PERM, null, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter, MainActivity.PERM, null);
        }
    }

    private static void listenForBroadcast(Context context) {
        if (receiving) return;
        try {
            registerReceiver(context, new BroadcastReceiver() {
                @Override public void onReceive(Context sender, Intent intent) {
                    String request = intent.getStringExtra(REQUEST_ID);
                    if (request == null || request.length() != 36) return;
                    try {
                        JSONObject response = snapshot(sender.getContentResolver(), request, "受保护广播");
                        Intent pong = new Intent(PONG)
                            .setPackage(BuildConfig.APPLICATION_ID)
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                            .putExtra(PAYLOAD, response.toString());
                        sender.sendBroadcast(pong, MainActivity.PERM);
                    } catch (JSONException | RuntimeException e) {
                        Log.w("StatusBack", "Could not send the diagnostics broadcast", e);
                    }
                }
            }, PING);
            receiving = true;
            mark("诊断广播通道", "已监听");
        } catch (RuntimeException e) {
            Log.w("StatusBack", "Could not start the diagnostics broadcast receiver", e);
        }
    }

    private static void listen(ContentResolver resolver) {
        if (listening) return;
        try {
            resolver.registerContentObserver(Settings.Secure.getUriFor(REQUEST), false,
                new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override public void onChange(boolean selfChange) {
                        reply(resolver);
                    }
                });
            listening = true;
            mark("应用内诊断通道", "已监听");
        } catch (RuntimeException e) {
            Log.w("StatusBack", "Could not start the diagnostics channel", e);
        }
    }

    private static void reply(ContentResolver resolver) {
        try {
            String request = Settings.Secure.getString(resolver, REQUEST);
            if (request == null || request.length() != 36) return;
            JSONObject response = snapshot(resolver, request, "系统设置");
            if (!Settings.Secure.putString(resolver, RESPONSE, response.toString())) {
                Log.w("StatusBack", "Settings provider did not save the diagnostics response");
            }
        } catch (RuntimeException | JSONException e) {
            Log.w("StatusBack", "Could not reply to the in-app diagnostics request", e);
        }
    }

    private static synchronized JSONObject snapshot(ContentResolver resolver, String request, String channel)
            throws JSONException {
        return new JSONObject()
            .put("request", request)
            .put("boot", Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1))
            .put("channel", channel)
            .put(CARRIER_REPORT, carrierReport)
            .put("rows", new JSONObject(VALUES));
    }

    static synchronized void setCarrierReport(String value) {
        carrierReport = value;
    }

    static synchronized void mark(String key, String value) {
        if (value.equals(VALUES.put(key, value))) return;
        if (preferences != null) {
            try {
                preferences.edit().putString(key, value).apply();
            } catch (RuntimeException e) {
                Log.w("StatusBack", "Could not update runtime diagnostics", e);
            }
        }
    }
}
