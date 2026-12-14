# CLAUDE.md

This file provides guidance to AI coding assistants working with this repository.

## What this is

GuardianLock — a native Android app-locker (4/6-digit PIN + opt-in native `androidx.biometric` Fingerprint/Face unlock, Kotlin + Views/ViewBinding + Jetpack DataStore + `AndroidKeyStore` AES-256-GCM + `kotlinx-coroutines-android`). Detects foreground app switches via `AccessibilityService` with automatic `AppLockService` `UsageStatsManager` fallback, renders an instant `TYPE_APPLICATION_OVERLAY` PIN prompt (with seamless `LockScreenActivity` handoff for `BiometricPrompt`), and resists uninstallation via Device Admin.

- Package / applicationId / namespace: `com.guardianlock.app`
- `minSdk 26`, `targetSdk`/`compileSdk 37` (Android 17), Java/Kotlin target 17, AGP `9.1.1` (Built-in Kotlin), Gradle `9.3.1`, Version Catalog (`gradle/libs.versions.toml`).
- Single module: `:app`. No product flavors.

## Build / verification environment

**No JDK or Android SDK is installed on this Windows host.** Never run `./gradlew` locally; push commits to GitHub and verify via GitHub Actions (`.github/workflows/android-ci.yml`, running JDK 21 + `platforms;android-37.0`).

CI enforces four strict gates (zero `continue-on-error`):
1. `./gradlew spotlessCheck --no-daemon` (Ktlint formatting & import order)
2. `./gradlew testDebugUnitTest jacocoTestDebugUnitTestReport --no-daemon` (13 JVM + Robolectric SDK 37 suites + JaCoCo coverage)
3. `./gradlew lintDebug --no-daemon` (`warningsAsErrors = true`, `abortOnError = true`)
4. `./gradlew assembleDebug assembleRelease --no-daemon` (R8-minified release build)

## Architecture

### Security & Domain (`security/`)
- **`CryptoManager`** — `PBKDF2WithHmacSHA256` (`DEFAULT_ITERATIONS = 210_000`, `LEGACY_ITERATIONS = 120_000`, `MIN_ITERATIONS = 100_000`), 32-byte salt, constant-time `MessageDigest.isEqual`, `CharArray` overloads with buffer zeroing, and `needsRehash()`.
- **`KeystoreAeadCipher` (`AeadCipher`)** — Native `AndroidKeyStore` AES-256-GCM (StrongBox-preferred on API 28+ with TEE fallback), 12-byte IV, per-key AAD domain separation (`"guardianlock.v1.<keyName>"`).
- **`LockoutPolicy` & `LockoutManager`** — 4-tier progressive escalation (`5→30s`, `8→2m`, `10→5m`, `15+→15m`) anchored to `Clock` (`SystemClock.elapsedRealtime()` + `Settings.Global.BOOT_COUNT`) so clock changes and reboots cannot bypass cooldowns.
- **`PinValidator`** — 4- or 6-digit PIN validation and weak-PIN advisory detection.
- **`RelockPolicy`** — `IMMEDIATE`, `GRACE_10_SECONDS`, `GRACE_15_SECONDS`, `GRACE_30_SECONDS`, `GRACE_60_SECONDS`, `GRACE_5_MINUTES`, `GRACE_15_MINUTES`, `ON_SCREEN_OFF_ONLY` (screen off always re-locks immediately).
- **`SessionUnlockStore` / `UnlockTracker`** — Thread-safe session unlocks, background grace timestamps, and a bounded single-use `awaitingPermissionReturn` TTL protecting `MainActivity` against Recents and screen-off bypasses.

### Data & Cache (`data/`)
- **`SecureConfigStore` & `PreferenceManager`** — Encrypted Jetpack Preferences DataStore (`guardian_lock_config`) publishing an atomic `StateFlow<LockConfigSnapshot>`, transparent 120k → 210k iteration upgrades, and explicit corruption-recovery signaling (`storageWasReset`).
- **`AppMetadataCache`** — Thread-safe `LruCache` returning mutated `Drawable` clones so icons are never shared mutably across views.

### Services & Detection (`service/`, `receiver/`)
- **`SystemRoleResolver` & `SystemRolePackages`** — Cached (`5m` TTL + non-blocking IO refresh + package-change/unlock invalidation) runtime resolver for Launchers, IMEs, active Assistants / `VoiceInteractionService`, Autofill providers, and Default Dialer.
- **`WindowSnapshotBuilder`** — Pure-JVM window-topology analyzer excluding Picture-in-Picture windows into `pipAppPackages`, ignoring IME/split dividers and passive bars, recognizing active system/floating overlays, and preserving Pop-up/Freeform anti-bypass on locked apps.
- **`PackageClassifier`** — Pure-JVM classifier supporting dynamic OS roles, `URGENT_SYSTEM_YIELD` (incoming calls/alarms), Recents class hints, multi-OEM transient overlays, Circle to Search / Song Search / Gemini / Lens, Credential Manager / Photo & Document Pickers, and lockable user apps + `com.android.settings`.
- **`ForegroundSessionEngine`** — Thread-safe pure-JVM session state machine handling Split Screen, Pop-up View, PiP suppression, urgent call/alarm overlay yield, `RECENTS_LOCK_GRACE_MS` (`120ms`), `LAUNCHER_LOCK_GRACE_MS` (`350ms`), `OVERLAY_DISMISS_SETTLE_MS` (`700ms`), `RelockPolicy`, dual-mode stale class eviction, and bounded activity-class cache (`MAX_TRACKED_PACKAGES = 128`).
- **`LockAccessibilityService`** — Primary foreground detector (`notificationTimeout="0"`), bounds-aware `WindowSnapshotBuilder` inspection, dynamic role resolution, package-removal cleanup, and `500ms` UsageStats backup polling.
- **`AppLockService`** — Persistent FGS supervisor with live status notification updates and automatic `UsageStatsManager` fallback with full `SystemRolePackages` parity when `LockAccessibilityService` is inactive.
- **`BootReceiver` & `AdminReceiver`** — `goAsync()` off-main-thread startup on `BOOT_COMPLETED` / `QUICKBOOT_POWERON` / `MY_PACKAGE_REPLACED` and Device Admin uninstall protection.

### UI (`ui/`)
- ViewBinding across all screens (`PinSetupActivity` + `PinSetupViewModel`, `MainActivity`, `LockScreenActivity`, `LockOverlayController`, `AppsFragment`, `PermsFragment`, `AuthFragment`), shared `PinPadController` (4/6 digits, hardware keyboard, TalkBack live regions), API 33+ `OnBackInvokedCallback` on `LockOverlayController`, and accessible 120Hz custom views (`LiquidGlassTabBar`, `PremiumToggle`, `WelcomeAnimationView`).

## Conventions worth preserving
- Dark theme is forced app-wide (`AppCompatDelegate.MODE_NIGHT_YES`).
- Never apply `org.jetbrains.kotlin.android` (AGP 9.1.1 Built-in Kotlin is active).
- Never serialize plaintext PINs into `Bundle` state or run PBKDF2/DataStore I/O on the main thread during startup.
- Note on biometrics: Opt-in native `BiometricAuthHelper` (`BIOMETRIC_STRONG or BIOMETRIC_WEAK`, excluding `DEVICE_CREDENTIAL`) is supported in `LockScreenActivity` and `PinSetupActivity`, while remaining gated by `LockoutManager` (see `SECURITY.md`).
