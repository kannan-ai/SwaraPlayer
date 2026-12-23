package com.example.swaraplayer.vr

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.swaraplayer.ui.components.formatTime
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
fun launchVrPlayer(
    context: Context,
    videoUri: Uri?,
    videoTitle: String = "VR Video",
    positionMs: Long = 0L,
    vrMode: String = "360° VR",
) {
    if (videoUri == null) {
        Log.e("VR_CRASH", "Cannot launch VR Player: videoUri is null")
        Toast.makeText(context, "Invalid video URI", Toast.LENGTH_SHORT).show()
        return
    }

    try {
        val intent = Intent(context, VrPlayerActivity::class.java).apply {
            putExtra("extra_video_uri", videoUri.toString())
            putExtra("extra_video_title", videoTitle)
            putExtra("extra_position_ms", positionMs)
            putExtra("extra_vr_mode", vrMode)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        Log.e("VR_CRASH", "Failed to launch VrPlayerActivity", e)
        Toast.makeText(context, "Unable to start VR Player: ${e.message}", Toast.LENGTH_SHORT).show()
    }
}

@UnstableApi
class VrPlayerActivity : ComponentActivity(), SensorEventListener {

    private var exoPlayer: ExoPlayer? = null
    private var sensorManager: SensorManager? = null
    private var rotationSensor: Sensor? = null
    private var vrRenderer: VrSphereRenderer? = null
    private var videoUriStr: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Full-screen landscape & edge-to-edge cutout support
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Immersive sticky full screen
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        videoUriStr = intent.getStringExtra("extra_video_uri") ?: ""
        val videoTitle = intent.getStringExtra("extra_video_title") ?: "VR Video"
        val startPosMs = intent.getLongExtra("extra_position_ms", 0L)
        val vrModeStr = intent.getStringExtra("extra_vr_mode") ?: "360° VR"

        if (videoUriStr.isBlank()) {
            Log.e("VR_CRASH", "Missing video URI extra in Intent")
            Toast.makeText(this, "No video URI provided", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val videoUri = try {
            Uri.parse(videoUriStr)
        } catch (e: Exception) {
            Log.e("VR_CRASH", "Failed to parse video URI: $videoUriStr", e)
            Toast.makeText(this, "Malformed video URI", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Initialize Sensors safely with null-check
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        if (rotationSensor == null) {
            Log.w("VR_CRASH", "Gyroscope sensor TYPE_ROTATION_VECTOR unavailable on this device")
            Toast.makeText(this, "Gyroscope sensor unavailable on this device", Toast.LENGTH_SHORT).show()
        }

        // Initialize ExoPlayer with AudioAttributes & Becoming Noisy disconnect handling
        try {
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build()

            exoPlayer = ExoPlayer.Builder(this)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build().apply {
                    setMediaItem(MediaItem.fromUri(videoUri))
                    prepare()
                    if (startPosMs > 0) seekTo(startPosMs)
                    playWhenReady = true
                }
        } catch (e: Exception) {
            Log.e("VR_CRASH", "Failed to initialize ExoPlayer in VR Mode", e)
            Toast.makeText(this, "Failed to start VR video engine: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setContent {
            var showOsd by remember { mutableStateOf(true) }
            var isPlayingState by remember { mutableStateOf(true) }
            var currentPosMs by remember { mutableLongStateOf(0L) }
            var totalDurationMs by remember { mutableLongStateOf(0L) }

            // Polling Ticker to update position slider in real-time
            LaunchedEffect(Unit) {
                while (true) {
                    exoPlayer?.let { p ->
                        isPlayingState = p.isPlaying
                        currentPosMs = p.currentPosition.coerceAtLeast(0L)
                        totalDurationMs = p.duration.coerceAtLeast(0L)
                    }
                    delay(250)
                }
            }

            // Auto-hide OSD timer
            LaunchedEffect(showOsd) {
                if (showOsd) {
                    delay(3500L)
                    showOsd = false
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                VrGLSurfaceView(
                    onRendererCreated = { renderer ->
                        vrRenderer = renderer
                        vrRenderer?.projectionMode = when (vrModeStr) {
                            "180° SBS" -> VrProjectionMode.VR_180_SBS
                            "Cinema 2D" -> VrProjectionMode.CINEMA_2D
                            else -> VrProjectionMode.VR_360
                        }
                    },
                    onSurfaceTextureReady = { surfaceTexture ->
                        runOnUiThread {
                            try {
                                val surface = Surface(surfaceTexture)
                                exoPlayer?.setVideoSurface(surface)
                            } catch (e: Exception) {
                                Log.e("VR_CRASH", "Failed to set ExoPlayer video surface", e)
                            }
                        }
                    },
                    onTap = {
                        showOsd = !showOsd
                    },
                    onDoubleTapSide = { isRight ->
                        exoPlayer?.let { p ->
                            val delta = if (isRight) 10000L else -10000L
                            val target = (p.currentPosition + delta).coerceIn(0L, p.duration.coerceAtLeast(0L))
                            p.seekTo(target)
                            currentPosMs = target
                            showOsd = true
                        }
                    },
                    onCenterTap = {
                        vrRenderer?.resetRecenterRequested = true
                        Toast.makeText(this@VrPlayerActivity, "Recensored VR View", Toast.LENGTH_SHORT).show()
                    },
                )

                // Minimalist On-Screen Overlay OSD (Auto-hiding Seekbar & Play/Pause controls)
                AnimatedVisibility(
                    visible = showOsd,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(24.dp),
                    ) {
                        // Top Bar: Back, Title, & Crop Scale Button
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopStart),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(videoTitle, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }

                            // Irusu Monster VR Calibrated Crop Scale Selector Pill
                            val cropScales = listOf(1.15f, 1.0f, 1.30f, 0.85f)
                            val cropLabels = listOf("Irusu Monster VR (115%)", "Crop 100%", "Crop 130%", "Crop 85%")
                            var currentCropIdx by remember { mutableIntStateOf(0) }

                            Surface(
                                color = Color.White.copy(alpha = 0.15f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.clickable {
                                    currentCropIdx = (currentCropIdx + 1) % cropScales.size
                                    val scaleVal = cropScales[currentCropIdx]
                                    vrRenderer?.vrZoomScale = scaleVal
                                    Toast.makeText(this@VrPlayerActivity, cropLabels[currentCropIdx], Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Crop, contentDescription = "Crop", tint = Color(0xFFE57A22), modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(cropLabels[currentCropIdx], color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Center Controls: Rewind (-10s), Play/Pause, Fast Forward (+10s), Recenter
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            IconButton(onClick = {
                                exoPlayer?.let { p ->
                                    val target = (p.currentPosition - 10000L).coerceAtLeast(0L)
                                    p.seekTo(target)
                                    currentPosMs = target
                                }
                            }) {
                                Icon(Icons.Default.FastRewind, contentDescription = "-10s", tint = Color.White, modifier = Modifier.size(36.dp))
                            }

                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFE57A22))
                                    .clickable {
                                        exoPlayer?.let { p ->
                                            if (p.isPlaying) {
                                                p.pause()
                                                isPlayingState = false
                                            } else {
                                                p.play()
                                                isPlayingState = true
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isPlayingState) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color.Black,
                                    modifier = Modifier.size(36.dp),
                                )
                            }

                            IconButton(onClick = {
                                exoPlayer?.let { p ->
                                    val target = (p.currentPosition + 10000L).coerceIn(0L, p.duration.coerceAtLeast(0L))
                                    p.seekTo(target)
                                    currentPosMs = target
                                }
                            }) {
                                Icon(Icons.Default.FastForward, contentDescription = "+10s", tint = Color.White, modifier = Modifier.size(36.dp))
                            }

                            IconButton(onClick = {
                                vrRenderer?.resetRecenterRequested = true
                                Toast.makeText(this@VrPlayerActivity, "Recensored VR Orientation", Toast.LENGTH_SHORT).show()
                            }) {
                                Icon(Icons.Default.CenterFocusWeak, contentDescription = "Recenter", tint = Color(0xFFE57A22), modifier = Modifier.size(32.dp))
                            }
                        }

                        // Bottom Timeline Slider & Timestamps
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter),
                        ) {
                            Slider(
                                value = if (totalDurationMs > 0) currentPosMs.toFloat() / totalDurationMs else 0f,
                                onValueChange = { frac ->
                                    val target = (frac * totalDurationMs).toLong()
                                    currentPosMs = target
                                    exoPlayer?.seekTo(target)
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFFE57A22),
                                    activeTrackColor = Color(0xFFE57A22),
                                    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(formatTime(currentPosMs), color = Color.White, fontSize = 12.sp)
                                Text(formatTime(totalDurationMs), color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        exoPlayer?.play()
    }

    override fun onPause() {
        sensorManager?.unregisterListener(this)
        exoPlayer?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        try {
            exoPlayer?.release()
        } catch (e: Exception) {
            Log.e("VR_CRASH", "Error releasing ExoPlayer in onDestroy", e)
        }
        exoPlayer = null
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotationMatrix = FloatArray(16)
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            vrRenderer?.updateHeadRotation(rotationMatrix)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // Minimal Headphone & Irusu Monster VR Trigger Button Key Interception
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val player = exoPlayer ?: return super.onKeyDown(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (player.isPlaying) player.pause() else player.play()
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                val target = (player.currentPosition + 10000L).coerceIn(0L, player.duration.coerceAtLeast(0L))
                player.seekTo(target)
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                val target = (player.currentPosition - 10000L).coerceAtLeast(0L)
                player.seekTo(target)
                true
            }
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                super.onKeyDown(keyCode, event)
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
fun VrGLSurfaceView(
    onRendererCreated: (VrSphereRenderer) -> Unit,
    onSurfaceTextureReady: (SurfaceTexture) -> Unit,
    onTap: () -> Unit,
    onDoubleTapSide: (isRight: Boolean) -> Unit,
    onCenterTap: () -> Unit,
) {
    val context = LocalContext.current
    val renderer = remember {
        VrSphereRenderer { surfaceTexture ->
            onSurfaceTextureReady(surfaceTexture)
        }.also { onRendererCreated(it) }
    }

    val gestureDetector = remember {
        GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val width = context.resources.displayMetrics.widthPixels
                if (e.x < width * 0.35f) {
                    onDoubleTapSide(false) // Rewind -10s
                } else if (e.x > width * 0.65f) {
                    onDoubleTapSide(true) // Fast-Forward +10s
                } else {
                    onCenterTap() // Recenter orientation
                }
                return true
            }
        })
    }

    AndroidView(
        factory = { ctx ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(2)
                renderer.glSurfaceView = this
                setRenderer(renderer)
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

                setOnTouchListener { _, event ->
                    gestureDetector.onTouchEvent(event)
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}