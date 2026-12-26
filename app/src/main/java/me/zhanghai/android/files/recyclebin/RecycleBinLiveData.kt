/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.AsyncTask
import androidx.lifecycle.MediatorLiveData
import me.zhanghai.android.files.settings.Settings

object RecycleBinLiveData : MediatorLiveData<List<RecycleBinItem>>() {
    init {
        postValue(emptyList())
        addSource(Settings.RECYCLE_BIN_RETENTION_DAYS) {
            refreshAsync()
        }
    }

    override fun onActive() {
        super.onActive()
        refreshAsync()
    }

    fun refreshAsync() {
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            postValue(RecycleBin.loadItems(purgeExpired = true))
        }
    }

    fun postRefresh() {
        if (hasActiveObservers()) {
            refreshAsync()
        }
    }
}
