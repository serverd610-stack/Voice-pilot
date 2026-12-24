package com.example.screen

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "ScreenShareService"
private const val CHANNEL_ID = "voicepilot_screen_share"
private const val NOTIFICATION_ID = 4201
private const val MAX_FRAME_DIMENSION = 768
private const val FRAME_INTERVAL_MS = 1000L // 1 FPS per Gemini Live API video spec
private const val JPEG_QUALITY = 75

class ScreenShareService : Service() {

    companion object {
        const val ACTION_START = "com.example.screen.ACTION_START"
        const val ACTION_STOP = "com.example.screen.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun startIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_STOP
            }
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var lastEmitElapsedMs: Long = 0L
    private var captureDensityDpi: Int = DisplayMetrics.DENSITY_DEFAULT

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.d(TAG, "MediaProjection stopped by system or user")
            cleanupProjection()
            stopForegroundCompat()
            stopSelf()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            val (scaledW, scaledH) = scaleToMaxDimension(width, height, MAX_FRAME_DIMENSION)
            val currentReader = imageReader
            if (currentReader != null &&
                (currentReader.width != scaledW || currentReader.height != scaledH)
            ) {
                recreateImageReaderAndResize(scaledW, scaledH)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cleanupProjection()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    Log.e(TAG, "Missing valid MediaProjection consent result")
                    ScreenShareBus.setError("Screen sharing permission was not granted.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithNotification()
                startCapture(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupProjection()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        createNotificationChannel()
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_screen_share_notif)
            .setContentTitle(getString(R.string.screen_share_notif_title))
            .setContentText(getString(R.string.screen_share_notif_text))
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.action_stop_sharing), stopPendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.screen_share_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.screen_share_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        cleanupProjection()
        try {
            val projectionManager = getSystemService(MediaProjectionManager::class.java)
            val projection = projectionManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                ScreenShareBus.setError("Unable to acquire MediaProjection session.")
                stopForegroundCompat()
                stopSelf()
                return
            }

            val thread = HandlerThread("VoicePilotScreenCapture").apply { start() }
            val handler = Handler(thread.looper)
            captureThread = thread
            captureHandler = handler

            val (rawWidth, rawHeight, densityDpi) = resolveDisplayBounds()
            captureDensityDpi = densityDpi
            val (captureWidth, captureHeight) = scaleToMaxDimension(
                rawWidth,
                rawHeight,
                MAX_FRAME_DIMENSION
            )

            // Register callback BEFORE createVirtualDisplay per Android 14+ requirement
            projection.registerCallback(projectionCallback, handler)
            mediaProjection = projection

            val reader = createImageReader(captureWidth, captureHeight, handler)
            imageReader = reader

            virtualDisplay = projection.createVirtualDisplay(
                "VoicePilotScreenShare",
                captureWidth,
                captureHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )

            ScreenShareBus.setError(null)
            ScreenShareBus.setSharing(true)
            Log.d(TAG, "Screen sharing started at ${captureWidth}x${captureHeight}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start screen capture", e)
            ScreenShareBus.setError(e.localizedMessage ?: "Screen sharing failed to start.")
            cleanupProjection()
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun recreateImageReaderAndResize(width: Int, height: Int) {
        val handler = captureHandler ?: return
        val display = virtualDisplay ?: return
        val oldReader = imageReader
        val newReader = createImageReader(width, height, handler)
        imageReader = newReader
        display.resize(width, height, captureDensityDpi)
        display.surface = newReader.surface
        runCatching { oldReader?.close() }
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastEmitElapsedMs < FRAME_INTERVAL_MS) {
                    return@setOnImageAvailableListener
                }
                lastEmitElapsedMs = now

                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * image.width

                val paddedBitmap = Bitmap.createBitmap(
                    image.width + rowPadding / pixelStride,
                    image.height,
                    Bitmap.Config.ARGB_8888
                )
                paddedBitmap.copyPixelsFromBuffer(buffer)

                val croppedBitmap = if (rowPadding > 0) {
                    Bitmap.createBitmap(paddedBitmap, 0, 0, image.width, image.height).also {
                        paddedBitmap.recycle()
                    }
                } else {
                    paddedBitmap
                }

                val baos = ByteArrayOutputStream()
                croppedBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                croppedBitmap.recycle()

                ScreenShareBus.emitFrame(baos.toByteArray())
            } catch (e: Exception) {
                Log.w(TAG, "Frame capture conversion error", e)
            } finally {
                image.close()
            }
        }, handler)
        return reader
    }

    private fun resolveDisplayBounds(): Triple<Int, Int, Int> {
        val dm = resources.displayMetrics
        val densityDpi = dm.densityDpi.takeIf { it > 0 } ?: DisplayMetrics.DENSITY_DEFAULT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), densityDpi)
            }
        }

        val displayManager = getSystemService(DisplayManager::class.java)
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (defaultDisplay != null) {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            }
        }

        return Triple(
            dm.widthPixels.coerceAtLeast(720),
            dm.heightPixels.coerceAtLeast(1280),
            densityDpi
        )
    }

    private fun scaleToMaxDimension(width: Int, height: Int, maxDim: Int): Pair<Int, Int> {
        val longest = max(width, height).coerceAtLeast(1)
        val scale = if (longest > maxDim) maxDim.toFloat() / longest.toFloat() else 1f
        val scaledW = ((width * scale).roundToInt()).coerceAtLeast(2) and 1.inv()
        val scaledH = ((height * scale).roundToInt()).coerceAtLeast(2) and 1.inv()
        return scaledW to scaledH
    }

    private fun cleanupProjection() {
        ScreenShareBus.setSharing(false)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.close() }
        imageReader = null

        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null

        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }
}
