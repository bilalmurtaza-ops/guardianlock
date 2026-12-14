# Architecture Overview

GuardianLock separates Android framework integration from core security, classification, and session routing so every invariant can be verified deterministically in fast JVM unit tests.

---

## 1. Layered Module Structure

| Package | Responsibility | Framework Coupling |
|---|---|---|
| `com.guardianlock.app.security` | PBKDF2 hashing, Keystore AES-GCM AEAD, Jetpack `BiometricAuthHelper`, lockout escalation, PIN validation, monotonic clock, session unlock store | Pure JVM (`Clock` & `AeadCipher` interfaces; Android implementations isolated) |
| `com.guardianlock.app.data` | Encrypted Preferences DataStore, atomic `LockConfigSnapshot` state publishing, mutated icon/label `LruCache` | Jetpack DataStore + `AppMetadataCache` |
| `com.guardianlock.app.service` | `LockAccessibilityService`, `AppLockService` fallback, `WindowSnapshotBuilder`, `ForegroundSessionEngine`, `PackageClassifier`, `SystemRoleResolver`, `PermissionChecker` | Engine, Classifier & SnapshotBuilder are 100% pure JVM |
| `com.guardianlock.app.receiver` | `BootReceiver` (`BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED`), `AdminReceiver` | Android broadcast boundary (`goAsync()`) |
| `com.guardianlock.app.ui` | ViewBinding activities/fragments, `PinSetupViewModel`, `LockOverlayController`, `PinPadController`, 120Hz custom Canvas views | ViewBinding + Android Accessibility semantics |

---

## 2. Dual-Channel Foreground Detection & Session State Machine

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> LockedPrompt: REGULAR_APP in lockedApps\n& !isUnlocked()
    LockedPrompt --> Unlocked: PIN verified\n(PinPadController)
    Unlocked --> TransientOverlay: TRANSIENT_OVERLAY\n(Circle to Search / Gemini /\nNotification Shade / Autofill)
    TransientOverlay --> Unlocked: Overlay dismissed\n(within 700ms settle window)
    TransientOverlay --> LockedPrompt: User jumps directly\nto DIFFERENT locked app
    Unlocked --> LauncherGrace: LAUNCHER (350ms) or\nRecents / Overview (120ms)
    LauncherGrace --> TransientOverlay: Nav-bar long press\nstarts Circle to Search\n(cancels grace lock!)
    LauncherGrace --> Idle: Grace expires &\napp not visible\n(apply RelockPolicy)
    LockedPrompt --> Idle: URGENT_SYSTEM_YIELD\n(Incoming Call / Alarm)\nwithout unlocking app
    Unlocked --> Idle: ACTION_SCREEN_OFF\n(immediate lockAll())
    LockedPrompt --> Idle: Back / Home pressed\nor screen off
