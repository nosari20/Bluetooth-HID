package com.fnosari.bluetoothhid.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootDetectorTest {
    @Test fun suInPath_isRooted() = assertTrue(RootDetector.isRooted("/foo:/bar", { it == "/bar/su" }, { false }))
    @Test fun suInKnownDir_isRooted() = assertTrue(RootDetector.isRooted(null, { it == "/debug_ramdisk/su" }, { false }))
    @Test fun managerInstalled_isRooted() = assertTrue(RootDetector.isRooted("/x", { false }, { it == "me.weishu.kernelsu" }))
    @Test fun nothing_notRooted() = assertFalse(RootDetector.isRooted("/system/bin:/vendor/bin", { false }, { false }))
    @Test fun emptyPathEntries_ignored() = assertFalse(RootDetector.isRooted("::", { it == "/su" }, { false }))
}
