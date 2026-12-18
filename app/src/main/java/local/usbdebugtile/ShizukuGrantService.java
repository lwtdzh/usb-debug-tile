package local.usbdebugtile;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Loaded reflectively by Shizuku 13+ in a short-lived shell/root process, not by Android. */
public final class ShizukuGrantService extends Binder {
    static final String PACKAGE = "local.usbdebugtile";
    static final String PERMISSION = "android.permission.WRITE_SECURE_SETTINGS";
    static final String DESCRIPTOR = PACKAGE + ".ShizukuGrantService";
    static final int GRANT = IBinder.FIRST_CALL_TRANSACTION;
    static final int COMMAND_TIMEOUT = -1;
    private static final int COMMAND_FAILURE = -2;
    private static final int DESTROY = 16_777_115; // Shizuku's reserved UserService transaction
    private static final int PER_USER_RANGE = 100_000; // Android UserHandle layout, also used by Shizuku.

    private final int appUid;
    private java.lang.Process child;
    private boolean used;

    // Keep this public Context constructor if enabling R8. No default/insecure fallback.
    public ShizukuGrantService(Context context) {
        if (!PACKAGE.equals(context.getPackageName()) || (Process.myUid() != 0 && Process.myUid() != 2000)) {
            throw new SecurityException("Unexpected grant service identity");
        }
        appUid = context.getApplicationInfo().uid;
        attachInterface(null, DESCRIPTOR);
        // Fail-safe if the client vanishes before it can ask Shizuku to tear down this process.
        new Handler(Looper.getMainLooper()).postDelayed(this::destroy, 30_000);
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags);
        if (code == DESTROY && getCallingUid() == Process.myUid()) {
            data.enforceInterface(DESCRIPTOR);
            destroy();
            return true;
        }
        if (code != GRANT || reply == null || (flags & IBinder.FLAG_ONEWAY) != 0) return false;
        data.enforceInterface(DESCRIPTOR);
        if (getCallingUid() != appUid) throw new SecurityException("Unexpected grant caller");
        if (data.dataAvail() != 0) throw new SecurityException("The grant takes no arguments");

        // Derive the profile from the authenticated UID, never from a Parcel or the shell UID.
        int userId = appUid / PER_USER_RANGE;
        int result = grant(userId);
        reply.writeNoException();
        reply.writeInt(result);
        return true;
    }

    private int grant(int userId) {
        java.lang.Process process = null;
        try {
            synchronized (this) {
                if (used) return COMMAND_FAILURE;
                used = true;
                // Equivalent to `pm grant --user …`; invoke the underlying binary directly.
                // Neither an arbitrary command nor a shell is exposed by this Binder.
                File devNull = new File("/dev/null");
                process = new ProcessBuilder("/system/bin/cmd", "package", "grant", "--user",
                        Integer.toString(userId), PACKAGE, PERMISSION)
                        .redirectInput(devNull).redirectOutput(devNull).redirectError(devNull).start();
                child = process;
            }
            return process.waitFor(6, TimeUnit.SECONDS) ? process.exitValue() : COMMAND_TIMEOUT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return COMMAND_FAILURE;
        } catch (IOException | RuntimeException e) {
            Log.w("UsbTileShizuku", "Unable to run fixed grant", e);
            return COMMAND_FAILURE;
        } finally {
            synchronized (this) {
                if (process != null && process.isAlive()) process.destroyForcibly();
                if (child == process) child = null;
            }
        }
    }

    private synchronized void destroy() {
        if (child != null && child.isAlive()) child.destroyForcibly();
        System.exit(0);
    }
}
