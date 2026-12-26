/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class RecycleBinItem(
    val id: String,
    val originalPath: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val deletedAtMillis: Long
) : Parcelable
