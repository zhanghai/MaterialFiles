/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.app.packageManager
import me.zhanghai.android.files.util.startActivitySafe

object Terminal {
    const val PACKAGE_TERMUX = "com.termux"
    private const val SERVICE_TERMUX = "com.termux.app.RunCommandService"
    const val PERMISSION_TERMUX_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    fun isTermuxInstalled(): Boolean =
        runCatching {
            packageManager.getPackageInfo(PACKAGE_TERMUX, 0)
        }.isSuccess

    fun hasTermuxPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION_TERMUX_RUN_COMMAND) ==
            PackageManager.PERMISSION_GRANTED

    fun openTermux(path: String, context: Context): Boolean {
        val intent = Intent("com.termux.RUN_COMMAND").apply {
            setClassName(PACKAGE_TERMUX, SERVICE_TERMUX)
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/login")
            putExtra("com.termux.RUN_COMMAND_WORKDIR", path)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        }
        return runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.isSuccess
    }

    fun openLegacy(path: String, context: Context) {
        val componentName =
            packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("*/*"), 0)
                .firstOrNull { it.activityInfo.name.endsWith(".TermHere") }?.activityInfo
                ?.let { ComponentName(it.packageName, it.name) }
                ?: ComponentName("jackpal.androidterm", "jackpal.androidterm.TermHere")
        val intent = Intent()
            .setComponent(componentName)
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(path))
        context.startActivitySafe(intent)
    }
}
