plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.spotless)
}

spotless {
    val ktlintOverrides = mapOf(
        "ktlint_code_style" to "android_studio",
        "ij_kotlin_imports_layout" to "*",
        "ktlint_function_naming_ignore_when_annotated_with" to "Test",
        "ktlint_standard_max-line-length" to "disabled",
        "ktlint_standard_argument-list-wrapping" to "disabled",
        "ktlint_standard_parameter-list-wrapping" to "disabled",
        "ktlint_standard_chain-wrapping" to "disabled",
        "ktlint_standard_multiline-expression-wrapping" to "disabled",
        "ktlint_standard_function-signature" to "disabled",
        "ktlint_standard_string-template-indent" to "disabled",
        "ktlint_standard_trailing-comma-on-declaration-site" to "disabled",
        "ktlint_standard_trailing-comma-on-call-site" to "disabled",
        "ktlint_standard_backing-property-naming" to "disabled",
        "ij_kotlin_allow_trailing_comma" to "true",
        "ij_kotlin_allow_trailing_comma_on_call_site" to "true",
    )

    kotlin {
        target("app/src/**/*.kt")
        ktlint("1.5.0").editorConfigOverride(ktlintOverrides)
        trimTrailingWhitespace()
        endWithNewline()
    }

    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts")
        ktlint("1.5.0").editorConfigOverride(ktlintOverrides)
        trimTrailingWhitespace()
        endWithNewline()
    }
}
