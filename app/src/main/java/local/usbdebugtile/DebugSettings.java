package local.usbdebugtile;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.UserManager;
import android.provider.Settings;

final class DebugSettings {
    static final String GRANT = android.Manifest.permission.WRITE_SECURE_SETTINGS;
    static final String USB = Settings.Global.ADB_ENABLED;
    static final String DEV = Settings.Global.DEVELOPMENT_SETTINGS_ENABLED;

    static boolean canWrite(Context context) {
        return context.checkSelfPermission(GRANT) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean isOn(ContentResolver resolver, String key) {
        return Settings.Global.getInt(resolver, key, 0) != 0;
    }

    static String toggle(Context context) {
        if (!canWrite(context)) return context.getString(R.string.grant_needed);
        ContentResolver resolver = context.getContentResolver();
        boolean usb = isOn(resolver, USB);
        boolean dev = isOn(resolver, DEV);
        if (usb) {
            if (!write(resolver, USB, false)) return "Android didn’t turn off USB debugging.";
            if (dev && !write(resolver, DEV, false)) {
                return "USB debugging is off, but Android didn’t turn off Developer Options.";
            }
            return null;
        }
        UserManager users = context.getSystemService(UserManager.class);
        if (users != null && users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)) {
            return "Your device policy doesn’t allow USB debugging.";
        }
        if (!dev && !write(resolver, DEV, true)) return "Android didn’t turn on Developer Options.";
        if (!write(resolver, USB, true)) {
            if (!dev && !write(resolver, DEV, false)) {
                return "USB debugging is still off. Developer Options couldn’t be turned back off.";
            }
            return "Android didn’t turn on USB debugging.";
        }
        return null;
    }

    private static boolean write(ContentResolver resolver, String key, boolean enabled) {
        try {
            return Settings.Global.putInt(resolver, key, enabled ? 1 : 0)
                    && isOn(resolver, key) == enabled;
        } catch (SecurityException e) {
            return false;
        }
    }

    static String grantCommand(Context context) {
        // Android's per-user UID layout reserves 100,000 IDs for each Android user.
        int user = android.os.Process.myUid() / 100000;
        return "pm grant --user " + user + " " + context.getPackageName() + " " + GRANT;
    }

    private DebugSettings() {}
}
