package com.fnosari.bluetoothhid.utils

/** Detects root without ever running `su`; callers supply the I/O functions. */
object RootDetector {
    val SU_DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/debug_ramdisk")
    val MANAGER_PACKAGES = listOf("com.topjohnwu.magisk", "me.weishu.kernelsu", "me.bmax.apatch")

    fun isRooted(
        path: String?,
        fileExists: (String) -> Boolean,
        packageInstalled: (String) -> Boolean,
    ): Boolean {
        val dirs = path.orEmpty().split(':').filter { it.isNotEmpty() } + SU_DIRS
        if (dirs.any { fileExists("$it/su") }) return true
        return MANAGER_PACKAGES.any(packageInstalled)
    }
}
