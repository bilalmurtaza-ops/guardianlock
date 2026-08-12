# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

GuardianLock — a native Android app-locker. It locks user-chosen apps (e.g. Instagram, banking apps) behind a 4-digit PIN, detects foreground-app switches via an AccessibilityService, and resists uninstallation via Device Admin. Kotlin, no Compose, no DI framework, no local database — everything is views/XML + `EncryptedSharedPreferences`.

- Package: `com.guardianlock.app`, applicationId same, namespace same.
- `minSdk 26`, `targetSdk`/`compileSdk 35`, Java/Kotlin target 17.
- Single module: `:app`. No product flavors, no unit/instrumented tests currently exist.

## Build / run commands

**Never build this project on this device — no build tooling (Gradle, Android SDK) is locally available.** Builds happen exclusively via GitHub Actions. Do not run `gradle`/`./gradlew` commands here; if a build needs to be verified, push and let CI build it instead.

There is no `gradlew`/`gradlew.bat` in the repo. No test source sets exist yet; if adding tests, create `app/src/test` or `app/src/androidTest` and wire them into the CI workflow rather than running them locally.

## Architecture

### Core locking pipeline (the heart of the app)

1. **`service/LockAccessibilityService`** — an `AccessibilityService` that is the primary foreground-app detector. Listens for `TYPE_WINDOW_STATE_CHANGED`/`TYPE_WINDOWS_CHANGED` events, *and* runs a 1200ms `UsageStatsManager` polling loop in parallel as a fallback (some apps — single-Activity Compose, Flutter, games — never fire window-state-changed events). Both paths funnel into `handleForegroundChange(packageName)`.
2. That method classifies the incoming package as: our own app (skip), a launcher (lock whatever was open, reset tracking), a system/keyboard package (`systemPrefixes`, ignore), a transparent overlay (`overlayPrefixes` + any `com.google.android.*` — Assistant, Circle-to-Search, screenshot tools; treated as see-through, does *not* trigger a lock), or a genuine new foreground app. Only in the last case does it check `PreferenceManager.isAppLocked()` + `UnlockTracker.isUnlocked()` and launch `LockScreenActivity` if needed.
3. **`security/UnlockTracker`** (in-memory singleton, `ConcurrentHashMap`) — tracks which packages are unlocked *for this session*. No timeout: an app stays unlocked until the user leaves it (switches app/goes home) or the screen turns off. `currentForegroundPackage` is shared mutable state between the accessibility service and `AppLockService`.
4. **`service/AppLockService`** — a foreground `Service` whose only jobs are (a) keep the process alive via a persistent notification, and (b) listen for `ACTION_SCREEN_OFF` to call `UnlockTracker.lockAll()`. It does *not* do app-switch detection — that's entirely the accessibility service's job.
5. **`ui/LockScreenActivity`** — the PIN-entry overlay shown over a locked app. Launched with `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP`, `excludeFromRecents`, `taskAffinity=""`, `FLAG_SECURE` (no screenshots). On `onStop()` (e.g. user tries to switch away without unlocking) it re-launches itself after 200ms if the locked package is still foreground — this is the anti-bypass mechanism. Back button routes home, never back into the locked app. PIN verification (PBKDF2) runs on a background `Thread`, never the main thread (avoids ANR).
6. **`receiver/BootReceiver`** restarts `AppLockService` on `BOOT_COMPLETED`/`QUICKBOOT_POWERON` if setup was completed. **`receiver/AdminReceiver`** is the `DeviceAdminReceiver` for uninstall protection.

### Data & security layer

