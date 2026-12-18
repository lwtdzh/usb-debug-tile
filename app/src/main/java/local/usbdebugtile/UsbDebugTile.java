package local.usbdebugtile;

import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

public final class UsbDebugTile extends TileService {
    private boolean watching;
    private final ContentObserver usbObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };

    @Override public void onTileAdded() { refresh(); }

    @Override public void onStartListening() {
        super.onStartListening();
        if (!watching) {
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(DebugSettings.USB),
                    false, usbObserver);
            watching = true;
        }
        refresh();
    }

    @Override public void onStopListening() {
        stopWatching();
        super.onStopListening();
    }

    @Override public void onDestroy() {
        stopWatching();
        super.onDestroy();
    }

    private void stopWatching() {
        if (!watching) return;
        getContentResolver().unregisterContentObserver(usbObserver);
        watching = false;
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        String status;
        try {
            boolean enabled = DebugSettings.isOn(getContentResolver(), DebugSettings.USB);
            tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            status = enabled ? "On" : "Off";
        } catch (SecurityException e) {
            tile.setState(Tile.STATE_INACTIVE);
            status = "Status unavailable";
        }
        tile.setSubtitle(status);
        if (Build.VERSION.SDK_INT >= 30) tile.setStateDescription(status);
        tile.updateTile();
    }

    @Override public void onClick() {
        if (!DebugSettings.canWrite(this)) {
            message(getString(R.string.grant_needed));
            return;
        }
        if (isLocked()) unlockAndRun(this::toggle);
        else toggle();
    }

    private void toggle() {
        String error;
        try {
            error = DebugSettings.toggle(this);
        } catch (SecurityException e) {
            error = "Android didn’t allow the debugging settings to change.";
        }
        refresh();
        if (error != null) message(error);
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
