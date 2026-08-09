package com.my.playerall

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PorterDuff
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.view.GestureDetectorCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.github.vkay94.dtpv.youtube.YouTubeOverlay
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout
import com.google.android.exoplayer2.ui.DefaultTimeBar
import com.google.android.exoplayer2.ui.TimeBar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.my.playerall.databinding.ActivityPlayerBinding
import com.my.playerall.databinding.BoosterBinding
import com.my.playerall.databinding.MoreFeaturesBinding
import com.my.playerall.databinding.SpeedDialogBinding
import java.text.DecimalFormat
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : AppCompatActivity(),
    AudioManager.OnAudioFocusChangeListener,
    GestureDetector.OnGestureListener {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var playPauseBtn: ImageButton
    private lateinit var fullScreenBtn: ImageButton
    private lateinit var videoTitle: TextView
    private lateinit var gestureDetectorCompat: GestureDetectorCompat

    private var player: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var audioFocusGranted = false

    private var minSwipeY = 0f
    private var minSwipeX = 0f

    private var currentVideoKey = ""
    private var userWantsPlayback = true

    companion object {
        var playerList: ArrayList<Video> = ArrayList()
        var position: Int = -1
        var pipStatus: Int = 0
        var nowPlayingId: String = ""

        private var repeat = false
        private var isFullscreen = false
        private var isLocked = false
        private var speed = 1.0f
        private var isSpeedChecked = false

        // Gesture state
        private var brightness = 7
        private var volume = 0

        // Playback position is stored per video instead of one global position.
        private val playbackPositions = mutableMapOf<String, Long>()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.playerActivityTheme)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        // Do not add system-bar padding to the main player container while
        // the player is intentionally running edge-to-edge.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            insets
        }

        videoTitle = findViewById(R.id.videoTitle)
        playPauseBtn = findViewById(R.id.playPauseBtn)
        fullScreenBtn = findViewById(R.id.fullScreenBtn)
        gestureDetectorCompat = GestureDetectorCompat(this, this)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        val initialBrightness = window.attributes.screenBrightness
        brightness = if (initialBrightness >= 0f) {
            (initialBrightness * 15f).roundToInt().coerceIn(0, 15)
        } else {
            7
        }

        try {
            val data = intent.data

            if (data != null) {
                openVideoFromUri(data)
            } else {
                initializeLayout()
                initializeBinding()
            }
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Unable to open video: ${e.message ?: "Unknown error"}",
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun openVideoFromUri(uri: Uri) {
        playerList = ArrayList()
        position = 0

        val title = getDisplayName(uri) ?: "Video"
        val video = Video(
            id = uri.toString(),
            title = title,
            duration = 0L,
            artUri = uri,
            path = uri.toString(),
            size = "",
            folderName = ""
        )

        playerList.add(video)
        initializeBinding()
        createPlayer()
    }

    private fun getDisplayName(uri: Uri): String? {
        return try {
            if (uri.scheme == "content") {
                contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index) else null
                    } else null
                }
            } else {
                uri.lastPathSegment
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun initializeLayout() {
        when (intent.getStringExtra("class")) {
            "AllVideos" -> {
                playerList = ArrayList(MainActivity.videoList)
                createPlayer()
            }

            "FolderActivity" -> {
                playerList = ArrayList(FoldersActivity.currentFolderVideos)
                createPlayer()
            }

            "SearchedVideos" -> {
                playerList = ArrayList(MainActivity.searchList)
                createPlayer()
            }

            "NowPlaying" -> {
                if (isPositionValid()) {
                    videoTitle.text = playerList[position].title
                    videoTitle.isSelected = true
                }

                doubleTapEnable()
                playVideo()
                playInFullscreen(isFullscreen)
                seekBarFeature()
            }

            else -> {
                if (!isPositionValid()) {
                    Toast.makeText(this, "No video selected.", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }

        updateRepeatButton()
    }

    private fun isPositionValid(): Boolean {
        return playerList.isNotEmpty() &&
            position >= 0 &&
            position < playerList.size
    }

    private fun initializeBinding() {
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener {
            finish()
        }

        playPauseBtn.setOnClickListener {
            if (player?.isPlaying == true) pauseVideo() else playVideo()
        }

        findViewById<ImageButton>(R.id.nextBtn).setOnClickListener {
            nextPrevVideo(isNext = true)
        }

        findViewById<ImageButton>(R.id.prevBtn).setOnClickListener {
            nextPrevVideo(isNext = false)
        }

        val repeatBtn = findViewById<ImageButton>(R.id.repeatBtn)
        repeatBtn.setOnClickListener {
            repeat = !repeat
            player?.repeatMode =
                if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            updateRepeatButton()
        }

        fullScreenBtn.setOnClickListener {
            isFullscreen = !isFullscreen
            playInFullscreen(isFullscreen)
        }

        binding.lockButton.setOnClickListener {
            isLocked = !isLocked

            if (isLocked) {
                binding.playerView.hideController()
                binding.playerView.useController = false
                binding.lockButton.setImageResource(R.drawable.close_lock_icon)
                binding.lockButton.setColorFilter(
                    ContextCompat.getColor(this, R.color.green),
                    PorterDuff.Mode.SRC_IN
                )
            } else {
                binding.playerView.useController = true
                binding.playerView.showController()
                binding.lockButton.setImageResource(R.drawable.lock_open_icon)
                binding.lockButton.setColorFilter(
                    ContextCompat.getColor(this, R.color.white),
                    PorterDuff.Mode.SRC_IN
                )
            }
        }

        binding.playerView.setControllerVisibilityListener {
            binding.lockButton.visibility =
                if (isLocked || binding.playerView.isControllerVisible) {
                    View.VISIBLE
                } else {
                    View.INVISIBLE
                }
        }

        findViewById<ImageButton>(R.id.moreFeaturesBtn).setOnClickListener {
            pauseVideo()

            val customDialog = LayoutInflater.from(this)
                .inflate(R.layout.more_features, binding.root, false)
            val bindingMF = MoreFeaturesBinding.bind(customDialog)

            val dialog = MaterialAlertDialogBuilder(this)
                .setView(customDialog)
                .setOnCancelListener { playVideo() }
                .setBackground(0x80000000.toInt().toDrawable())
                .create()

            dialog.show()

            bindingMF.audioBooster.setOnClickListener {
                dialog.dismiss()

                val customDialogB = LayoutInflater.from(this)
                    .inflate(R.layout.booster, binding.root, false)
                val bindingB = BoosterBinding.bind(customDialogB)

                val dialogB = MaterialAlertDialogBuilder(this)
                    .setView(customDialogB)
                    .setOnCancelListener { playVideo() }
                    .setPositiveButton("OK") { self, _ ->
                        try {
                            loudnessEnhancer?.setTargetGain(
                                bindingB.verticalBar.progress * 100
                            )
                        } catch (e: Exception) {
                            Toast.makeText(
                                this,
                                "Audio boost is not available on this device.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        self.dismiss()
                        playVideo()
                    }
                    .setBackground(0x80000000.toInt().toDrawable())
                    .create()

                dialogB.show()

                val currentGain = loudnessEnhancer?.targetGain?.toInt() ?: 0
                bindingB.verticalBar.progress = (currentGain / 100).coerceIn(0, 10)
                bindingB.progressText.text =
                    "Audio Boost\n\n${currentGain / 10} %"

                bindingB.verticalBar.setOnProgressChangeListener {
                    bindingB.progressText.text = "Audio Boost\n\n${it * 10} %"
                    try {
                        loudnessEnhancer?.setTargetGain(it * 100)
                    } catch (_: Exception) {
                    }
                }
            }

            bindingMF.speedBtn.setOnClickListener {
                dialog.dismiss()

                val customDialogS = LayoutInflater.from(this)
                    .inflate(R.layout.speed_dialog, binding.root, false)
                val bindingS = SpeedDialogBinding.bind(customDialogS)

                val dialogS = MaterialAlertDialogBuilder(this)
                    .setView(customDialogS)
                    .setCancelable(false)
                    .setPositiveButton("OK") { self, _ -> self.dismiss() }
                    .setBackground(0x80000000.toInt().toDrawable())
                    .create()

                dialogS.show()

                bindingS.speedText.text =
                    "${DecimalFormat("#.##").format(speed)} X"

                bindingS.minusBtn.setOnClickListener {
                    changeSpeed(false)
                    bindingS.speedText.text =
                        "${DecimalFormat("#.##").format(speed)} X"
                }

                bindingS.plusBtn.setOnClickListener {
                    changeSpeed(true)
                    bindingS.speedText.text =
                        "${DecimalFormat("#.##").format(speed)} X"
                }

                bindingS.speedCheckBox.isChecked = isSpeedChecked
                bindingS.speedCheckBox.setOnClickListener {
                    isSpeedChecked = (it as CheckBox).isChecked
                }
            }

            bindingMF.pipModeBtn.setOnClickListener {
                enterPipOrOpenSettings(dialog)
            }
        }
    }

    private fun updateRepeatButton() {
        val repeatBtn = findViewById<ImageButton>(R.id.repeatBtn)
        repeatBtn.setImageResource(
            com.github.vkay94.dtpv.R.drawable.exo_controls_repeat_all
        )
        repeatBtn.setColorFilter(
            ContextCompat.getColor(
                this,
                if (repeat) R.color.green else R.color.white
            ),
            PorterDuff.Mode.SRC_IN
        )
    }

    private fun enterPipOrOpenSettings(dialog: androidx.appcompat.app.AlertDialog) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "Picture-in-Picture is not supported.", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            playVideo()
            return
        }

        val appOps = getSystemService(APP_OPS_SERVICE) as android.app.AppOpsManager
        val status = appOps.checkOpNoThrow(
            android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
            android.os.Process.myUid(),
            packageName
        ) == android.app.AppOpsManager.MODE_ALLOWED

        if (status) {
            pipStatus = 0
            dialog.dismiss()
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
            binding.playerView.hideController()
        } else {
            startActivity(
                Intent(
                    "android.settings.PICTURE_IN_PICTURE_SETTINGS",
                    "package:$packageName".toUri()
                )
            )
            dialog.dismiss()
            playVideo()
        }
    }

    private fun createPlayer() {
        if (!isPositionValid()) {
            Toast.makeText(this, "Video not available!", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        releasePlayer(savePosition = false)

        if (!isSpeedChecked) speed = 1.0f

        val video = playerList[position]
        currentVideoKey = videoKey(video)

        trackSelector = DefaultTrackSelector(this)
        videoTitle.text = video.title
        videoTitle.isSelected = true

        player = ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector!!)
            .build()

        player?.repeatMode =
            if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

        binding.playerView.player = player
        doubleTapEnable()

        val mediaUri = video.artUri ?: run {
            Toast.makeText(this, "Invalid video URI.", Toast.LENGTH_SHORT).show()
            return
        }

        player?.setMediaItem(MediaItem.fromUri(mediaUri))
        player?.setPlaybackSpeed(speed)

        player?.addListener(object : Player.Listener {

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        setupLoudnessEnhancer()
                        restorePlaybackPosition()
                    }

                    Player.STATE_ENDED -> {
                        if (!repeat) nextPrevVideo(true)
                    }
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                setupLoudnessEnhancer()
            }
        })

        player?.prepare()
        userWantsPlayback = true
        playVideo()

        playInFullscreen(isFullscreen)
        seekBarFeature()
        nowPlayingId = video.id
    }

    private fun videoKey(video: Video): String {
        return when {
            video.id.isNotBlank() -> video.id
            video.path.isNotBlank() -> video.path
            video.artUri != null -> video.artUri.toString()
            else -> "${video.title}_${video.duration}"
        }
    }

    private fun restorePlaybackPosition() {
        val saved = playbackPositions[currentVideoKey] ?: 0L
        val p = player ?: return

        if (saved > 0L) {
            val duration = p.duration
            val safePosition = if (duration > 0 && duration != C.TIME_UNSET) {
                saved.coerceIn(0L, duration)
            } else {
                saved
            }
            p.seekTo(safePosition)
        }
    }

    private fun savePlaybackPosition() {
        val p = player ?: return
        if (currentVideoKey.isBlank()) return

        val position = p.currentPosition
        if (position >= 0L) {
            playbackPositions[currentVideoKey] = position
        }
    }

    private fun releasePlayer(savePosition: Boolean = true) {
        try {
            if (savePosition) savePlaybackPosition()
            player?.release()
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            player = null
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            trackSelector = null
        }
    }

    private fun setupLoudnessEnhancer() {
        val sessionId = player?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return

        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                enabled = true
            }
        } catch (e: Exception) {
            loudnessEnhancer = null
        }
    }

    private fun playVideo() {
        userWantsPlayback = true
        if (!requestAudioFocus()) {
            Toast.makeText(this, "Audio focus is unavailable.", Toast.LENGTH_SHORT).show()
            return
        }

        playPauseBtn.setImageResource(R.drawable.pause_icon)
        player?.play()
    }

    private fun pauseVideo() {
        userWantsPlayback = false
        playPauseBtn.setImageResource(R.drawable.play_icon)
        player?.pause()
    }

    private fun nextPrevVideo(isNext: Boolean = true) {
        if (!isPositionValid() || playerList.size <= 1) return

        savePlaybackPosition()

        if (!repeat) {
            position = if (isNext) {
                if (position >= playerList.lastIndex) 0 else position + 1
            } else {
                if (position <= 0) playerList.lastIndex else position - 1
            }
        }

        createPlayer()
    }

    private fun playInFullscreen(enable: Boolean) {
        player?.let { p ->
            if (enable) {
                binding.playerView.resizeMode =
                    AspectRatioFrameLayout.RESIZE_MODE_FILL
                p.videoScalingMode =
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                fullScreenBtn.setImageResource(R.drawable.fullscreen_exit_icon)
                fullScreenBtn.setColorFilter(
                    ContextCompat.getColor(this, R.color.green),
                    PorterDuff.Mode.SRC_IN
                )
            } else {
                binding.playerView.resizeMode =
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                p.videoScalingMode =
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                fullScreenBtn.setImageResource(R.drawable.fullscreen_icon)
                fullScreenBtn.setColorFilter(
                    ContextCompat.getColor(this, R.color.white),
                    PorterDuff.Mode.SRC_IN
                )
            }
        }
    }

    private fun changeSpeed(isIncrement: Boolean) {
        speed = if (isIncrement) {
            (speed + 0.1f).coerceAtMost(5.0f)
        } else {
            (speed - 0.1f).coerceAtLeast(0.1f)
        }

        player?.setPlaybackSpeed(speed)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)

        // Handle only when PIP is being EXITED.
        if (!isInPictureInPictureMode && pipStatus != 0) {
            val nextIntent = Intent(this, PlayerActivity::class.java)

            when (pipStatus) {
                1 -> nextIntent.putExtra("class", "FolderActivity")
                2 -> nextIntent.putExtra("class", "SearchedVideos")
                3 -> nextIntent.putExtra("class", "AllVideos")
            }

            pipStatus = 0
            finish()
            startActivity(nextIntent)
            return
        }

        if (!isInPictureInPictureMode && userWantsPlayback) {
            playVideo()
        }
    }

    override fun onDestroy() {
        savePlaybackPosition()
        releasePlayer(savePosition = false)
        abandonAudioFocus()
        super.onDestroy()
    }

    private fun requestAudioFocus(): Boolean {
        if (audioManager == null) {
            audioManager =
                getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }

        val am = audioManager ?: return false

        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest = AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN
            ).setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            ).setOnAudioFocusChangeListener(this).build()

            am.requestAudioFocus(focusRequest!!)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                this,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }

        audioFocusGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return audioFocusGranted
    }

    private fun abandonAudioFocus() {
        if (!audioFocusGranted) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.abandonAudioFocus(this)
            }
        } finally {
            audioFocusGranted = false
        }
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (userWantsPlayback) player?.play()
            }

            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                pauseVideo()
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (audioManager == null) {
            audioManager =
                getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }

        volume =
            audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: volume

        if (userWantsPlayback && player != null && !isInPictureInPictureMode) {
            requestAudioFocus()
        }

        hideSystemBars()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun doubleTapEnable() {
        binding.playerView.player = player

        binding.ytOverlay.playerView(binding.playerView)
        player?.let { binding.ytOverlay.player(it) }

        binding.ytOverlay.performListener(object : YouTubeOverlay.PerformListener {
            override fun onAnimationEnd() {
                binding.ytOverlay.visibility = View.GONE
            }

            override fun onAnimationStart() {
                binding.ytOverlay.visibility = View.VISIBLE
            }
        })

        binding.playerView.setOnTouchListener { _, motionEvent ->
            if (isLocked) return@setOnTouchListener false

            val timeBar =
                binding.playerView.findViewById<DefaultTimeBar>(
                    com.github.vkay94.dtpv.R.id.exo_progress
                )

            if (binding.playerView.isControllerVisible && timeBar != null) {
                val location = IntArray(2)
                timeBar.getLocationOnScreen(location)
                val timeBarY = location[1]

                if (motionEvent.rawY >= timeBarY - 60) {
                    return@setOnTouchListener false
                }
            }

            val handled = gestureDetectorCompat.onTouchEvent(motionEvent)

            if (motionEvent.action == MotionEvent.ACTION_UP) {
                binding.brightnessIcon.visibility = View.GONE
                binding.volumeIcon.visibility = View.GONE
            }

            handled
        }
    }

    private fun seekBarFeature() {
        val timeBar =
            binding.playerView.findViewById<DefaultTimeBar>(
                com.github.vkay94.dtpv.R.id.exo_progress
            ) ?: return

        timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                pauseVideo()
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                player?.seekTo(position)
            }

            override fun onScrubStop(
                timeBar: TimeBar,
                position: Long,
                canceled: Boolean
            ) {
                player?.seekTo(position)
                playVideo()
            }
        })
    }

    override fun onDown(e: MotionEvent): Boolean {
        minSwipeY = 0f
        minSwipeX = 0f
        return true
    }

    override fun onShowPress(e: MotionEvent) = Unit

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (!isLocked) {
            if (binding.playerView.isControllerVisible) {
                binding.playerView.hideController()
            } else {
                binding.playerView.showController()
            }
        }
        return true
    }

    override fun onLongPress(e: MotionEvent) = Unit

    override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
    ): Boolean = false

    override fun onScroll(
        e1: MotionEvent?,
        event: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {

        minSwipeX += distanceX
        minSwipeY += distanceY

        val width = binding.playerView.width
        val height = binding.playerView.height
        if (width <= 0 || height <= 0) return false

        val density = resources.displayMetrics.density
        val border = (10 * density).toInt()

        if (
            event.x < border ||
            event.y < border ||
            event.x > width - border ||
            event.y > height - border
        ) {
            return false
        }

        val horizontalThreshold = 120 * density
        val verticalThreshold = 40 * density

        if (
            abs(minSwipeX) > horizontalThreshold &&
            abs(minSwipeX) > abs(minSwipeY)
        ) {
            player?.let { p ->
                val duration = p.duration
                if (duration > 0 && duration != C.TIME_UNSET) {
                    val currentPos = p.currentPosition
                    val targetPos =
                        if (minSwipeX > 0) currentPos - 5000L
                        else currentPos + 5000L

                    p.seekTo(targetPos.coerceIn(0L, duration))
                }
            }

            minSwipeX = 0f
            minSwipeY = 0f
            return true
        }

        if (
            abs(minSwipeY) > verticalThreshold &&
            abs(minSwipeY) > abs(minSwipeX)
        ) {
            val isLeftSide = event.x < width / 2f
            val increase = minSwipeY > 0

            if (isLeftSide) {
                binding.brightnessIcon.visibility = View.VISIBLE
                binding.volumeIcon.visibility = View.GONE

                brightness = (
                    brightness + if (increase) 1 else -1
                ).coerceIn(0, 15)

                binding.brightnessIcon.text = brightness.toString()
                setScreenBrightness(brightness)
            } else {
                audioManager?.let { am ->
                    binding.brightnessIcon.visibility = View.GONE
                    binding.volumeIcon.visibility = View.VISIBLE

                    val maxVol =
                        am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

                    volume = (
                        volume + if (increase) 1 else -1
                    ).coerceIn(0, maxVol)

                    binding.volumeIcon.text = volume.toString()
                    am.setStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        volume,
                        0
                    )
                }
            }

            minSwipeX = 0f
            minSwipeY = 0f
            return true
        }

        return false
    }

    private fun setScreenBrightness(value: Int) {
        val lp = window.attributes
        lp.screenBrightness = (value / 15f).coerceIn(0f, 1f)
        window.attributes = lp
    }
}
