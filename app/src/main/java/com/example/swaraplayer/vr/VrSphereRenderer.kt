package com.example.swaraplayer.vr

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

enum class VrProjectionMode(val label: String) {
    VR_360("360° VR"),
    VR_180_SBS("180° SBS"),
    CINEMA_2D("Cinema 2D"),
}

class VrSphereRenderer(
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit,
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    private var textureId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var updateSurface = false

    var glSurfaceView: GLSurfaceView? = null
    var projectionMode: VrProjectionMode = VrProjectionMode.VR_360
    var ipdOffset: Float = 0.03f // Interpupillary distance offset
    var resetRecenterRequested: Boolean = false

    // Head orientation matrix from Gyro Rotation Vector
    private val headMatrix = FloatArray(16)
    private val recenterMatrix = FloatArray(16)
    private val tempHeadMatrix = FloatArray(16)

    private val mvpMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)

    private var program: Int = 0
    private var positionHandle: Int = 0
    private var texCoordHandle: Int = 0
    private var mvpMatrixHandle: Int = 0
    private var texScaleOffsetHandle: Int = 0

    private var vertexBuffer: FloatBuffer? = null
    private var texCoordBuffer: FloatBuffer? = null
    private var vertexCount: Int = 0

    private val transformMatrix = FloatArray(16)

    init {
        Matrix.setIdentityM(headMatrix, 0)
        Matrix.setIdentityM(recenterMatrix, 0)
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.setIdentityM(transformMatrix, 0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)

        // Create OES Texture ID for ExoPlayer Video Frames
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        surfaceTexture = SurfaceTexture(textureId)
        surfaceTexture?.setOnFrameAvailableListener(this)
        onSurfaceTextureReady(surfaceTexture!!)

        initShaders()
        buildMesh()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        synchronized(this) {
            if (updateSurface) {
                surfaceTexture?.updateTexImage()
                surfaceTexture?.getTransformMatrix(transformMatrix)
                updateSurface = false
            }
        }

        if (resetRecenterRequested) {
            Matrix.invertM(recenterMatrix, 0, headMatrix, 0)
            resetRecenterRequested = false
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        // Compute Recenter x Head Sensor Rotation Matrix
        Matrix.multiplyMM(tempHeadMatrix, 0, recenterMatrix, 0, headMatrix, 0)

        val screenWidth = 1920
        val screenHeight = 1080

        // Left Eye Viewport (Left half of screen)
        GLES20.glViewport(0, 0, screenWidth / 2, screenHeight)
        renderEye(tempHeadMatrix, -ipdOffset, isRightEye = false)

        // Right Eye Viewport (Right half of screen)
        GLES20.glViewport(screenWidth / 2, 0, screenWidth / 2, screenHeight)
        renderEye(tempHeadMatrix, ipdOffset, isRightEye = true)
    }

    private fun renderEye(headRot: FloatArray, eyeOffset: Float, isRightEye: Boolean) {
        val aspect = 0.8f
        Matrix.perspectiveM(projMatrix, 0, 75f, aspect, 0.1f, 100f)

        Matrix.setIdentityM(viewMatrix, 0)
        Matrix.translateM(viewMatrix, 0, eyeOffset, 0f, 0f)
        Matrix.multiplyMM(viewMatrix, 0, viewMatrix, 0, headRot, 0)

        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, mvpMatrix, 0, modelMatrix, 0)

        GLES20.glUniformMatrix4fv(mvpMatrixHandle, 1, false, mvpMatrix, 0)

        // Adjust Texture Coordinate Scale & Offset for 3D Side-by-Side (SBS) videos
        val uScale = if (projectionMode == VrProjectionMode.VR_180_SBS) 0.5f else 1.0f
        val uOffset = if (projectionMode == VrProjectionMode.VR_180_SBS && isRightEye) 0.5f else 0.0f
        GLES20.glUniform2f(texScaleOffsetHandle, uScale, uOffset)

        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, vertexBuffer)

        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 8, texCoordBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)

        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        synchronized(this) {
            updateSurface = true
        }
        glSurfaceView?.requestRender()
    }

    fun updateHeadRotation(rotationMatrix: FloatArray) {
        System.arraycopy(rotationMatrix, 0, headMatrix, 0, 16)
        glSurfaceView?.requestRender()
    }

    private fun initShaders() {
        val vertexShaderCode = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            uniform mat4 uMVPMatrix;
            uniform vec2 uTexScaleOffset;
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vTexCoord = vec2(aTexCoord.x * uTexScaleOffset.x + uTexScaleOffset.y, aTexCoord.y);
            }
        """.trimIndent()

        val fragmentShaderCode = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """.trimIndent()

        val vShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexShaderCode)
        val fShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderCode)

        program = GLES20.glCreateProgram().apply {
            GLES20.glAttachShader(this, vShader)
            GLES20.glAttachShader(this, fShader)
            GLES20.glLinkProgram(this)
        }

        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        mvpMatrixHandle = GLES20.glGetUniformLocation(program, "uMVPMatrix")
        texScaleOffsetHandle = GLES20.glGetUniformLocation(program, "uTexScaleOffset")
    }

    private fun loadShader(type: Int, code: String): Int {
        return GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
        }
    }

    private fun buildMesh() {
        val sphereRadius = 15f
        val slices = 36
        val stacks = 18

        val vertices = mutableListOf<Float>()
        val texCoords = mutableListOf<Float>()

        for (i in 0 until stacks) {
            val phi1 = (Math.PI * i / stacks).toFloat()
            val phi2 = (Math.PI * (i + 1) / stacks).toFloat()

            for (j in 0 until slices) {
                val theta1 = (2 * Math.PI * j / slices).toFloat()
                val theta2 = (2 * Math.PI * (j + 1) / slices).toFloat()

                // Triangle 1
                addVertex(vertices, texCoords, sphereRadius, phi1, theta1, slices, stacks, i, j)
                addVertex(vertices, texCoords, sphereRadius, phi2, theta1, slices, stacks, i + 1, j)
                addVertex(vertices, texCoords, sphereRadius, phi1, theta2, slices, stacks, i, j + 1)

                // Triangle 2
                addVertex(vertices, texCoords, sphereRadius, phi1, theta2, slices, stacks, i, j + 1)
                addVertex(vertices, texCoords, sphereRadius, phi2, theta1, slices, stacks, i + 1, j)
                addVertex(vertices, texCoords, sphereRadius, phi2, theta2, slices, stacks, i + 1, j + 1)
            }
        }

        vertexCount = vertices.size / 3

        vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4).run {
            order(ByteOrder.nativeOrder())
            asFloatBuffer().apply {
                put(vertices.toFloatArray())
                position(0)
            }
        }

        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4).run {
            order(ByteOrder.nativeOrder())
            asFloatBuffer().apply {
                put(texCoords.toFloatArray())
                position(0)
            }
        }
    }

    private fun addVertex(
        verts: MutableList<Float>,
        texs: MutableList<Float>,
        r: Float,
        phi: Float,
        theta: Float,
        slices: Int,
        stacks: Int,
        stackIdx: Int,
        sliceIdx: Int,
    ) {
        val x = (r * sin(phi) * cos(theta)).toFloat()
        val y = (r * cos(phi)).toFloat()
        val z = (r * sin(phi) * sin(theta)).toFloat()

        verts.add(x)
        verts.add(y)
        verts.add(z)

        val u = sliceIdx.toFloat() / slices
        val v = stackIdx.toFloat() / stacks
        texs.add(u)
        texs.add(v)
    }
}