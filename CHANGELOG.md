# Changelog

All notable changes to **GuardianLock** are documented in this file.

## [3.0.0] - 2026-12-14

### Security
- **Replaced deprecated `androidx.security:security-crypto` (`EncryptedSharedPreferences`)** with native `AndroidKeyStore` AES-256-GCM AEAD (`KeystoreAeadCipher`, StrongBox-preferred on API 28+ with TEE fallback, 12-byte IV, per-key AAD domain separation `"guardianlock.v1.<keyName>"`) backed by Jetpack Preferences DataStore (`SecureConfigStore`).
- **Tamper-resistant PIN lockout (`LockoutManager`):** Anchored cooldowns to monotonic `SystemClock.elapsedRealtime()` and `Settings.Global.BOOT_COUNT`, preventing wall-clock advance/rewind and reboot bypasses; added 4-tier escalation (`30s` → `2m` → `5m` → `15m`).
- **Closed `MainActivity` self-unlock bypasses:** Revokes `isSelfUnlocked` in `onStop()` outside configuration changes and enforces a monotonic 60s single-use TTL on permission-return flows (cleared on `lockAll()` and switches to other apps).
- **Fixed Split-Screen & transient-overlay bypasses in `ForegroundSessionEngine`:** Pressing Home from Split Screen now re-locks every previously unlocked app, and transient-overlay launcher flashes never dismiss an active lock screen.
- **Eliminated `Bundle` PIN serialization:** Moved setup PIN state into `PinSetupViewModel` using zeroed `CharArray` buffers; added `CharArray` overloads and zeroing in `CryptoManager`.
- **Hardened `AuthFragment` inputs:** Added `importantForAutofill="no"`, `flagNoPersonalizedLearning`, and input clearing on `onStop()`.
- **Configurable 4 or 6-digit PIN + Weak-PIN advisory (`PinValidator`)** and transparent 120k → 210k PBKDF2 iteration upgrade on verification.

### Reliability & Multi-OEM Support
- **Automatic `UsageStatsManager` fallback in `AppLockService`:** Keeps locked apps protected if `LockAccessibilityService` is stopped and updates the ongoing notification dynamically.
- **Fixed `LockScreenActivity` null-extra crash** (`UninitializedPropertyAccessException` in `onDestroy()`), `UsageStats` backward-clock deadlock, `BootReceiver` async `goAsync()` + `ACTION_MY_PACKAGE_REPLACED` recovery, and uninstalled-package cleanup.
- **Multi-OEM & dynamic IME support in `PackageClassifier`:** Resolves enabled keyboards dynamically via `InputMethodManager`, narrows `"android"` matching to exact match, and handles overlays across Pixel/AOSP, One UI, HyperOS, OxygenOS, and Nothing OS.
- **Configurable Auto-Relock Timing (`RelockPolicy`):** Instant, 15s, 1m, or Screen-Off-Only (screen off always re-locks immediately).

### UI, Accessibility & Engineering Tooling
- Migrated all screens to **ViewBinding**, added **API 33+ Predictive Back** (`OnBackInvokedCallback`) and hardware keyboard support on `LockOverlayController` / `LockScreenActivity`, and added an **Android 13–17 monochrome adaptive icon**.
- Added full **TalkBack / Switch Access** semantics across `PinPadController` (`ElasticTouchListener` + `performClick()`, live error regions), `PremiumToggle` (`Switch` class semantics), and `LiquidGlassTabBar` (`ExploreByTouchHelper`).
- Eliminated idle GPU hardware-layer VRAM usage in `WelcomeAnimationView` and added Reduce Motion support.
- Enforced **Spotless (Ktlint)** formatting, **strict zero-warning Android Lint** (`warningsAsErrors = true`), **JaCoCo** coverage reporting, `gradle/libs.versions.toml`, Node 24 CI actions, and expanded automated coverage from 5 to **12 test suites** (pure-JVM + Robolectric SDK 37).
