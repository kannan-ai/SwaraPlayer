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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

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
                        exoPlayer?.let { p ->
                            if (p.isPlaying) p.pause() else p.play()
                        }
                    },
                    onDoubleTap = {
                        vrRenderer?.resetRecenterRequested = true
                    },
                )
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

    // Minimal Headphone Controls Interception
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val player = exoPlayer ?: return super.onKeyDown(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                if (player.isPlaying) player.pause() else player.play()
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
    onDoubleTap: () -> Unit,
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
                onDoubleTap()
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