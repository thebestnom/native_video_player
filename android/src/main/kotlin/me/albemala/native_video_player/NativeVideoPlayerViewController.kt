package me.albemala.native_video_player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.platform.PlatformView
import me.albemala.native_video_player.platform_interface.*

@OptIn(UnstableApi::class)
class NativeVideoPlayerViewController(
    messenger: BinaryMessenger,
    viewId: Int,
    context: Context,
    private val api: NativeVideoPlayerApi = NativeVideoPlayerApi(messenger, viewId),
    private val dataSourceFactory: ((Map<String, String>) -> DataSource.Factory)? = null,
) : PlatformView,
    NativeVideoPlayerApiDelegate,
    Player.Listener,
    AnalyticsListener {

    private val player: ExoPlayer
    private val view: TextureView
    private val container: FrameLayout
    private val aspectRatioLayout: AspectRatioFrameLayout

    private val positionUpdateHandler = Handler(Looper.getMainLooper())
    private var positionUpdateRunnable: Runnable? = null
    private var lastPosition = -1L
    private var pendingFrameResult: io.flutter.plugin.common.MethodChannel.Result? = null
    private var pendingFrameSurfaceDetached = false
    private var pendingFrameSeekProcessed = false
    private var pendingFrameTimeout: Runnable? = null

    init {
        api.delegate = this
        player = ExoPlayer.Builder(context).build()
        Log.d(TAG, "[$viewId] created player=${player.hashCode()}")
        player.addListener(this)
        player.addAnalyticsListener(this)

        view = TextureView(context)
        // Start hidden. Motion Photo players are revealed only after a seeked frame
        // has been rendered to a freshly attached output surface.
        view.alpha = 0f
        view.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        player.setVideoTextureView(view)

        aspectRatioLayout = AspectRatioFrameLayout(context)
        // Keep the TextureView attached and visible while the still photo overlays it.
        // Hiding the layout until onVideoSizeChanged can prevent the first frame
        // from being rendered on some Android TextureView implementations.
        aspectRatioLayout.visibility = View.VISIBLE
        aspectRatioLayout.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        )
        aspectRatioLayout.addView(view)

        container = FrameLayout(context)
        container.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        container.addView(aspectRatioLayout)
    }

    override fun getView(): View {
        return container
    }

    override fun dispose() {
        Log.d(TAG, "[${player.hashCode()}] dispose position=${player.currentPosition} state=${player.playbackState}")
        player.removeListener(this)
        player.removeAnalyticsListener(this)
        stopPositionUpdates()
        api.dispose()
        pendingFrameTimeout?.let { positionUpdateHandler.removeCallbacks(it) }
        pendingFrameResult?.error("cancelled", "Video view disposed", null)
        pendingFrameResult = null
        player.release()
    }

    override fun loadVideoSource(videoSource: VideoSource) {
        Log.d(TAG, "[${player.hashCode()}] load source type=${videoSource.type} path=${videoSource.path}")
        val mediaItem = MediaItem.fromUri(videoSource.path)
        when (videoSource.type) {
            VideoSourceType.Asset, VideoSourceType.File -> player.setMediaItem(mediaItem)
            VideoSourceType.Network -> {
                val dataSource = dataSourceFactory?.invoke(videoSource.headers)
                    ?: DefaultHttpDataSource.Factory().setDefaultRequestProperties(videoSource.headers)
                val mediaSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(mediaItem)
                player.setMediaSource(mediaSource)
            }
        }
        player.prepare()
    }

    override fun getVideoInfo(): VideoInfo {
        val videoSize = player.videoSize
        return VideoInfo(videoSize.height.toLong(), videoSize.width.toLong(), player.duration)
    }

    override fun getPlaybackPosition(): Long {
        return player.currentPosition
    }

    override fun play() {
        Log.d(TAG, "[${player.hashCode()}] play position=${player.currentPosition} state=${player.playbackState}")
        player.play()
    }

    override fun pause() {
        Log.d(TAG, "[${player.hashCode()}] pause position=${player.currentPosition}")
        player.pause()
    }

    override fun stop() {
        player.stop()
    }

    override fun isPlaying(): Boolean {
        return player.isPlaying
    }

    override fun seekTo(position: Int) {
        player.seekTo(position.toLong())
    }

    override fun seekToAndWaitForFrame(position: Int, result: io.flutter.plugin.common.MethodChannel.Result) {
        Log.d(TAG, "[${player.hashCode()}] seekAndWait requestedMs=$position currentMs=${player.currentPosition} state=${player.playbackState}")
        pendingFrameResult?.error("superseded", "A newer seek replaced this request", null)
        pendingFrameTimeout?.let { positionUpdateHandler.removeCallbacks(it) }
        // Detach the output while seeking. Reattaching it only after the
        // seek discontinuity makes onRenderedFirstFrame refer to the target
        // frame, rather than the stale frame from before the seek.
        view.alpha = 0f
        player.clearVideoTextureView(view)
        pendingFrameSurfaceDetached = true
        pendingFrameSeekProcessed = false
        pendingFrameResult = result
        val timeout = Runnable {
            val pending = pendingFrameResult ?: return@Runnable
            pendingFrameResult = null
            pendingFrameTimeout = null
            pending.error("frame_timeout", "Timed out waiting for the seeked video frame", null)
        }
        pendingFrameTimeout = timeout
        positionUpdateHandler.postDelayed(timeout, 3000L)
        player.seekTo(position.toLong())
    }

    override fun setVideoOutputVisible(visible: Boolean) {
        view.alpha = if (visible) 1f else 0f
    }

    override fun setPlaybackSpeed(speed: Double) {
        player.setPlaybackSpeed(speed.toFloat())
    }

    override fun setVolume(volume: Double) {
        player.volume = volume.toFloat()
    }

    override fun setLoop(loop: Boolean) {
        player.repeatMode = if (loop) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
    }

    override fun onPlaybackStateChanged(@Player.State state: Int) {
        Log.d(TAG, "[${player.hashCode()}] playbackState=$state position=${player.currentPosition}")
        if (state == Player.STATE_READY) {
            api.onPlaybackReady()
            startPositionUpdates()
        }

        if (state == Player.STATE_ENDED) {
            return api.onPlaybackEnded()
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        Log.d(TAG, "[${player.hashCode()}] discontinuity reason=$reason old=${oldPosition.positionMs} new=${newPosition.positionMs}")
        if (reason == Player.DISCONTINUITY_REASON_SEEK && pendingFrameResult != null) {
            pendingFrameSeekProcessed = true
            if (pendingFrameSurfaceDetached) {
                pendingFrameSurfaceDetached = false
                Log.d(TAG, "[${player.hashCode()}] seek processed; attaching output at ${newPosition.positionMs}ms")
                player.setVideoTextureView(view)
            }
        }
    }

    override fun onRenderedFirstFrame(
        eventTime: AnalyticsListener.EventTime,
        output: Any,
        renderTimeMs: Long
    ) {
        Log.d(TAG, "[${player.hashCode()}] first frame rendered")
        api.onRenderedFirstFrame()
        val pending = pendingFrameResult
        if (pending != null && pendingFrameSeekProcessed) {
            // This callback is emitted by Media3 only after a frame has actually
            // been rendered to the newly attached TextureView output.
            view.alpha = 1f
            pendingFrameResult = null
            pendingFrameTimeout?.let { positionUpdateHandler.removeCallbacks(it) }
            pendingFrameTimeout = null
            Log.d(TAG, "[${player.hashCode()}] revealed texture after seeked frame render")
            pending.success(null)
        }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        Log.d(TAG, "[${player.hashCode()}] videoSize=${videoSize.width}x${videoSize.height}")
        if (videoSize.height <= 0) return
        aspectRatioLayout.setAspectRatio(
            (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
        )
        if (aspectRatioLayout.visibility != View.VISIBLE) {
            aspectRatioLayout.post { aspectRatioLayout.visibility = View.VISIBLE }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        Log.e(TAG, "[${player.hashCode()}] playback error", error)
        if (error.cause == null) {
            api.onError(Error("Unknown playback error occurred"))
        } else {
            api.onError(error.cause as Throwable)
        }
    }

    private fun startPositionUpdates() {
        stopPositionUpdates()
        positionUpdateRunnable = object : Runnable {
            override fun run() {
                val position = player.currentPosition
                if (lastPosition != position) {
                    lastPosition = position
                    api.onPlaybackPositionChanged(position)
                }
                positionUpdateHandler.postDelayed(this, 8L)
            }
        }
        positionUpdateHandler.post(positionUpdateRunnable!!)
    }

    private fun stopPositionUpdates() {
        positionUpdateRunnable?.let {
            positionUpdateHandler.removeCallbacks(it)
            positionUpdateRunnable = null
        }
    }

    private companion object {
        const val TAG = "MotionPhotoPlayer"
    }
}
