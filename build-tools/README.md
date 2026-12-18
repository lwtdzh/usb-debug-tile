# APK build

Run `bash build.sh` from the project root, or call the script by path from any directory. It does not install the APK or connect to a device.

- Requires Android SDK Platform 36, Build Tools 36.0.0, JDK 17 or 21, and `curl`, `zip`, `unzip`, and `shasum`. The script detects the Homebrew SDK and the common Android Studio SDK paths; use `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) and `JAVA_HOME` to specify alternatives. No Gradle or Android Studio build is required.
- Downloads the official Shizuku `api`, `provider`, `aidl`, and `shared` AARs at 13.1.5 from Maven Central, and their `androidx.annotation:annotation:1.3.0` dependency from Google Maven. The script verifies SHA-256 before opening each artifact. The Shizuku AARs do not contain resources, assets, or native libraries; only their `classes.jar` files are packaged. `app/src/main/AndroidManifest.xml` carries the provider declaration and the provider AAR's `API_V23` permission and `V3_SUPPORT` metadata in place of a manifest merger.
- Compiles resources with `aapt2`, compiles Java with `javac --release 11`, converts classes to DEX with D8, and runs `zipalign` before `apksigner`. The output is `dist/usb-debug-tile.apk`, for `local.usbdebugtile` (min SDK 29, target SDK 35). It is checked for alignment, a valid APK signature, and the intended package/SDK versions before publication.
- Reuses the standard debug key in `~/.android/debug.keystore`, creating it with standard debug credentials if absent. Keep that local key to install updates over an existing copy; the APK does not contain the private key. Use separate release signing for production distribution.

The licenses in `assets/third-party/` are included in the APK: [Shizuku API MIT license](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE) and [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt) for AndroidX Annotation.
