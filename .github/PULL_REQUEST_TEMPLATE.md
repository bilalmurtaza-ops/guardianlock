## Summary
<!-- Briefly describe what this PR changes and why. -->

## Security & Privacy Checklist
- [ ] No plaintext PINs or secrets are logged, backed up, or serialized into `Bundle` state.
- [ ] All PIN hashing/verification runs off the main thread (`Dispatchers.Default`).
- [ ] `FLAG_SECURE` remains set on all sensitive screens and overlays.
- [ ] Threat-model or storage changes are reflected in `SECURITY.md` / `ARCHITECTURE.md` if applicable.

## Verification
- [ ] `./gradlew spotlessCheck`
- [ ] `./gradlew testDebugUnitTest jacocoTestDebugUnitTestReport`
- [ ] `./gradlew lintDebug` (0 warnings, 0 errors)
- [ ] `./gradlew assembleDebug assembleRelease`
