# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with this repository.

## What this is

GuardianLock — a native Android app-locker. It locks user-chosen apps (e.g. Instagram, banking apps, Gmail, Settings) behind a 4-digit PIN, detects foreground-app switches via an `AccessibilityService` + off-main-thread `UsageStatsManager` fallback, renders an instant `TYPE_APPLICATION_OVERLAY` PIN prompt (with `LockScreenActivity` fallback), and resists uninstallation via Device Admin. Kotlin, Views/XML, `EncryptedSharedPreferences`, and `kotlinx-coroutines-android`.

- Package: `com.guardianlock.app`, applicationId same, namespace same.
- `minSdk 26`, `targetSdk`/`compileSdk 37` (Android 17), Java/Kotlin target 17, AGP `9.1.1` (Built-in Kotlin), Gradle `9.3.1`.
- Single module: `:app`. No product flavors.

## Build / run commands

**Never build this project on this device — no build tooling (Gradle, Android SDK) is locally available.** Builds happen exclusively via GitHub Actions (`.github/workflows/android-ci.yml`: `testDebugUnitTest`, `lintDebug`, `assembleDebug`, `assembleRelease` on every push/PR to `main`/`master`). Do not run `gradle`/`./gradlew` commands here; if a build needs to be verified, push and let CI build it instead.

The Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`) is committed and configured for Gradle 9.3.1 in `gradle/wrapper/gradle-wrapper.properties`. Unit tests live in `app/src/test` (`CryptoManagerTest`, `LockoutPolicyTest`, `PackageClassifierTest`, `UnlockTrackerTest` — all pure-JVM, no Android framework/Robolectric needed).

## Architecture

### Core locking pipeline

1. **`service/LockAccessibilityService`** — primary foreground-app detector (`notificationTimeout="0"`). Listens for `TYPE_WINDOW_STATE_CHANGED`/`TYPE_WINDOWS_CHANGED` events, inspects `windows` (`AccessibilityWindowInfo`) for multi-window/Split Screen/Pop-up View and overlay detection, handles `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON`/`ACTION_USER_PRESENT` + package install/uninstall broadcasts, and runs an off-main-thread `500ms` `UsageStatsManager` coroutine fallback (`Dispatchers.Default`) that tracks `lastProcessedUsageEventTs` and skips work when the screen is off, no apps are locked, or the overlay is showing.
2. **`service/PackageClassifier`** — pure-JVM foreground package classifier. Distinguishes `SELF`, `LAUNCHER`, `ALWAYS_IGNORE_SYSTEM`, `TRANSIENT_OVERLAY`, and `REGULAR_APP`. Uses explicit package lists rather than a blanket `com.google.android.*` wildcard so Circle to Search, Song Search, Lens, and Gemini overlays never trigger locks or drop underlying app unlocks, while Google user apps (`Gmail`, `YouTube`, `Photos`, etc.) and `com.android.settings` remain lockable.
3. **`ui/LockOverlayController`** — pre-inflated `WindowManager` (`TYPE_APPLICATION_OVERLAY`, `FLAG_SECURE`) lock screen managed by `LockAccessibilityService` for instant frame-1 display without Activity Manager transition latency. Reads app labels/icons from `AppMetadataCache` and delegates PIN/lockout/verification to `PinPadController`. Falls back to `ui/LockScreenActivity` when overlay permission is missing.
4. **`security/UnlockTracker`** — in-memory singleton (`ConcurrentHashMap`) tracking unlocked packages for the session, `currentForegroundPackage`, `isScreenOn`, `isSelfUnlocked` (gates `MainActivity` against Recents bypass), `awaitingPermissionReturn`, and `retainOnlyUnlocked()` for Split Screen / Pop-up View.
5. **`service/AppLockService`** — foreground `Service` (`specialUse`) holding the persistent notification and listening for `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON`/`ACTION_USER_PRESENT`.
6. **`receiver/BootReceiver`** restarts `AppLockService` on `BOOT_COMPLETED`/`QUICKBOOT_POWERON` once user storage is unlocked (`UserManager.isUserUnlocked`) and setup is complete. **`receiver/AdminReceiver`** is the `DeviceAdminReceiver` for uninstall protection.

### Data & security layer

- **`data/PreferenceManager`** — process-wide singleton (`PreferenceManager.getInstance(context)`) pre-warmed off the main thread in `GuardianLockApp.onCreate()`. Backed by `EncryptedSharedPreferences` with RAM caches for locked apps, setup flag, preferences, lockout state, and PIN hash/salt/iterations. Only wipes & recreates prefs on genuine crypto/keyset corruption (`GeneralSecurityException` / protobuf keyset corruption) when credential-encrypted storage is unlocked.
- **`data/AppMetadataCache`** — thread-safe `LruCache<String, AppMeta>` pre-warmed on `Dispatchers.IO` so lock screens display icons/labels instantly without main-thread `PackageManager` IPC.
- **`security/CryptoManager`** — PBKDF2WithHmacSHA256, 32-byte random salt per PIN, constant-time `MessageDigest.isEqual`, parameterized iteration count (`DEFAULT_ITERATIONS = 210_000`, legacy `120_000` preserved).
- **`security/LockoutPolicy`** — pure-JVM escalation thresholds (5 failed attempts → 30s, 10 → 5min).
- **`ui/PinPadController`** — host-agnostic controller shared by `LockOverlayController`, `LockScreenActivity`, and `PinSetupActivity`.

### UI shell

- **`ui/MainActivity`** — edge-to-edge 3-tab `ViewPager2` (`AppsFragment`, `PermsFragment`, `AuthFragment`) with `FLAG_SECURE`, `WindowInsetsCompat` padding, `UnlockTracker.isSelfUnlocked` guard, and `LiquidGlassTabBar`.
- **`ui/AppsFragment` & `ui/AppListAdapter`** — queries `ACTION_MAIN`/`CATEGORY_LAUNCHER` once on `Dispatchers.IO` (plus `com.android.settings`), pre-warms `AppMetadataCache`, and uses `AppListAdapter.submitApps()` with distinct snapshot lists for `DiffUtil` and collision-free stable IDs.
- **`ui/PermsFragment`** — checks Usage Access (`unsafeCheckOpNoThrow` on Q+), Accessibility Service (both enabled setting AND `LockAccessibilityService.isRunning`), Overlay permission, Device Admin, Battery Optimization, and `POST_NOTIFICATIONS`, plus a sideloaded Restricted Settings App Info helper on Android 13+.
- **`ui/AuthFragment`** — coroutine-backed PIN change flow with `LockoutPolicy` enforcement, plus Unlock Animation and Haptic Feedback toggles.
- **`ui/PinSetupActivity`** — launcher activity with edge-to-edge insets, instance-state preservation across orientation/multi-window resizes, and off-thread `savePin()`.
- Custom views: `ElasticTouchListener`, `HapticEngine` (`VibratorManager` + `VibrationAttributes.USAGE_TOUCH`), `WelcomeAnimationView` (hardware-accelerated on API 28+, pre-allocated `Path`s, 120Hz-tuned timing), `PremiumToggle` (hardware-accelerated on API 28+, `SpringAnimation`), `LiquidGlassTabBar` (pre-allocated `Shader`s + `Matrix`, visibility-aware shimmer).

## Conventions worth preserving

- Dark theme is forced app-wide (`AppCompatDelegate.MODE_NIGHT_YES` in `GuardianLockApp`) — OLED black (`#FF050508`).
- PIN is always 4 digits (`PinPadController.MAX_PIN_LENGTH`).
- Any PIN hashing/verification must run off the main thread via `Dispatchers.Default`.
- `FLAG_SECURE` stays set on `PinSetupActivity`, `MainActivity`, `LockScreenActivity`, and `LockOverlayController`.
- Keep all foreground package classification rules inside `service/PackageClassifier`.
- Biometric unlock remains intentionally excluded (PIN-only).
