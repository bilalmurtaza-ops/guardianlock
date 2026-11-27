-keep class com.guardianlock.app.GuardianLockApp { *; }
-keep class com.guardianlock.app.receiver.AdminReceiver { *; }
-keep class com.guardianlock.app.service.LockAccessibilityService { *; }
-keep class com.guardianlock.app.receiver.BootReceiver { *; }
-keep class com.guardianlock.app.service.AppLockService { *; }
-keep class com.guardianlock.app.ui.LiquidGlassTabBar { *; }
-keep class com.guardianlock.app.ui.PremiumToggle { *; }
-keep class com.guardianlock.app.ui.WelcomeAnimationView { *; }

# Tink (via androidx.security:security-crypto) references compile-only JSR-305 annotations
-dontwarn javax.annotation.**
