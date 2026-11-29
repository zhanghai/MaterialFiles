/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.FileNotFoundException
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.app.notificationManager
import me.zhanghai.android.files.compat.stopForegroundCompat
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.showToast
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

val mediaPlayerNotificationChannelTemplate =
    NotificationChannelTemplate(
        "media_player",
        R.string.notification_channel_media_player_name,
        NotificationManagerCompat.IMPORTANCE_LOW,
        descriptionRes = R.string.notification_channel_media_player_description,
        showBadge = false
    )

/**
 * Owns the VLC player and the playlist so that audio keeps playing while the player activity is
 * in the background, and so that the notification and the media session can control playback
 * without the UI. Video is rendered by attaching the video layout provided by the player activity.
 */
class MediaPlayerService : Service() {
    private lateinit var libVlc: LibVLC
    private lateinit var mediaPlayer: MediaPlayer
    private lateinit var mediaSession: MediaSession

    private var fileDescriptor: ParcelFileDescriptor? = null

    private var paths: List<Path> = emptyList()
    private var isVideoList: List<Boolean> = emptyList()
    private var position = 0

    private var isPlaying = false
    private var isPlayRequested = false
    private var isStarted = false
    private var hasEnded = false
    private var time = 0L
    private var length = 0L

    private var attachedLayout: VLCVideoLayout? = null

    private var isUiActive = true

    private var isForeground = false

    private var listener: ((State) -> Unit)? = null

    val playlist: List<Path>
        get() = paths

    val state: State
        get() = createState()

    private val binder = LocalBinder()

