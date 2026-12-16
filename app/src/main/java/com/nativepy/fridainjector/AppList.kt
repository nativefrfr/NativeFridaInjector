package com.nativepy.fridainjector

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

data class InstalledApp(val label: String, val packageName: String, val icon: ImageBitmap?)

/**
 * Enumerate installed apps locally (the app holds QUERY_ALL_PACKAGES) so the browser
 * works without a live ADB connection. [launchableOnly] = only apps with a launcher icon.
 */
fun loadApps(context: Context, launchableOnly: Boolean): List<InstalledApp> {
    val pm = context.packageManager
    val packages: List<String> = if (launchableOnly) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.distinct()
    } else {
        pm.getInstalledApplications(0).map { it.packageName }
    }
    return packages.mapNotNull { appInfo(context, it) }.sortedBy { it.label.lowercase() }
}

/** Load one app's label + icon, or null if it isn't installed. */
fun appInfo(context: Context, pkg: String): InstalledApp? = runCatching {
    val pm = context.packageManager
    val info = pm.getApplicationInfo(pkg, 0)
    val icon = runCatching { pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    InstalledApp(pm.getApplicationLabel(info).toString(), pkg, icon)
}.getOrNull()
