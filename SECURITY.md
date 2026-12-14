# Security Model & Threat Analysis

GuardianLock is engineered to apply defense-in-depth within the Android user-space application sandbox. This document specifies the implemented security controls and sets out an honest threat model, including platform boundaries that cannot be enforced without root or MDM Device Owner privileges.

---

## 1. PIN Cryptography & Memory Hygiene

- **Algorithm:** `PBKDF2WithHmacSHA256` (`CryptoManager`).
- **Work factor:** `210,000` iterations (256-bit derived key, OWASP 2023+ baseline).
- **Salt:** 32 bytes generated per PIN via a shared `java.security.SecureRandom`.
- **Comparison:** Constant-time `MessageDigest.isEqual` to mitigate timing side channels.
- **Upgrades without breakage:** Stored `PinMaterial` embeds `(pinLength, iterations, salt, hash)`. Legacy `120,000`-iteration hashes verify normally and are transparently rehashed to `210,000` iterations on the next successful verification.
- **Buffer hygiene:** Password specs (`PBEKeySpec.clearPassword()`), temporary `CharArray` buffers, derived hashes, `PinPadController` entry buffers, and `PinSetupViewModel` staging arrays are explicitly zeroed in `finally` blocks / `onCleared()`.
- **PIN length & weak-PIN advisory:** Supports 4- and 6-digit PINs (`PinValidator`) and warns non-blockingly against trivial sequences (`0000`, `1234`, `654321`, `2580`, etc.) during creation.

---

## 2. Encrypted Storage at Rest

- **Cipher:** Native `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit key, 128-bit authentication tag, Keystore-generated 12-byte IV).
- **Hardware backing:** Requests StrongBox Keymaster on API 28+ devices that advertise `PackageManager.FEATURE_STRONGBOX_KEYSTORE`, gracefully falling back to TEE hardware Keystore.
- **Domain separation:** Every DataStore key binds its key name as Associated Authenticated Data (`"guardianlock.v1.<keyName>"`), preventing cross-key ciphertext-swap attacks.
- **Backup exclusion:** `android:allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml` exclude both legacy preference files and Jetpack DataStore protobuf files from cloud backups and device transfers.

---

## 3. Brute-Force Protection (`LockoutManager`)

| Consecutive Failed Attempts | Cooldown Duration |
|---|---|
| 1 – 4 | None (remaining count displayed) |
| 5 – 7 | 30 seconds |
| 8 – 9 | 2 minutes |
| 10 – 14 | 5 minutes |
| 15+ | 15 minutes |

- **Wall-clock tamper immunity:** Active cooldown deadlines are tracked against `SystemClock.elapsedRealtime()` rather than `System.currentTimeMillis()`. Advancing or rewinding the system clock has no effect.
- **Reboot immunity:** `Settings.Global.BOOT_COUNT` is persisted alongside the active lockout duration. Rebooting during a cooldown forces waiting the active cooldown against the new boot's monotonic uptime.

---

## 4. Platform & UI Hardening

- **`FLAG_SECURE`:** Set on `PinSetupActivity`, `MainActivity`, `LockScreenActivity`, and `LockOverlayController` to block screenshots, screen recording, and OS Recents task thumbnails.
- **Zero `Bundle` PIN serialization:** `PinSetupViewModel` keeps the unconfirmed PIN in process memory across rotation/multi-window resizes rather than writing plaintext into `onSaveInstanceState`.
- **Keyboard & Autofill isolation:** All PIN `EditText` fields in `AuthFragment` disable Autofill (`importantForAutofill="no"`), disable personalized keyboard learning (`flagNoPersonalizedLearning`), and clear text buffers in `onStop()`.
- **Self-lock Recents gate:** `MainActivity` gates inflation in `onCreate()` and `onStart()`, revokes `isSelfUnlocked` on `onStop()` outside configuration changes, and limits permission-return bypasses to a single-use, 60-second monotonic TTL cleared immediately on screen-off or switching to other apps.

---

## 5. Why GuardianLock Is Strictly PIN-Only

Biometric authentication (`BiometricPrompt`) is intentionally excluded:
1. **Coercion resistance:** Device biometrics (fingerprint/face) can often be triggered while sleeping or under physical coercion without revealing knowledge.
2. **Independent secret domain:** GuardianLock protects specific apps even when a device owner shares their phone unlocked (or someone knows the device lockscreen). Separating app-lock authentication from device-enrolled biometrics prevents adding a second fingerprint in system Settings from silently unlocking GuardianLock.

---

## 6. Honest Threat Model & User-Space OS Limitations

### What GuardianLock Defends Against
- Casual physical access to an unlocked phone (handing a device to someone temporarily).
- Recents switcher previews, screen capture/recording of PIN entry, and autofill/keyboard telemetry harvesting.
- Quick switching races via launchers, Recents, Split Screen, Pop-up View, Picture-in-Picture, Circle to Search, Song Search, Gemini, Notification Shade / Direct Reply, or Autofill sheets (with immediate urgent yield for incoming calls and emergency/alarm screens without unlocking protected apps underneath).
- Cooldown bypasses via manual clock adjustment or rebooting.
- Casual uninstallation when Device Admin and Settings-locking are enabled.

### Out-of-Scope Threats (Standard Android User-Space Limits)
Without **root**, a custom ROM, or **Enterprise Device Owner (MDM)** provisioning, Android enforces hard security boundaries that apply to all Play-compatible user-space apps:
- **Android Safe Mode:** Booting into Safe Mode disables third-party Accessibility and background services.
- **ADB / Developer Options:** A holder with authorized USB/Wireless ADB access can revoke permissions or uninstall packages (`adb uninstall`).
- **Root / Physical Forensics:** On rooted or unlocked-bootloader devices, a privileged attacker can dump process memory (`UnlockTracker`) or kill system services directly.
- **Settings Force-Stop (if Settings is left unlocked):** Android prevents apps from intercepting the OS Force Stop action inside App Info unless `com.android.settings` itself is locked inside GuardianLock (GuardianLock displays a one-tap tip in the **Apps** tab for this).

---

## 7. Reporting a Vulnerability

If you discover a security flaw or lock bypass, please avoid disclosing exploit details in public issues until patched. Report privately via **GitHub Security Advisories** (`Security` tab → *Report a vulnerability*) with device model, Android API level, and reproduction steps.
