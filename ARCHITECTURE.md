# Architecture Overview

GuardianLock separates Android framework integration from core security, classification, and session routing so every invariant can be verified deterministically in fast JVM unit tests.

---

## 1. Layered Module Structure

| Package | Responsibility | Framework Coupling |
|---|---|---|
| `com.guardianlock.app.security` | PBKDF2 hashing, Keystore AES-GCM AEAD, lockout escalation, PIN validation, monotonic clock, session unlock store | Pure JVM (`Clock` & `AeadCipher` interfaces; Android implementations isolated) |
| `com.guardianlock.app.data` | Encrypted Preferences DataStore, atomic `LockConfigSnapshot` state publishing, mutated icon/label `LruCache` | Jetpack DataStore + `AppMetadataCache` |
| `com.guardianlock.app.service` | `LockAccessibilityService`, `AppLockService` fallback, `ForegroundSessionEngine`, `PackageClassifier`, `PermissionChecker` | Engine & Classifier are 100% pure JVM |
| `com.guardianlock.app.receiver` | `BootReceiver` (`BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED`), `AdminReceiver` | Android broadcast boundary (`goAsync()`) |
| `com.guardianlock.app.ui` | ViewBinding activities/fragments, `PinSetupViewModel`, `LockOverlayController`, `PinPadController`, 120Hz custom Canvas views | ViewBinding + Android Accessibility semantics |

---

## 2. Dual-Channel Foreground Detection & Session State Machine

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> LockedPrompt: REGULAR_APP in lockedApps\n& !isUnlocked()
    LockedPrompt --> Unlocked: PIN verified\n(PinPadController)
    Unlocked --> TransientOverlay: TRANSIENT_OVERLAY\n(Circle to Search / Lens / Gemini)
    TransientOverlay --> Unlocked: Overlay dismissed\n(within 700ms settle window)
    TransientOverlay --> LockedPrompt: User jumps directly\nto DIFFERENT locked app
    Unlocked --> LauncherGrace: LAUNCHER window\n(350ms grace starts)
    LauncherGrace --> TransientOverlay: Nav-bar long press\nstarts Circle to Search\n(cancels grace lock!)
    LauncherGrace --> Idle: Grace expires &\napp not visible\n(apply RelockPolicy)
    Unlocked --> Idle: ACTION_SCREEN_OFF\n(immediate lockAll())
    LockedPrompt --> Idle: Back / Home pressed\nor screen off
```

### Multi-Window & Transient Overlay Resolution

On Android 14–17 OEM skins (such as Samsung One UI and Pixel Launcher), long-pressing the navigation bar for **Circle to Search** or **Song Search** triggers a race:
1. The system launcher briefly emits a `TYPE_WINDOW_STATE_CHANGED` event.
2. Google's `OmnientActivity` / `SoundSearchActivity` attaches over the screen, temporarily hiding the app underneath inside `AccessibilityService.windows`.

`ForegroundSessionEngine` handles both without flashing false locks or breaking protection:
- **Grace deferral (`350ms`):** Launcher transitions schedule `ScheduleLauncherLock(350ms)` instead of locking immediately. If a `TRANSIENT_OVERLAY` arrives within `350ms`, the pending launcher lock is cancelled.
- **Settle window (`700ms`):** When a transient overlay closes, transitional empty window snapshots are ignored and only an explicit switch to a *different* locked app triggers a prompt.
- **Active lock screen protection:** A launcher flash during a transient overlay never dispatches `DismissOverlay` if a lock screen is already covering an app.
- **Split-Screen / Pop-up View:** `LockAccessibilityService.inspectWindows()` collects all visible `TYPE_APPLICATION` windows (filtering IMEs dynamically via `InputMethodManager`), so unlocked split-screen apps remain unlocked while visible and re-lock uniformly via `retainOnlyUnlocked()` once dismissed or sent Home.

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
- **Single-threaded persistence convergence:** Concurrent in-memory edits update `_state` atomically under `stateLock` and converge onto disk under a single coroutine `Mutex`.
- **Corruption recovery without silent amnesia:** If AEAD verification fails while credential-encrypted storage is unlocked (`UserManager.isUserUnlocked`), `SecureConfigStore` retries once (for transient Binder glitches), resets the Keystore alias + DataStore, and flags `storageWasReset = true` so `PinSetupActivity` informs the user explicitly.

---

## 4. 120Hz Custom Views & Accessibility

- **`LiquidGlassTabBar`:** Pre-allocates all `LinearGradient`/`RadialGradient` shaders in `onSizeChanged` with zero per-frame allocations inside `onDraw`, and exposes virtual tab nodes through `ExploreByTouchHelper` for TalkBack.
- **`PremiumToggle`:** Spring-physics thumb (`SpringAnimation`) with velocity handoff on fling and native `android.widget.Switch` accessibility role + `performClick()` support.
- **`WelcomeAnimationView`:** Attaches `LAYER_TYPE_HARDWARE` strictly during playback and releases it (`LAYER_TYPE_NONE`) immediately afterward to avoid holding ~10 MB of idle GPU texture memory in the long-lived `AccessibilityService`. Honors `ValueAnimator.areAnimatorsEnabled()` (Reduce Motion).
