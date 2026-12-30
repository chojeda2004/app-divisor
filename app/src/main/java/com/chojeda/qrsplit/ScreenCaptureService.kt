package com.chojeda.qrsplit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val bitmapLock = Any()
    @Volatile private var latestBitmap: Bitmap? = null

    private var cropMode = CROP_TOP
    private var outputWidth = 1280
    private var outputHeight = 720

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startProjection(intent)
            ACTION_CAPTURE -> mainHandler.postDelayed({ captureQrFrame() }, 900L)
            ACTION_STOP -> {
                stopProjection()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjection(intent: Intent) {
        if (projection != null) return

        cropMode = intent.getStringExtra(EXTRA_CROP_MODE) ?: CROP_TOP
        outputWidth = (intent.getIntExtra(EXTRA_WIDTH, 1280).coerceIn(320, 1920)) and -2
        outputHeight = (intent.getIntExtra(EXTRA_HEIGHT, 720).coerceIn(320, 1920)) and -2

        val notification = buildNotification("Captura de pantalla activa. Deja visible el QR y pulsa Capturar QR.")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val permissionData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }

        if (permissionData == null) {
            showToast("No se recibió el permiso de captura de pantalla.")
            stopProjection()
            stopSelf()
            return
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, permissionData)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)

            val width = metrics.widthPixels.coerceAtLeast(1)
            val height = metrics.heightPixels.coerceAtLeast(1)

            captureThread = HandlerThread("QrSplitImageCapture").also { it.start() }
            captureHandler = Handler(captureThread!!.looper)
            imageReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 3)
            imageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val bitmap = imageToBitmap(image)
                    synchronized(bitmapLock) {
                        val old = latestBitmap
                        latestBitmap = bitmap
                        if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
                    }
                } catch (_: Exception) {
                    // Ignore one malformed frame; the next screen frame can still be captured.
                } finally {
                    image.close()
                }
            }, captureHandler)

            virtualDisplay = projection?.createVirtualDisplay(
                "QR Split Bridge",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                captureHandler
            )

            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopProjection()
                    stopSelf()
                }
            }, mainHandler)
            showToast("Listo. Vuelve a WhatsApp y usa Capturar QR desde la notificación.")
        } catch (error: Exception) {
            showToast("No se pudo iniciar la captura: ${error.localizedMessage ?: "error"}")
            stopProjection()
            stopSelf()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = (rowStride / pixelStride).coerceAtLeast(image.width)
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        val buffer = plane.buffer
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        val result = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return result
    }

    private fun captureQrFrame() {
        val snapshot = synchronized(bitmapLock) {
            latestBitmap?.copy(Bitmap.Config.ARGB_8888, false)
        }
        if (snapshot == null) {
            showToast("Todavía no hay imagen. Espera un segundo y vuelve a pulsar Capturar QR.")
            return
        }

        worker.execute {
            var cropped: Bitmap? = null
            var fitted: Bitmap? = null
            val temp = File(cacheDir, "qr-frame.mp4")
            try {
                cropped = cropSelectedHalf(snapshot, cropMode)
                fitted = StaticMp4Encoder.fitToFrame(cropped, outputWidth, outputHeight)
                StaticMp4Encoder.encode(fitted, temp, outputWidth, outputHeight, 12, 5)
                val path = publishVideo(temp)
                mainHandler.post {
                    showToast("QR guardado: $path")
                    val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    manager.notify(
                        NOTIFICATION_ID,
                        buildNotification("QR guardado en DCIM/Camera1/virtual.mp4. Cierra y vuelve a abrir el escáner.")
                    )
                }
            } catch (error: Exception) {
                mainHandler.post {
                    showToast("Falló la creación del vídeo: ${error.localizedMessage ?: "error"}")
                }
            } finally {
                snapshot.recycle()
                cropped?.recycle()
                fitted?.recycle()
                temp.delete()
            }
        }
    }

    private fun cropSelectedHalf(source: Bitmap, mode: String): Bitmap {
        val left: Int
        val top: Int
        val width: Int
        val height: Int
        when (mode) {
            CROP_BOTTOM -> {
                left = 0; top = source.height / 2
                width = source.width; height = source.height - top
            }
            CROP_LEFT -> {
                left = 0; top = 0
                width = source.width / 2; height = source.height
            }
            CROP_RIGHT -> {
                left = source.width / 2; top = 0
                width = source.width - left; height = source.height
            }
            else -> {
                left = 0; top = 0
                width = source.width; height = source.height / 2
            }
        }
        return Bitmap.createBitmap(source, left, top, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    private fun publishVideo(tempFile: File): String {
        val resolver = contentResolver
        val collection = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val relativePath = Environment.DIRECTORY_DCIM + "/Camera1/"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val selection = "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${android.provider.MediaStore.MediaColumns.RELATIVE_PATH}=?"
            resolver.query(
                collection,
                arrayOf(android.provider.MediaStore.MediaColumns._ID),
                selection,
                arrayOf("virtual.mp4", relativePath),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    resolver.delete(
                        android.content.ContentUris.withAppendedId(collection, id),
                        null,
                        null
                    )
                }
            }

            val values = ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "virtual.mp4")
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Android no permitió crear el vídeo en DCIM/Camera1.")
            try {
                resolver.openOutputStream(uri, "w")?.use { output ->
                    FileInputStream(tempFile).use { input -> input.copyTo(output) }
                } ?: throw IllegalStateException("No se pudo escribir el vídeo.")
                val ready = ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, ready, null, null)

                var path = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
                    .absolutePath + "/Camera1/virtual.mp4"
                resolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val index = cursor.getColumnIndex(android.provider.MediaStore.MediaColumns.DATA)
                            if (index >= 0) cursor.getString(index)?.let { path = it }
                        }
                    }
                return path
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        } else {
            @Suppress("DEPRECATION")
            val folder = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "Camera1"
            )
            if (!folder.exists() && !folder.mkdirs()) {
                throw IllegalStateException("No se pudo crear DCIM/Camera1.")
            }
            val destination = File(folder, "virtual.mp4")
            FileInputStream(tempFile).use { input ->
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            return destination.absolutePath
        }
    }

    private fun buildNotification(message: String): Notification {
        val captureIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_CAPTURE }
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val capturePending = PendingIntent.getService(
            this, 11, captureIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 12, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPending = PendingIntent.getActivity(
            this, 13, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("QR Split Bridge")
            .setContentText(message)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_camera, "Capturar QR", capturePending)
            .addAction(android.R.drawable.ic_media_pause, "Detener", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "QR Split Bridge",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Controles para capturar el QR de la otra mitad de la pantalla."
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun showToast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun stopProjection() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        synchronized(bitmapLock) {
            latestBitmap?.recycle()
            latestBitmap = null
        }
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onDestroy() {
        stopProjection()
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.chojeda.qrsplit.START_CAPTURE"
        const val ACTION_CAPTURE = "com.chojeda.qrsplit.CAPTURE_QR"
        const val ACTION_STOP = "com.chojeda.qrsplit.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val EXTRA_CROP_MODE = "crop_mode"
        const val EXTRA_WIDTH = "output_width"
        const val EXTRA_HEIGHT = "output_height"

        const val CROP_TOP = "top"
        const val CROP_BOTTOM = "bottom"
        const val CROP_LEFT = "left"
        const val CROP_RIGHT = "right"

        private const val CHANNEL_ID = "qr_split_capture"
        private const val NOTIFICATION_ID = 4127
    }
}
