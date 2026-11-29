/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.MediaPlayerFragmentBinding
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableListParceler
import me.zhanghai.android.files.util.args

class MediaPlayerFragment : Fragment() {
    private val args by args<Args>()

    private lateinit var binding: MediaPlayerFragmentBinding

    private var service: MediaPlayerService? = null
    private var isBound = false
    private var state: MediaPlayerService.State? = null

    private var isTrackingSeekBar = false
    private var titlePosition = -1
    private var hasSeenPlaylist = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as? MediaPlayerService.LocalBinder)?.service ?: return
            this@MediaPlayerFragment.service = service
            service.setListener(::onStateChanged)
            // Attach our video layout to the player owned by the service, so that video can render
            // here while audio keeps playing in the background.
            service.attachViews(binding.videoLayout)
            service.setUiActive(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            // Audio is started through startForegroundService() so that it keeps running after
            // this binding goes away; video is only rendered here and only started while this UI
            // is alive.
            if (args.isVideo.getOrElse(args.position) { false } &&
                (service.playlist != args.paths || service.state.position != args.position)) {
                service.play(args.paths, args.isVideo.toList(), args.position)
            }
            onStateChanged(service.state)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            state = null
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        MediaPlayerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.tapView.setOnClickListener {
            binding.controls.isVisible = !binding.controls.isVisible
        }
        binding.playPauseButton.setOnClickListener { service?.togglePlayPause() }
        binding.previousButton.setOnClickListener { service?.playPrevious() }
        binding.nextButton.setOnClickListener { service?.playNext() }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.currentTime.text = formatDuration(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isTrackingSeekBar = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isTrackingSeekBar = false
                service?.seekTo(seekBar.progress.toLong())
            }
        })
        // The controls are at the bottom of an edge-to-edge window, so keep them above the system
        // navigation bar. Use relative padding so that the start/end padding from the layout is
        // preserved in RTL.
        val paddingStart = binding.controls.paddingStart
        val paddingTop = binding.controls.paddingTop
        val paddingEnd = binding.controls.paddingEnd
        val paddingBottom = binding.controls.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.controls) { controls, insets ->
            val bottomInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            controls.setPaddingRelative(
                paddingStart, paddingTop, paddingEnd, paddingBottom + bottomInset
            )
            insets
        }
        binding.playPauseButton.setImageResource(R.drawable.play_icon_white_24dp)
        binding.playPauseButton.setContentDescription(getString(R.string.media_player_play))
        binding.previousButton.isEnabled = false
        binding.nextButton.isEnabled = false
        binding.currentTime.text = formatDuration(0L)
        binding.totalTime.text = formatDuration(0L)
        args.paths.getOrNull(args.position)?.let {
            requireActivity().title = it.fileName.toString()
            titlePosition = args.position
        }

        // Start audio as a foreground service, so that closing this screen doesn't stop it.
        if (!args.isVideo.getOrElse(args.position) { false }) {
            ensureNotificationPermission()
            MediaPlayerService.start(
                requireContext(), args.paths, args.isVideo.toList(), args.position
            )
        }
        isBound = requireContext().bindService(
            Intent(requireContext(), MediaPlayerService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onResume() {
        super.onResume()

        service?.setUiActive(true)
    }

    override fun onPause() {
        // Audio keeps playing while we are in the background, but video pauses as before.
        service?.setUiActive(false)
        val isVideo = state?.isVideo ?: args.isVideo.getOrElse(args.position) { false }
        if (isVideo) {
            service?.pause()
        }

        super.onPause()
    }

    override fun onDestroyView() {
        service?.setListener(null)
        service?.detachViews()
        service = null
        state = null
        if (isBound) {
            context?.unbindService(serviceConnection)
            isBound = false
        }

        super.onDestroyView()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return
        }
        if (ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    private fun onStateChanged(state: MediaPlayerService.State) {
        this.state = state

        if (service?.playlist.isNullOrEmpty()) {
            // Playback was stopped, e.g. from the notification, so there is nothing left to show
            // here. Only do this if we ever had a playlist, as the service is bound before its
            // start intent has been handled when opening this screen.
            if (hasSeenPlaylist) {
                activity?.finish()
            }
            return
        }
        hasSeenPlaylist = true

        binding.playPauseButton.setImageResource(
            if (state.isPlaying) R.drawable.pause_icon_white_24dp else R.drawable.play_icon_white_24dp
        )
        binding.playPauseButton.setContentDescription(
            getString(if (state.isPlaying) R.string.media_player_pause else R.string.media_player_play)
        )
        binding.previousButton.isEnabled = state.position > 0
        binding.nextButton.isEnabled = state.position < args.paths.lastIndex
        // onStateChanged() also runs for every position update, so only touch the window title
        // when the track actually changed.
        if (state.position != titlePosition) {
            args.paths.getOrNull(state.position)?.let {
                requireActivity().title = it.fileName.toString()
                titlePosition = state.position
            }
        }

        if (state.length > 0) {
            binding.seekBar.max = state.length.toInt()
            binding.totalTime.text = formatDuration(state.length)
        } else {
            binding.seekBar.max = 0
            binding.totalTime.text = formatDuration(0L)
        }
        if (!isTrackingSeekBar) {
            val time = state.time.coerceAtLeast(0L)
            binding.seekBar.progress = time.toInt()
            binding.currentTime.text = formatDuration(time)
        }
        // Only keep the screen on while a video is playing; audio is meant to continue with the
        // screen off.
        binding.root.keepScreenOn = state.isPlaying && state.isVideo
    }

    private fun formatDuration(milliseconds: Long): String =
        DateUtils.formatElapsedTime(milliseconds / 1000)

    @Parcelize
    class Args(
        val paths: @WriteWith<ParcelableListParceler> List<Path>,
        val isVideo: BooleanArray,
        val position: Int
    ) : ParcelableArgs
}
