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
- **Configurable 4 or 6-digit PIN + Weak-PIN advisory (`PinValidator`)**, **Opt-in Native Biometric Unlock (`BiometricAuthHelper` via `androidx.biometric:1.4.0` supporting Fingerprint & Face across OEMs while excluding `DEVICE_CREDENTIAL` and pausing during PIN lockouts)**, and transparent 120k → 210k PBKDF2 iteration upgrade on verification.

### Reliability, Focus-Shift Precision & Multi-OEM Support
- **Window-Geometry & PiP-Aware Snapshot Builder (`WindowSnapshotBuilder`):** Excludes Picture-in-Picture windows from triggering full-screen locks over other apps (re-locking smoothly when expanded), skips `TYPE_INPUT_METHOD` and `TYPE_SPLIT_SCREEN_DIVIDER`, keeps active `TYPE_SYSTEM` sheets (Notification Shade, Direct Reply, Quick Settings, Volume Panel) and unlocked floating sheets transparent, while enforcing strict anti-bypass protection on locked apps in Pop-up View, Freeform, and Split Screen.
- **Dynamic OS-Role Resolution (`SystemRoleResolver`):** Automatically resolves active Launchers, enabled IMEs, Voice Assistants (Gemini, Bixby, Perplexity, etc.), Autofill providers (Google Password Manager, Samsung Pass, Bitwarden, etc.), and Default Dialer without brittle package hardcoding across both `LockAccessibilityService` and `AppLockService`.
- **Urgent Yield & Recents / Stale-Class Hardening (`ForegroundSessionEngine`):** Incoming call and alarm alerts (`URGENT_SYSTEM_YIELD`) immediately dismiss active lock overlays without unlocking protected apps; Recents / Overview locks reliably in Instant mode (`120ms` anti-flicker); leaving dual-mode hosts (Google App, Assistant, Autofill, Dialer) clears cached class names to eliminate Circle-to-Search race false-locks.
- **Automatic `UsageStatsManager` fallback in `AppLockService`:** Keeps locked apps protected if `LockAccessibilityService` is stopped and updates the ongoing notification dynamically.
- **Fixed `LockScreenActivity` null-extra crash** (`UninitializedPropertyAccessException` in `onDestroy()`), `UsageStats` backward-clock deadlock, `BootReceiver` async `goAsync()` + `ACTION_MY_PACKAGE_REPLACED` recovery, and uninstalled-package cleanup.
- **Multi-OEM & dynamic IME support in `PackageClassifier`:** Narrows `"android"` matching to exact match, expands Credential Manager / BiometricPrompt / Photo Picker / Document Picker / Gemini recognition, and handles overlays across Pixel/AOSP, One UI, HyperOS, OxygenOS, and Nothing OS.
- **Expanded Auto-Relock Timing (`RelockPolicy` & 2×4 glass grid UI):** Instant, 10s, 15s, 30s, 1m, 5m, 15m, or Screen-Off-Only (screen off always re-locks immediately).

### UI, Accessibility & Engineering Tooling
- Migrated all screens to **ViewBinding**, added **API 33+ Predictive Back** (`OnBackInvokedCallback`) and hardware keyboard support on `LockOverlayController` / `LockScreenActivity`, and added an **Android 13–17 monochrome adaptive icon**.
- Added full **TalkBack / Switch Access** semantics across `PinPadController` (`ElasticTouchListener` + `performClick()`, live error regions), `PremiumToggle` (`Switch` class semantics), and `LiquidGlassTabBar` (`ExploreByTouchHelper`).
- Eliminated idle GPU hardware-layer VRAM usage in `WelcomeAnimationView` and added Reduce Motion support.
- Enforced **Spotless (Ktlint)** formatting, **strict zero-warning Android Lint** (`warningsAsErrors = true`), **JaCoCo** coverage reporting, `gradle/libs.versions.toml`, Node 24 CI actions, and expanded automated coverage from 5 to **13 test suites** (pure-JVM + Robolectric SDK 37).

### Performance, Battery & Resource Optimizations
- **Zero-wakeup standby monitoring:** Cancelled `UsageStats` polling automatically on screen-off or when no apps are locked, pruned AOD/self-package Accessibility events early, skipped `win.root` Binder IPC on IME and split-screen divider windows, cached display metrics & Usage Access checks, and deduplicated `AppLockService` notification updates via `.distinctUntilChanged()`.
- **Non-blocking OS-role cache & zero-allocation classification:** Switched `CachedSystemRoleResolver` to a 5-minute TTL with coalesced `Dispatchers.IO` refresh (0ms main-thread stall) and eliminated per-event String/Set allocations inside `PackageClassifier` and `ForegroundSessionEngine`.
- **Differential encryption, cached Keystore handle & process-cached `BOOT_COUNT`:** Cached Keystore `SecretKey` handle with zero-copy GCM decrypt slices, skipped redundant `resetOnSuccess()` writes in `LockoutManager`, pre-allocated static AAD arrays, coalesced burst DataStore writes, and encrypted **only dirty keys** (1 AES-GCM encrypt vs 7 on single-field edits).
- **Lean RAM & 120Hz rendering:** Released retained app-icon drawables in `AppsFragment.onDestroyView()` and `LockOverlayController.dismiss()`, enabled `setHasFixedSize(true)` + $O(1)$ toggle lookup + ViewHolder listener reuse in `AppListAdapter`, cached `HapticEngine` Vibrator/`VibrationEffect` objects, cached `LiquidGlassTabBar` paths & static animation interpolators, and updated only changed PIN dots in `PinPadController`.
