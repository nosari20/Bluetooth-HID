package com.fnosari.bluetoothhid.utils

import android.content.Context
import java.io.File

fun isRootDetected(context: Context): Boolean = RootDetector.isRooted(
    System.getenv("PATH"),
    { File(it).exists() },
    { pkg -> runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess },
)