    override fun onCreate() {
        super.onCreate()

        libVlc = LibVLC(this)
        mediaPlayer = MediaPlayer(libVlc).apply {
            setEventListener(MediaPlayer.EventListener { event -> onPlayerEvent(event) })
        }
        mediaSession = MediaSession(this, MEDIA_SESSION_TAG).apply {
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    playOrResume()
                }

                override fun onPause() {
                    pause()
                }

                override fun onSkipToNext() {
                    playNext()
                }

                override fun onSkipToPrevious() {
                    playPrevious()
                }

                override fun onSeekTo(pos: Long) {
                    seekTo(pos)
                }

                override fun onStop() {
                    stopPlayback()
                }
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isStarted = true
        when (intent?.action) {
            ACTION_PLAY -> playFromIntent(intent)
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_PREVIOUS -> playPrevious()
            ACTION_NEXT -> playNext()
            ACTION_STOP -> stopPlayback()
            else -> {}
        }
        // A notification action may start us while we have no playlist, in which case there is
        // nothing to control.
        if (paths.isEmpty()) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onUnbind(intent: Intent): Boolean {
        // Playing audio is the only reason for this service to outlive the player UI, so keep
        // running in that case instead of being destroyed with the last binding. Use the play
        // request instead of the actual playback state, as playback may still be opening or
        // buffering at this point.
        if (paths.isEmpty() || isCurrentVideo() || !isPlayRequested) {
            stopPlayback()
        }
        return false
    }

    override fun onDestroy() {
        super.onDestroy()

        listener = null
        isPlaying = false
        hasEnded = false
        mediaSession.isActive = false
        mediaSession.release()
        mediaPlayer.setEventListener(null)
        mediaPlayer.stop()
        mediaPlayer.detachViews()
        mediaPlayer.release()
        libVlc.release()
        fileDescriptor?.close()
        fileDescriptor = null
        if (isForeground) {
            stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
    }

    inner class LocalBinder : Binder() {
        val service: MediaPlayerService
            get() = this@MediaPlayerService
    }

    fun setListener(listener: ((State) -> Unit)?) {
        this.listener = listener
    }

    fun play(paths: List<Path>, isVideo: List<Boolean>, position: Int) {
        if (paths.isEmpty()) {
            return
        }
        this.paths = paths
        isVideoList = if (isVideo.size == paths.size) {
            isVideo
        } else {
            List(paths.size) { false }
        }
        this.position = position.coerceIn(0, paths.lastIndex)
        playCurrent()
    }

    fun togglePlayPause() {
        if (mediaPlayer.isPlaying) {
            pause()
        } else {
            playOrResume()
        }
    }

    fun pause() {
        if (paths.isEmpty()) {
            return
        }
        // Pause even while playback is still opening or buffering, so that nothing starts playing
        // in the background.
        isPlayRequested = false
        mediaPlayer.pause()
    }

    fun playPrevious() {
        if (position == 0) {
            return
        }
        --position
        playCurrent()
    }

    fun playNext() {
        if (position >= paths.lastIndex) {
            return
        }
        ++position
        playCurrent()
    }

    fun seekTo(milliseconds: Long) {
        if (paths.isEmpty()) {
            return
        }
        val time = milliseconds.coerceAtLeast(0L)
        this.time = time
        mediaPlayer.setTime(time)
        notifyListener()
    }

    fun setUiActive(active: Boolean) {
        isUiActive = active
    }

    fun attachViews(layout: VLCVideoLayout) {
        if (attachedLayout === layout) {
            return
        }
        if (attachedLayout != null) {
            mediaPlayer.detachViews()
        }
        mediaPlayer.attachViews(layout, null, false, false)
        attachedLayout = layout
    }

    fun detachViews() {
        if (attachedLayout == null) {
            return
        }
        mediaPlayer.detachViews()
        attachedLayout = null
    }

    fun stopPlayback() {
        mediaPlayer.stop()
        fileDescriptor?.close()
        fileDescriptor = null
        paths = emptyList()
        isVideoList = emptyList()
        position = 0
        isPlaying = false
        isPlayRequested = false
        hasEnded = false
        time = 0L
        length = 0L
        notifyListener()
        // Drop the session as well, or system media controls keep a stale entry that can no
        // longer control anything.
        mediaSession.isActive = false
        if (isForeground) {
            stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        stopSelf()
    }

    private fun playFromIntent(intent: Intent) {
        val paths = intent.extraPathList
        if (paths.isEmpty()) {
            return
        }
        val isVideo = intent.getBooleanArrayExtra(MediaPlayerActivity.EXTRA_IS_VIDEO)
            ?.takeIf { it.size == paths.size }
            ?.toList()
            ?: List(paths.size) { false }
        val position = intent.getIntExtra(MediaPlayerActivity.EXTRA_POSITION, 0)
            .coerceIn(0, paths.lastIndex)
        if (this.paths != paths || this.position != position) {
            play(paths, isVideo, position)
        } else {
            // Already playing or paused on this item; only make sure we are a foreground service
            // again.
            updateNotification()
        }
    }

    private fun playOrResume() {
        if (paths.isEmpty() || mediaPlayer.isPlaying) {
            return
        }
        if (hasEnded) {
            // libVLC stays in the ended state after playback finishes, so rewind explicitly. If
            // the user seeked after the end, restart from the position they picked instead.
            val start = if (length > 0 && time >= length) 0L else time.coerceAtLeast(0L)
            mediaPlayer.setTime(start)
            hasEnded = false
        }
        mediaPlayer.play()
        isPlayRequested = true
    }

    private fun playCurrent() {
        mediaPlayer.stop()
        fileDescriptor?.close()
        fileDescriptor = null
        isPlaying = false
        isPlayRequested = false
        hasEnded = false
        time = 0L
        length = 0L
        notifyListener()
        // Let FileProvider serve the file so that this works for every storage, and pass the
        // descriptor to libVLC instead of relying on URI scheme support.
        val uri = paths[position].fileProviderUri
        val fileDescriptor = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (e: FileNotFoundException) {
            e.printStackTrace()
            null
        }
        if (fileDescriptor == null) {
            showToast(R.string.media_player_error)
            updateNotification()
            return
        }
        this.fileDescriptor = fileDescriptor
        val media = Media(libVlc, fileDescriptor.fileDescriptor)
        mediaPlayer.media = media
        media.release()
        mediaPlayer.play()
        isPlayRequested = true
        // A video item can only start playing while the player UI is visible and its layout is
        // attached; don't let it start playing audio in the background after auto-advancing to a
        // video.
        if (isCurrentVideo() && (!isUiActive || attachedLayout == null)) {
            isPlayRequested = false
            mediaPlayer.pause()
        }
        updateNotification()
        updateSession()
    }

    private fun onPlayerEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Playing -> {
                isPlaying = true
                hasEnded = false
                onStateUpdated()
            }

            MediaPlayer.Event.Paused,
            MediaPlayer.Event.Stopped -> {
                isPlaying = false
                isPlayRequested = false
                onStateUpdated()
            }

            MediaPlayer.Event.EndReached -> {
                if (position < paths.lastIndex) {
                    // Auto-advance to the next item of the playlist.
                    ++position
                    playCurrent()
                } else {
                    isPlaying = false
                    isPlayRequested = false
                    hasEnded = true
                    onStateUpdated()
                }
            }

            MediaPlayer.Event.TimeChanged -> {
                time = mediaPlayer.time
                notifyListener()
            }

            MediaPlayer.Event.LengthChanged -> {
                length = mediaPlayer.length
                notifyListener()
            }

            MediaPlayer.Event.EncounteredError -> {
                isPlaying = false
                isPlayRequested = false
                showToast(R.string.media_player_error)
                onStateUpdated()
            }
        }
    }

    private fun onStateUpdated() {
        notifyListener()
        updateNotification()
        updateSession()
    }

    private fun createState() = State(
        position,
        isCurrentVideo(),
        isPlaying,
        hasEnded,
        time,
        length
    )

    private fun notifyListener() {
        listener?.invoke(createState())
    }

    private fun isCurrentVideo(): Boolean = isVideoList.getOrElse(position) { false }

    private fun updateSession() {
        if (paths.isEmpty()) {
            return
        }
        mediaSession.isActive = true
        mediaSession.setMetadata(
            MediaMetadata.Builder()
                .putString(
                    MediaMetadata.METADATA_KEY_TITLE, paths[position].fileName.toString()
                )
                .build()
        )
        val playbackState = when {
            isPlaying -> PlaybackState.STATE_PLAYING
            hasEnded -> PlaybackState.STATE_STOPPED
            else -> PlaybackState.STATE_PAUSED
        }
        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP
                )
                .setState(playbackState, time, 1f)
                .build()
        )
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        if (paths.isEmpty()) {
            return
        }
        // Only audio playback is meant to continue in the background, so only audio is shown as a
        // foreground service with a notification.
        if (isCurrentVideo()) {
            if (isForeground) {
                stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
            }
            return
        }
        // Make sure we are actually started, as a bound-only service would be destroyed as soon as
        // the player UI goes away.
        if (!isStarted) {
            isStarted = true
            ContextCompat.startForegroundService(
                this, Intent(this, MediaPlayerService::class.java)
            )
        }
        val notification = createNotification()
        if (!isForeground) {
            startForeground(NotificationIds.MEDIA_PLAYER, notification)
            isForeground = true
        } else {
            notificationManager.notify(NotificationIds.MEDIA_PLAYER, notification)
        }
    }

    private fun createNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, mediaPlayerNotificationChannelTemplate.id)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setPriority(Notification.PRIORITY_LOW)
        }
        return builder
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle(paths[position].fileName.toString())
            .setContentIntent(createContentPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(
                createAction(
                    R.drawable.previous_icon_white_24dp, R.string.media_player_previous,
                    ACTION_PREVIOUS, REQUEST_CODE_PREVIOUS
                )
            )
            .addAction(
                if (isPlaying) {
                    createAction(
                        R.drawable.pause_icon_white_24dp, R.string.media_player_pause,
                        ACTION_TOGGLE, REQUEST_CODE_TOGGLE
                    )
                } else {
                    createAction(
                        R.drawable.play_icon_white_24dp, R.string.media_player_play,
                        ACTION_TOGGLE, REQUEST_CODE_TOGGLE
                    )
                }
            )
            .addAction(
                createAction(
                    R.drawable.next_icon_white_24dp, R.string.media_player_next,
                    ACTION_NEXT, REQUEST_CODE_NEXT
                )
            )
            .addAction(
                createAction(
                    R.drawable.stop_icon_white_24dp, R.string.media_player_stop,
                    ACTION_STOP, REQUEST_CODE_STOP
                )
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun createAction(
        iconRes: Int,
        titleRes: Int,
        action: String,
        requestCode: Int
    ): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(this, iconRes),
            getString(titleRes),
            createServicePendingIntent(action, requestCode)
        ).build()

    private fun createServicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MediaPlayerService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun createContentPendingIntent(): PendingIntent {
        val intent = MediaPlayerActivity.createIntent(paths[position])
        MediaPlayerActivity.putExtras(intent, paths, isVideoList.toBooleanArray(), position)
        return PendingIntent.getActivity(
            this,
            REQUEST_CODE_CONTENT,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    data class State(
        val position: Int,
        val isVideo: Boolean,
        val isPlaying: Boolean,
        val hasEnded: Boolean,
        val time: Long,
        val length: Long
    )

    companion object {
        const val ACTION_PLAY = "play"
        const val ACTION_TOGGLE = "toggle"
        const val ACTION_PREVIOUS = "previous"
        const val ACTION_NEXT = "next"
        const val ACTION_STOP = "stop"

        private const val MEDIA_SESSION_TAG = "MediaPlayerService"

        fun start(context: Context, paths: List<Path>, isVideo: List<Boolean>, position: Int) {
            val intent = Intent(context, MediaPlayerService::class.java)
                .setAction(ACTION_PLAY)
            MediaPlayerActivity.putExtras(intent, paths, isVideo.toBooleanArray(), position)
            ContextCompat.startForegroundService(context, intent)
        }

        private const val REQUEST_CODE_CONTENT = 0
        private const val REQUEST_CODE_PREVIOUS = 1
        private const val REQUEST_CODE_TOGGLE = 2
        private const val REQUEST_CODE_NEXT = 3
        private const val REQUEST_CODE_STOP = 4
    }
}
