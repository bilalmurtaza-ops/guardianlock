package com.guardianlock.app.service

/**
 * Dynamically resolved OS-role packages used to recognize launchers, keyboards,
 * voice assistants, autofill providers, and dialers across OEM Android builds.
 */
data class SystemRolePackages(
    val launchers: Set<String> = emptySet(),
    val imes: Set<String> = emptySet(),
    val assistants: Set<String> = emptySet(),
    val autofillServices: Set<String> = emptySet(),
    val dialers: Set<String> = emptySet(),
) {
    companion object {
        val EMPTY = SystemRolePackages()
    }
}
