# Contributing to GuardianLock

Thank you for your interest in contributing to **GuardianLock**!

## Development Prerequisites

- **JDK 21** (required by Robolectric 4.18.1 for Android 17 / API 37 unit tests; bytecode targets Java/Kotlin 17).
- **Android SDK** with `compileSdk 37` (`platforms;android-37.0`) and `build-tools;37.0.0`.
- Gradle `9.3.1` via the committed wrapper (`./gradlew`).

## Local Verification Commands

Before opening a pull request, verify every CI gate passes locally:

```bash
# 1. Code formatting & import hygiene (Spotless + Ktlint)
./gradlew spotlessCheck

# 2. Pure-JVM & Robolectric tests + JaCoCo coverage report
./gradlew testDebugUnitTest jacocoTestDebugUnitTestReport

# 3. Strict Android Lint (0 warnings, 0 errors)
./gradlew lintDebug

# 4. Debug & R8-minified Release builds
./gradlew assembleDebug assembleRelease
```

To auto-format Kotlin and `.kts` files:

```bash
./gradlew spotlessApply
```

## Engineering Conventions

1. **Zero main-thread crypto or PackageManager IPC:** All PBKDF2 hashing/verification runs on `Dispatchers.Default`; DataStore and `PackageManager` enumeration run on `Dispatchers.IO`.
2. **Keep core security & routing pure-JVM:** New rules belong in `security/` or `service/ForegroundSessionEngine` / `PackageClassifier` with fast unit tests—avoid burying domain logic inside Activities or Services.
3. **Preserve `FLAG_SECURE` and autofill suppression:** Never remove `FLAG_SECURE`, `importantForAutofill="no"`, or `allowBackup="false"` on security surfaces.
4. **Update documentation:** Changes to crypto, lockout behavior, or permissions should update `SECURITY.md` or `ARCHITECTURE.md` accordingly.