```

### Multi-Window, PiP & Transient Overlay Resolution

On Android 14–17 OEM skins (such as Samsung One UI and Pixel Launcher), overlays, assistants, notifications, and PiP windows frequently shift focus without representing a genuine app switch:
1. Long-pressing the navigation bar for **Circle to Search**, invoking **Gemini** (`com.google.android.apps.bard` / `RobinActivity` / `MaestroActivity`), pulling down the **Notification Shade** / **Direct Reply**, or triggering **Autofill / Credential Manager** briefly emits launcher or overlay window events that occlude the app underneath in `AccessibilityService.windows`.
2. Entering **Picture-in-Picture** leaves the PiP app listed as a `TYPE_APPLICATION` window while another app (e.g., Chrome or Home) holds focus underneath.

`WindowSnapshotBuilder`, `SystemRoleResolver`, and `ForegroundSessionEngine` handle these cleanly with zero full-screen false overlays:
- **Window geometry & PiP filtering (`WindowSnapshotBuilder`):** Excludes `isInPictureInPictureMode` windows into `pipAppPackages` (silent PiP; leaving full-screen marks the session backgrounded per `RelockPolicy`, so expanding PiP back to full-screen prompts for PIN), skips `TYPE_INPUT_METHOD` and `TYPE_SPLIT_SCREEN_DIVIDER` unconditionally, ignores passive status/navigation bars, treats active `TYPE_SYSTEM` sheets (Notification Shade, Direct Reply, Heads-Up, Quick Settings, Volume Panel) and unlocked floating overlay sheets (`boundsAreaRatio <= 0.75` layered above a fullscreen app) as transient overlays, while keeping **locked** apps in Pop-up View, Freeform, or Split Screen inside `visibleAppPackages` (anti-bypass).
- **Dynamic OS-role resolution (`SystemRoleResolver`):** Queries active launchers (`CATEGORY_HOME`), enabled IMEs (`InputMethodManager`), active Voice Assistant / `VoiceInteractionService`, active Autofill Service (`AutofillManager` / `Settings.Secure`), and default Dialer (`TelecomManager`) on a non-blocking `5-minute` IO cache + package-change / unlock invalidation (zero main-thread Binder stalls).
- **Urgent Call/Alarm Yield (`URGENT_SYSTEM_YIELD`):** Incoming calls (`incallui`, `telecom`, default dialer call UI) and ringing alarm alerts immediately dismiss an active `LockOverlayController` prompt without unlocking the underlying app, and re-lock as soon as focus returns.
- **Dual-grace launcher & Recents handling:** Explicit Recents/Overview activities use `RECENTS_LOCK_GRACE_MS` (`120ms`) and resist paused-preview cancellation while the launcher holds focus; generic launcher transitions use `LAUNCHER_LOCK_GRACE_MS` (`350ms`) so Circle-to-Search gestures cancel before locking.
- **Dual-mode stale class eviction & settle window (`700ms`):** Leaving multi-mode hosts (Google App, Assistant, Autofill, Dialer) clears cached full-screen class names so subsequent overlays never trigger false locks from stale state, while `700ms` settling protects returning unlocked apps from empty transition frames.
- **Configurable Auto-Relock Timing (`RelockPolicy`):** Supports 8 presets (`Instant`, `10s`, `15s`, `30s`, `1m`, `5m`, `15m`, `Screen Off`), always locking all apps immediately on `ACTION_SCREEN_OFF`.

### Fallback Resilience (`AppLockService`)

If the system stops `LockAccessibilityService` (or the user toggles it off while Usage Access remains granted), `AppLockService` observes `LockAccessibilityService.isRunningFlow` and automatically activates an off-main-thread `500ms` `UsageStatsManager` fallback loop using `ACTIVITY_RESUMED` events (guarded against backward clock skew) and a lazy `LockOverlayController` / `LockScreenActivity`. When Accessibility reconnects, the fallback loop tears down immediately so there is zero duplicate polling.

---

## 3. Encrypted Configuration & Atomic Snapshots

`PreferenceManager` wraps `SecureConfigStore` (Jetpack Preferences DataStore) and `KeystoreAeadCipher`:

```
Encrypted DataStore Entry (Base64):
+------------------+--------------------+----------------------------------+
| 0x01 (1 byte)    | 12-byte GCM IV     | Ciphertext + 128-bit GCM AuthTag |
+------------------+--------------------+----------------------------------+
  AAD per entry = "guardianlock.v1.<preference_key>" (UTF-8)
```

- **No torn reads:** All preferences—including `PinMaterial(hash, salt, iterations, pinLength)`, `lockedApps`, `LockoutState`, `RelockPolicy`, and UX flags—live in a single immutable `LockConfigSnapshot` published via `StateFlow`.
- **Single-threaded differential persistence:** Concurrent in-memory edits update `_state` atomically under `stateLock`, coalesce burst writes lock-free, and encrypt/write **only changed keys** under a single coroutine `Mutex`.
- **Corruption recovery without silent amnesia:** If AEAD verification fails while credential-encrypted storage is unlocked (`UserManager.isUserUnlocked`), `SecureConfigStore` retries once (for transient Binder glitches), resets the Keystore alias + DataStore, and flags `storageWasReset = true` so `PinSetupActivity` informs the user explicitly.

---

## 4. 120Hz Custom Views & Accessibility

- **`LiquidGlassTabBar`:** Pre-allocates all `LinearGradient`/`RadialGradient` shaders in `onSizeChanged`, caches rounded `Path` geometry across static-indicator shimmer ticks, and exposes virtual tab nodes through `ExploreByTouchHelper` for TalkBack.
- **`PremiumToggle`:** Spring-physics thumb (`SpringAnimation`) with velocity handoff on fling and native `android.widget.Switch` accessibility role + `performClick()` support.
- **`WelcomeAnimationView`:** Attaches `LAYER_TYPE_HARDWARE` strictly during playback and releases it (`LAYER_TYPE_NONE`) immediately afterward to avoid holding ~10 MB of idle GPU texture memory in the long-lived `AccessibilityService`. Honors `ValueAnimator.areAnimatorsEnabled()` (Reduce Motion).
