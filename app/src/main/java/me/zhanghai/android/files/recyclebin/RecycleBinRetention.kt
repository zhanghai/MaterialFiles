/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import java8.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

object RecycleBinRetention {
    const val DEFAULT_RETENTION_DAYS = 30
    const val NEVER_EXPIRE_DAYS = 0

    private val MILLIS_PER_DAY = TimeUnit.DAYS.toMillis(1)

    fun parseRetentionDays(value: String?): Int =
        value?.toIntOrNull()?.takeIf { it >= 0 } ?: DEFAULT_RETENTION_DAYS

    fun isExpired(
        deletedAtMillis: Long,
        retentionDays: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (retentionDays <= NEVER_EXPIRE_DAYS) {
            return false
        }
        val expiresAtMillis = deletedAtMillis + retentionDays * MILLIS_PER_DAY
        return nowMillis >= expiresAtMillis
    }

    fun remainingDays(
        deletedAtMillis: Long,
        retentionDays: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        if (retentionDays <= NEVER_EXPIRE_DAYS) {
            return -1
        }
        val expiresAtMillis = deletedAtMillis + retentionDays * MILLIS_PER_DAY
        val remainingMillis = expiresAtMillis - nowMillis
        if (remainingMillis <= 0L) {
            return 0
        }
        return ceil(remainingMillis.toDouble() / MILLIS_PER_DAY).toInt()
    }

    fun resolveNonConflictingPath(targetPath: Path, exists: (Path) -> Boolean): Path {
        if (!exists(targetPath)) {
            return targetPath
        }
        val parent = targetPath.parent ?: return targetPath
        val fileName = targetPath.fileName?.toString() ?: return targetPath
        val dotIndex = fileName.lastIndexOf('.')
        val hasExtension = dotIndex > 0 && dotIndex < fileName.length - 1
        val baseName = if (hasExtension) fileName.substring(0, dotIndex) else fileName
        val extension = if (hasExtension) fileName.substring(dotIndex) else ""
        var index = 1
        while (true) {
            val candidateName = "$baseName ($index)$extension"
            val candidate = parent.resolve(candidateName)
            if (!exists(candidate)) {
                return candidate
            }
            index++
        }
    }
}
