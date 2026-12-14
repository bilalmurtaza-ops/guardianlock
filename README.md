# GuardianLock

[![Android CI](https://github.com/bilalmurtaza-ops/guardianlock/actions/workflows/android-ci.yml/badge.svg)](https://github.com/bilalmurtaza-ops/guardianlock/actions/workflows/android-ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![API](https://img.shields.io/badge/API-26%2B%20(Target%2037)-brightgreen.svg)](https://developer.android.com/about/versions)
[![Kotlin](https://img.shields.io/badge/Kotlin-AGP%209.1%20Built--in-7F52FF.svg)](https://kotlinlang.org)

**GuardianLock** is a hardened, privacy-first native Android app-locker engineered for **Android 8.0 through Android 17 (API 26–37)**. It protects user-selected apps behind a 4- or 6-digit PIN (plus opt-in Android native **Biometric Unlock** for Fingerprint, Face, and all system-enrolled biometrics), frame-1 `TYPE_APPLICATION_OVERLAY` locking, multi-window and transient-overlay race immunity, and tamper-resistant cooldowns.

> **Why GuardianLock exists:** Most open-source Android app-lockers rely on deprecated `EncryptedSharedPreferences`, poll `UsageStatsManager` on the main thread, break during **Circle to Search / Song Search / Split Screen**, or allow trivial lockout bypasses via the device clock or Recents. GuardianLock solves these at the state-machine and storage levels with pure-JVM testability.

---

## Engineering Highlights

- **Frame-1 Overlay Locking (`LockOverlayController`):** Pre-inflates a `FLAG_SECURE` `TYPE_APPLICATION_OVERLAY` window inside `LockAccessibilityService` to eliminate Activity Manager launch latency, with `LockScreenActivity` fallback when overlay permission is absent and API 33+ `OnBackInvokedCallback` Predictive Back support.
- **Focus-Shift & Overlay-Resilient Engine (`WindowSnapshotBuilder` + `SystemRoleResolver` + `ForegroundSessionEngine`):** Pure-JVM window-topology and session state machine supporting **Split Screen**, **Pop-up View** (anti-bypass on locked apps), **silent Picture-in-Picture** (re-locks upon expanding back to full screen), **Recents / Overview instant locking** (`120ms` confirmation), **incoming call / alarm urgent overlay yield**, and dynamic OS-role detection so **Gemini, Circle to Search, Song Search, Notification Shade / Direct Reply, Autofill / Credential Manager, keyboards, and floating bubbles** never cause jarring false lock overlays.
- **Granular Auto-Relock Timing (`RelockPolicy`):** 8 configurable presets (`Instant`, `10s`, `15s`, `30s`, `1m`, `5m`, `15m`, and `Screen Off`), while screen-off always locks all sessions immediately.
- **Automatic Dual-Channel Resilience (`AppLockService`):** Keeps protection active via an automatic off-main-thread `UsageStatsManager` fallback whenever `LockAccessibilityService` is stopped, and dynamically surfaces live protection status in the persistent notification.
- **Zero-Deprecated-Crypto Storage (`KeystoreAeadCipher` + `SecureConfigStore`):** Native `AndroidKeyStore` AES-256-GCM (StrongBox-preferred on API 28+ with TEE fallback) with per-key Associated Authenticated Data (AAD) wrapping Jetpack Preferences DataStore and atomic `StateFlow<LockConfigSnapshot>` snapshots.
- **Tamper-Resistant PIN Auth & Lockout (`CryptoManager`, `LockoutManager`):** PBKDF2-HMAC-SHA256 (210,000 iterations, 32-byte CSPRNG salt, constant-time `MessageDigest.isEqual`, transparent 120k → 210k rehash upgrade, zeroed `CharArray` buffers) paired with progressive cooldowns (`30s → 2m → 5m → 15m`) anchored to `SystemClock.elapsedRealtime()` and `BOOT_COUNT`.
- **120Hz Zero-Allocation Custom UI & Full TalkBack Accessibility:** Hardware-friendly `LiquidGlassTabBar` (`ExploreByTouchHelper`), spring-physics `PremiumToggle` (`Switch` semantics), and on-demand GPU-layered `WelcomeAnimationView` (respects Reduce Motion).

---

## System Architecture

```mermaid
flowchart LR
    A11y["LockAccessibilityService<br/>(Primary Event + Window Inspector)"] --> Engine["ForegroundSessionEngine<br/>(Pure-JVM State Machine)"]
    Fgs["AppLockService<br/>(FGS Supervisor + UsageStats Fallback)"] --> Engine
    Engine --> Classifier["PackageClassifier<br/>(Multi-OEM + Dynamic IMEs)"]
    Engine --> Session["SessionUnlockStore<br/>(Split-Screen + RelockPolicy + Self-Lock Gate)"]
    A11y --> Overlay["LockOverlayController<br/>(Frame-1 WindowManager + Predictive Back)"]
    Fgs --> Overlay
    Overlay --> Lockout["LockoutManager<br/>(Monotonic + BOOT_COUNT)"]
    Overlay --> Store["SecureConfigStore<br/>(DataStore + Keystore AES-256-GCM AAD)"]
```

See [ARCHITECTURE.md](ARCHITECTURE.md) for the complete technical deep dive and [SECURITY.md](SECURITY.md) for cryptographic specifications and the honest user-space threat model.

---

## Permissions & Setup (Android 13–17)

GuardianLock requests only permissions directly required for local foreground protection (zero network permissions, zero telemetry, zero ads):

1. **Accessibility Service** — Instant foreground app & multi-window detection.
2. **Display Over Apps (`SYSTEM_ALERT_WINDOW`)** — Frame-1 secure PIN overlay (falls back to `LockScreenActivity` if omitted).
3. **Usage Access (`PACKAGE_USAGE_STATS`)** — Secondary detection channel and automatic fallback when Accessibility is stopped.
4. **Device Admin** — Optional uninstall deterrence via `DeviceAdminReceiver`.
5. **Unrestricted Battery & Notifications (API 33+)** — Prevents aggressive OEM background killing and shows live protection status.

> **Installing via APK on Android 13–17 (Restricted Settings):**
> Sideloaded APKs require one extra step to enable Accessibility:
> Open **App Info** → tap the **top-right `⋮` menu** → select **"Allow restricted settings"** → return to **Accessibility** and enable **GuardianLock**. GuardianLock's **Perms** tab detects this state and links straight to App Info.

---

## Build, Verification & Quality Gates

All quality gates are enforced strictly in GitHub Actions CI ([android-ci.yml](.github/workflows/android-ci.yml)) using JDK 21 and Android 17 SDK (`compileSdk 37`):

```bash
# 1. Formatting & import hygiene (Spotless + Ktlint)
./gradlew spotlessCheck

# 2. Pure-JVM & Robolectric unit tests + JaCoCo coverage report
./gradlew testDebugUnitTest jacocoTestDebugUnitTestReport

# 3. Zero-warning Android Lint (warningsAsErrors = true)
./gradlew lintDebug

# 4. Debug & R8-minified Release APKs
./gradlew assembleDebug assembleRelease
```

---

## Screenshots

| Lock Overlay | Apps & Search Filter | Permissions Diagnostics | Security & Auto-Relock |
| :---: | :---: | :---: | :---: |
| *Ready for device capture in `docs/screenshots/`* | *Ready for device capture in `docs/screenshots/`* | *Ready for device capture in `docs/screenshots/`* | *Ready for device capture in `docs/screenshots/`* |

*(Tested personally on Samsung Galaxy A55 5G running Android 17 / One UI 9. Drop captured screenshots into `docs/screenshots/` prior to public announcement.)*

---

## License

Licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) for details.