- **`data/PreferenceManager`** — the single source of truth for all persisted state (PIN hash+salt, locked-app set, setup-complete flag, failed-attempt/lockout counters, feature toggles). Backed by `EncryptedSharedPreferences` (AES256-SIV keys / AES256-GCM values via a `MasterKey`). If the encrypted store is ever corrupted it self-heals by deleting and recreating (`createEncryptedPrefs`). Deliberately **no in-memory cache for locked apps** (see comment in file) because listeners don't fire reliably across the separate `PreferenceManager` instances that `MainActivity`/`AppsFragment` and `LockAccessibilityService` each construct — always re-reads from disk; the accessibility service's own `currentForegroundPackage` guard is what prevents redundant reads. Failed-attempt/lockout counters *are* cached in-memory since they're only touched from one flow at a time.
- **`security/CryptoManager`** — PBKDF2WithHmacSHA256, 120,000 iterations, 32-byte random salt per PIN, constant-time hash comparison (`MessageDigest.isEqual`). Stateless object; no key persisted outside the PIN hash/salt themselves.
- Lockout policy (mirrored identically in `LockScreenActivity` and `PinSetupActivity` — keep them in sync if changed): 5 failed attempts → 30s lockout, 10 → 5min lockout. Countdown shown via `CountDownTimer`, persisted lockout timestamp in prefs so it survives process death.

### UI shell

- **`ui/MainActivity`** hosts a 3-tab `ViewPager2` (`AppsFragment`, `PermsFragment`, `AuthFragment`) with a custom `LiquidGlassTabBar` that supports both tap-to-select and drag (forwarded to the ViewPager via `beginFakeDrag`/`fakeDragBy`/`endFakeDrag`). Starts `AppLockService` on create.
- **`ui/AppsFragment`** — lists installed launchable apps (`PackageManager.getInstalledApplications` filtered to those with a launch intent, excluding self) via `AppListAdapter` (RecyclerView), with search filtering and a lock/unlock toggle per row that writes straight through `PreferenceManager`.
- **`ui/PermsFragment`** — checks/requests the five permissions the locking pipeline depends on: Usage Access, Accessibility Service, Draw-over-other-apps (`SYSTEM_ALERT_WINDOW`), Device Admin, battery-optimization exemption, plus POST_NOTIFICATIONS on API 33+. Shows an aggregate "Protection active" vs "Setup required" banner — treat this fragment as the authoritative list of prerequisites when debugging why locking isn't working on a given device.
- **`ui/AuthFragment`** — change-PIN flow (verifies current PIN off-thread before saving new one) plus feature toggles (wink animation, haptics) written to `PreferenceManager`.
- **`ui/PinSetupActivity`** — the launcher activity. Dual-mode: first-run PIN creation (create → confirm, mismatch resets to create) or, if setup already complete, acts as an app-level PIN gate before entering `MainActivity`. Shares the lockout logic with `LockScreenActivity` (duplicated, not shared — see above).
- Custom view helpers: `ElasticTouchListener` (press feedback for numpad buttons), `HapticEngine` (centralizes vibration calls, gated by the haptic-feedback pref), `WelcomeAnimationView` (the "wink" unlock animation overlay on `LockScreenActivity`), `PremiumToggle` (custom switch view — see below), `LiquidGlassTabBar`.
- **`ui/PremiumToggle`** — hand-drawn switch (`item_app.xml` lock toggle, `fragment_auth.xml` preference toggles). Motion is driven entirely by `androidx.dynamicanimation` `SpringAnimation`/`SpringForce`, not fixed-duration tweens — thumb travel, press-squash, and drag-release all hand off into the same springs, so state changes from a tap, a drag, or a flick all look continuous. The thumb's squash/stretch morph and the track's color-wipe reveal are both derived live from spring position/velocity each frame (not separate timed animations) — keep that derivation intact if touching this file, it's what makes the motion read as physical rather than canned.

## Conventions worth preserving

- Dark theme is forced app-wide (`AppCompatDelegate.MODE_NIGHT_YES` in `GuardianLockApp`) — OLED black is a deliberate design choice, don't add light-theme handling.
- PIN is always exactly 4 digits (`MAX_PIN_LENGTH` in both `LockScreenActivity` and `PinSetupActivity`).
- Any PIN hashing/verification must run off the main thread (`Thread { ... }` + `runOnUiThread`) — it's PBKDF2 at 120k iterations and will ANR if run on the UI thread.
- `FLAG_SECURE` is set on both `PinSetupActivity` and `LockScreenActivity` windows — never remove (prevents screenshotting the PIN entry).
- When adding new "should this overlay trigger a lock" logic, extend `systemPrefixes`/`overlayPrefixes` in `LockAccessibilityService` rather than special-casing elsewhere — that's the single classification point for foreground-package handling.
