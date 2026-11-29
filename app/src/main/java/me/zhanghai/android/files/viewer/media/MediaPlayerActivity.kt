/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import java8.nio.file.Path
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.putArgs

class MediaPlayerActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            val paths = intent.extraPathList
            if (paths.isEmpty()) {
                finish()
                return
            }
            val isVideo = intent.getBooleanArrayExtra(EXTRA_IS_VIDEO)
                ?.takeIf { it.size == paths.size }
                ?: BooleanArray(paths.size)
            val position = intent.getIntExtra(EXTRA_POSITION, 0)
                .coerceIn(0, paths.lastIndex)
            val fragment = MediaPlayerFragment()
                .putArgs(MediaPlayerFragment.Args(paths, isVideo, position))
            supportFragmentManager.commit { add(android.R.id.content, fragment) }
        }
    }

    companion object {
        internal val EXTRA_POSITION = "${MediaPlayerActivity::class.java.name}.extra.POSITION"

        internal val EXTRA_IS_VIDEO = "${MediaPlayerActivity::class.java.name}.extra.IS_VIDEO"

        fun putExtras(
            intent: Intent,
            paths: List<Path>,
            isVideo: BooleanArray,
            position: Int
        ) {
            // All extra put here must be framework classes, or we may crash the resolver activity.
            intent.extraPathList = paths
            intent.putExtra(EXTRA_IS_VIDEO, isVideo)
            intent.putExtra(EXTRA_POSITION, position)
        }

        fun createIntent(path: Path): Intent =
            MediaPlayerActivity::class.createIntent()
                .apply { extraPath = path }
    }
}
