package local.usbdebugtile;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

/** One-shot, opt-in grant. The tile never calls this class to read or write settings. */
final class ShizukuGrant {
    private static final String TAG = "UsbTileShizuku";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger NEXT_REQUEST = new AtomicInteger();
    // Binder IPC is synchronous and Android does not let us interrupt a hung transaction.
    // Bound the number of worker threads even if a system service stops replying.
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            0, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            work -> new Thread(work, "usb-tile-shizuku"));

    private static final String NO_SERVICE = "Shizuku isn’t running. Open Shizuku, start its service, and try again.";
    private static final String DENIED = "Shizuku access was denied. Allow this app in Shizuku’s authorized apps and try again.";
    private static final String SUCCESS = "Permission granted. You can stop Shizuku now.";
    private static final String TIMEOUT = "The Shizuku request timed out. Make sure Shizuku is running and try again.";

    private final Context app;
    private Consumer<String> report;
    private Attempt active;
    private boolean closed;

    ShizukuGrant(Activity context, Consumer<String> report) {
        app = context.getApplicationContext();
        this.report = Objects.requireNonNull(report);
    }

    /** Repeated taps while a request is pending do not initiate another request. */
    void request() {
        onMain(() -> {
            if (closed || active != null) return;
            active = new Attempt(app, message -> {
                active = null;
                report.accept(message);
            });
            active.start();
        });
    }

    void close() {
        onMain(() -> {
            closed = true;
            try {
                if (active != null) active.finish("Shizuku request canceled.", true);
            } finally {
                report = null;
            }
        });
    }

    private static void onMain(Runnable work) {
        if (Looper.myLooper() == Looper.getMainLooper()) work.run();
        else MAIN.post(work);
    }

    private static final class Attempt {
        private final Context app;
        private final int requestCode = NEXT_REQUEST.incrementAndGet();
        private final CountDownLatch binderReady = new CountDownLatch(1);
        private final CountDownLatch permissionReady = new CountDownLatch(1);
        private final IncomingService incoming = new IncomingService();
        private final Shizuku.OnBinderReceivedListener onBinder = binderReady::countDown;
        private final Shizuku.OnBinderDeadListener onDeath = () -> finish(NO_SERVICE, true);
        private final Shizuku.OnRequestPermissionResultListener onPermission = this::onPermissionResult;
        private final Runnable deadline = () -> finish(TIMEOUT, true);

        // Only read/written on main. Clearing completion also releases the Activity callback.
        private Consumer<String> completion;
        private FutureTask<Void> work;
        private boolean permissionGranted; // published to the worker by the latch
        private Shizuku.UserServiceArgs serviceArgs; // worker only

        Attempt(Context app, Consumer<String> completion) {
            this.app = app;
            this.completion = completion;
        }

        void start() {
            MAIN.postDelayed(deadline, 65_000);
            work = new FutureTask<>(() -> {
                run();
                return null;
            });
            try {
                WORKERS.execute(work);
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot schedule Shizuku grant", e);
                MAIN.post(() -> finish("A previous Shizuku request is still running. Try again shortly.", true));
            }
        }

        void finish(String message, boolean cancel) {
            Consumer<String> callback = completion;
            if (callback == null) return;
            completion = null;
            MAIN.removeCallbacks(deadline);
            if (cancel && work != null) work.cancel(true);
            callback.accept(message);
        }

        private void onPermissionResult(int code, int grantResult) {
            if (code != requestCode || permissionReady.getCount() == 0) return;
            permissionGranted = grantResult == PackageManager.PERMISSION_GRANTED;
            permissionReady.countDown();
        }

        private void run() {
            try {
                String message = performGrant();
                MAIN.post(() -> finish(message, false));
            } catch (InterruptedException e) {
                // The timeout, close, or binder-death callback has already reported this.
            } catch (SecurityException e) {
                Log.w(TAG, "Shizuku rejected the grant request", e);
                MAIN.post(() -> finish("Shizuku or Android denied the request. Check Shizuku’s authorized apps or use ADB.", false));
            } catch (RemoteException | RuntimeException | LinkageError e) {
                Log.w(TAG, "Shizuku grant failed", e);
                MAIN.post(() -> finish("Couldn’t grant permission through Shizuku. Restart Shizuku or use ADB.", false));
            } finally {
                cleanup();
            }
        }

        private String performGrant() throws InterruptedException, RemoteException {
            if (!ShizukuGrantService.PACKAGE.equals(app.getPackageName())) {
                return "This build doesn’t support Shizuku permission grants.";
            }
            if (hasSecureSettings()) return "Permission was already granted.";

            Shizuku.addBinderDeadListener(onDeath, MAIN);
            Shizuku.addBinderReceivedListenerSticky(onBinder, MAIN);
            binderReady.await(3, TimeUnit.SECONDS);
            if (!Shizuku.pingBinder()) return NO_SERVICE;
            // Version 13 added the package Context needed to authenticate the Binder caller.
            if (Shizuku.isPreV11() || Shizuku.getVersion() < 13) return "Update Shizuku to version 13 or newer.";

            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                if (Shizuku.shouldShowRequestPermissionRationale()) return DENIED;
                Shizuku.addRequestPermissionResultListener(onPermission, MAIN);
                checkCancelled();
                Shizuku.requestPermission(requestCode);
                if (!permissionReady.await(42, TimeUnit.SECONDS)) {
                    return "Shizuku approval timed out. Try again and tap Allow in the Shizuku prompt.";
                }
                if (!permissionGranted) return DENIED;
            }

            checkCancelled();
            // A distinct tag isolates late cleanup from retries and from other Android users.
            serviceArgs = new Shizuku.UserServiceArgs(new ComponentName(app, ShizukuGrantService.class))
                    .daemon(false).processNameSuffix("settings_grant")
                    .tag("settings-grant-" + UUID.randomUUID()).version(1);
            Shizuku.bindUserService(serviceArgs, incoming);
            boolean connected = incoming.ready.await(12, TimeUnit.SECONDS);
            IBinder binder = incoming.binder;
            if (!connected || binder == null) {
                return "Couldn’t start the Shizuku grant service. Make sure Shizuku is running, or use ADB.";
            }

            checkCancelled();
            int result = grant(binder);
            // Package Manager's observable state, not command exit status, is authoritative.
            if (hasSecureSettings()) return SUCCESS;
            if (result == ShizukuGrantService.COMMAND_TIMEOUT) return "Android took too long to grant permission. Try again or use ADB.";
            return "Android didn’t grant WRITE_SECURE_SETTINGS through Shizuku. Try root or ADB.";
        }

        private boolean hasSecureSettings() {
            return app.checkSelfPermission(ShizukuGrantService.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        }

        private static void checkCancelled() throws InterruptedException {
            if (Thread.interrupted()) throw new InterruptedException();
        }

        private static int grant(IBinder binder) throws RemoteException {
            Parcel data = Parcel.obtain();
            Parcel response = Parcel.obtain();
            try {
                data.writeInterfaceToken(ShizukuGrantService.DESCRIPTOR);
                if (!binder.transact(ShizukuGrantService.GRANT, data, response, 0)) {
                    throw new RemoteException("Grant transaction not handled");
                }
                response.readException();
                return response.readInt();
            } finally {
                response.recycle();
                data.recycle();
            }
        }

        private void cleanup() {
            try {
                Shizuku.removeRequestPermissionResultListener(onPermission);
                Shizuku.removeBinderDeadListener(onDeath);
                Shizuku.removeBinderReceivedListener(onBinder);
            } catch (RuntimeException | LinkageError e) {
                Log.w(TAG, "Cannot remove Shizuku listeners", e);
            }
            if (serviceArgs == null) return;
            try {
                Shizuku.unbindUserService(serviceArgs, incoming, true);
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot stop Shizuku UserService", e);
            }
            try {
                // API 13.1.5 uses remove=false to clear callbacks held in its local cache.
                Shizuku.unbindUserService(serviceArgs, incoming, false);
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot detach Shizuku UserService connection", e);
            }
        }
    }

    // No Activity, Attempt or report reference: an unreachable server cannot retain the UI.
    private static final class IncomingService implements ServiceConnection {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile IBinder binder;

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            binder = service;
            ready.countDown();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            binder = null;
            ready.countDown();
        }
    }
}
