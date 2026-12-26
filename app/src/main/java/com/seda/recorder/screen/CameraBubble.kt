package com.seda.recorder.screen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.content.ContextCompat
import com.seda.recorder.R

/** The front camera in a circle, so that the user's face is in the video. Can be dragged; a tap changes the size. */
class CameraBubble private constructor(private val context: Context, private val overlay: Overlay, private val id: String) {
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val view = TextureView(context)
    private var camera: CameraDevice? = null
    private var closed = false
    private var picture = Size(640, 480)
    private var rotation: Int? = null

    private fun show(): Boolean {
        view.contentDescription = context.getString(R.string.camera_bubble)
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open(texture)
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fit()
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                if (view.display?.rotation != rotation) fit()
            }
        }
        var side = side(SMALL)
        val shown = overlay.show(view) {
            gravity = Gravity.TOP or Gravity.START
            width = side
            height = side
            x = side / 8
            y = side
        }
        overlay.draggable(view) {
            side = if (side == side(SMALL)) side(LARGE) else side(SMALL)
            overlay.resize(side)
        }
        return shown
    }

    private fun side(dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

    @SuppressLint("MissingPermission") // Checked in the only place that makes one.
    private fun open(texture: SurfaceTexture) {
        try {
            // The smallest picture that is still sharp in the circle.
            val sizes = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            picture = sizes.filter { it.height >= 480 }.minByOrNull { it.width * it.height } ?: sizes.firstOrNull() ?: return close()
            texture.setDefaultBufferSize(picture.width, picture.height)
            fit()
            cameras.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (closed) return device.close()
                    camera = device
                    start(device, Surface(texture))
                }

                // Another app took the camera. Without a picture, the circle would only be in the way.
                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    close()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    Log.w(TAG, "The camera stopped: $error")
                    device.close()
                    close()
                }
            }, handler)
        } catch (e: CameraAccessException) {
            Log.w(TAG, "No camera", e)
            close()
        } catch (e: SecurityException) {
            Log.w(TAG, "Not allowed", e)
            close()
        }
    }

    private fun start(device: CameraDevice, surface: Surface) = try {
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }.build()
        @Suppress("DEPRECATION") // Its replacement needs Android 9 and does the same.
        device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                try {
                    if (!closed) session.setRepeatingRequest(request, null, handler)
                } catch (e: CameraAccessException) {
                    Log.w(TAG, "The camera is gone", e)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "The camera is gone", e)
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) = close()
        }, handler)
    } catch (e: CameraAccessException) {
        Log.w(TAG, "The camera is gone", e)
        close()
    }

    /** Turns the picture upright and cuts it to a square, however the phone is held. */
    private fun fit() {
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        if (width == 0f || height == 0f) return
        rotation = view.display?.rotation
        val turned = when (rotation) {
            Surface.ROTATION_90 -> -90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 90f
            else -> 0f
        }
        // Cameras are built in sideways, so on an upright phone the picture is as wide as the camera's is high.
        val ratio = picture.width.toFloat() / picture.height
        val matrix = Matrix()
        val whole = RectF(0f, 0f, width, height)
        matrix.setScale(1f, ratio, whole.centerX(), whole.centerY())
        matrix.postRotate(turned, whole.centerX(), whole.centerY())
        view.setTransform(matrix)
    }

    fun close() {
        closed = true
        camera?.close()
        camera = null
        overlay.close()
    }

    companion object {
        private const val TAG = "CameraBubble"
        private const val SMALL = 110
        private const val LARGE = 200

        /** Not every phone that claims to have a front camera really does. */
        private fun camera(context: Context): String? = try {
            val cameras = context.getSystemService(CameraManager::class.java)
            cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
        } catch (e: CameraAccessException) {
            Log.w(TAG, "No camera", e)
            null
        }

        fun possible(context: Context) = camera(context) != null

        fun show(context: Context): CameraBubble? {
            val id = camera(context) ?: return null
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return null
            val (overlay, base) = Overlay.open(context) ?: return null
            return CameraBubble(base, overlay, id).takeIf { it.show() }
        }
    }
}
