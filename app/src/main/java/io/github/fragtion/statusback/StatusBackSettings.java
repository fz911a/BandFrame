package io.github.fragtion.statusback;

import android.content.ContentResolver;
import android.provider.Settings;

/** Shared StatusBack preferences for the settings app and SystemUI. */
final class StatusBackSettings {
    static final String SLOTS_KEY = "statusback_restore_slots";
    static final String FACTORY_KEY = "statusback_factory_display";
    static final String CARRIER_ACCENT_KEY = "statusback_carrier_accent";
    static final String DEFAULT_SLOTS = "ims_volte,ims_volte2,bluetooth,bluetooth_connected";

    private StatusBackSettings() {}

    static boolean isFactoryDisplay(ContentResolver resolver) {
        return Settings.Secure.getInt(resolver, FACTORY_KEY, 0) != 0;
    }

    static boolean isCarrierAccentEnabled(ContentResolver resolver) {
        return Settings.Secure.getInt(resolver, CARRIER_ACCENT_KEY, 1) != 0;
    }

    static boolean setCarrierAccentEnabled(ContentResolver resolver, boolean enabled) {
        return Settings.Secure.putInt(resolver, CARRIER_ACCENT_KEY, enabled ? 1 : 0);
    }

    static String restoreSlots(ContentResolver resolver) {
        if (isFactoryDisplay(resolver)) return "";
        String slots = Settings.Secure.getString(resolver, SLOTS_KEY);
        return slots == null ? DEFAULT_SLOTS : slots;
    }

    static boolean restoreFactoryDisplay(ContentResolver resolver) {
        return Settings.Secure.putInt(resolver, FACTORY_KEY, 1);
    }

    static boolean save(ContentResolver resolver, String key, String value) {
        if (!isFactoryDisplay(resolver)) return Settings.Secure.putString(resolver, key, value);

        // Keep the factory override active until the old values and the new choice are committed.
        if (!Settings.Secure.putString(resolver, SLOTS_KEY, "")) return false;
        for (MobileStyle style : MobileStyle.values()) {
            if (!Settings.Secure.putInt(resolver, style.key, 0)) return false;
        }
        return Settings.Secure.putString(resolver, key, value)
            && Settings.Secure.putInt(resolver, FACTORY_KEY, 0);
    }
}
