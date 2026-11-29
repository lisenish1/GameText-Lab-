# PDALIFE profile — technical notes

## Recognized markers

- `assets/PDALIFE.conf`
- `assets/PDALIFE.bin`
- `lib/<abi>/libPDALIFE.so`
- `com.pdalife.PdaApplication` in the encoded Android manifest string pool

## Current action

The patcher removes only the two exact config asset paths. It preserves the native library and the manifest. This is deliberate: a PDALIFE application component may load the native library, and native methods may be implemented there.

## Deferred actions

The app does not rewrite JNI_OnLoad, patch ELF instructions, or remove the application component. Those operations require a verified binary fingerprint and game-specific regression tests. A string-table occurrence of a symbol name is not, by itself, a safe machine-code patch location.

## Validation performed by the app

1. Rebuild the ZIP/APK container.
2. Sign the rebuilt APK with the device-local Android Keystore key.
3. Verify the generated APK signature using apksig.
4. Report detected and removed files separately.
