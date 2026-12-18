# USB Debugging Tile

An Android 10+ app that adds a **USB debugging** Quick Settings tile. The tile highlights only when **USB debugging** is enabled, regardless of the Developer Options master switch. Tapping it on enables Developer Options first if needed; tapping it off disables USB debugging first and then Developer Options. The device must be unlocked to toggle.

## Install and set up

1. [Build the APK](#build), install `dist/usb-debug-tile.apk`, and open **USB Debugging Tile** from the launcher.
2. Choose **one** way to grant the app `WRITE_SECURE_SETTINGS`:
   - **Grant with root:** approve the request in the phone’s root manager. Root is only used for the grant. You can remove the app’s root authorization afterward without affecting the tile.
   - **Grant with Shizuku:** start the Shizuku service (version 13 or later), then tap the button and approve the request. Shizuku can be stopped afterward.
   - **Manual ADB:** enable USB debugging temporarily, authorize the computer, then run the command displayed in the app. For the primary Android user:

     ```bash
     adb shell pm grant --user 0 local.usbdebugtile android.permission.WRITE_SECURE_SETTINGS
     ```

3. Tap **Add to Quick Settings**. If the phone doesn’t show the add prompt, open **Control Center → Edit** and look for **USB debugging** with the USB trident icon.

Without the grant, tapping the tile shows a reminder and changes nothing. Android normally keeps the grant through reboots. USB debugging still uses Android’s normal computer authorization prompts. Turning it off disconnects any USB ADB session; the phone tile can turn it back on without a computer. The app does not enable wireless debugging.

To remove it, uninstall **USB Debugging Tile**. Android will remove its tile and revoke its permission. Uninstalling does not change the last state of the USB debugging and Developer Options switches.

## Build

From this directory, run `bash build.sh`. The output is `dist/usb-debug-tile.apk`. See the [build notes](build-tools/README.md) for the required Android SDK tools, local debug signing, and pinned Shizuku dependencies.
