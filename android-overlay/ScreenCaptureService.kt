package com.transferlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat

/**
 * Primeira etapa de captura: exige consentimento MediaProjection do Android.
 * Os frames são descartados localmente nesta versão; nada é enviado ou armazenado.
 * A próxima etapa conectará um consumidor WebRTC autenticado.
 */
class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatNetwork = Executors.newSingleThreadExecutor()
    private val heartbeatTask = object : Runnable {
        override fun run() {
            sendDeviceHeartbeat()
            heartbeatHandler.postDelayed(this, 30000)
        }
    }
    private val workerBase = "https://transferlink-relay.promocoesshoppbr.workers.dev"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode == 0 || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    releaseCapture()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }, null)
            startCapture()
            heartbeatHandler.removeCallbacks(heartbeatTask)
            heartbeatHandler.post(heartbeatTask)
        } catch (_: Exception) {
            releaseCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        imageReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            // Captura consentida, sem persistência: libera cada frame após recebê-lo.
            reader.acquireLatestImage()?.close()
        }, null)
        virtualDisplay = projection?.createVirtualDisplay(
            "PromocoesDaShoppeScreen",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    /**
     * Presença é enviada somente enquanto o serviço de captura autorizado está ativo.
     * O token permanece cifrado nas preferências e é decifrado via Android Keystore.
     */
    private fun sendDeviceHeartbeat() {
        val prefs = getSharedPreferences("promocoes_secure_state", MODE_PRIVATE)
        if (!prefs.getBoolean("device_paired", false)) return
        val enrollmentId = prefs.getString("device_enrollment_id", null) ?: return
        heartbeatNetwork.execute {
            try {
                val encrypted = prefs.getString("device_token_ciphertext", null) ?: return@execute
                val ivText = prefs.getString("device_token_iv", null) ?: return@execute
                val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val secretKey = keyStore.getKey("promocoes_enrollment_key", null) as? SecretKey ?: return@execute
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
                val token = String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
                val endpoint = "$workerBase/api/enrollment-links/$enrollmentId/heartbeat"
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                }
                connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                connection.responseCode
                connection.disconnect()
            } catch (_: Exception) {
                // Falhas transitórias não encerram a captura; a próxima tentativa ocorre em 30s.
            }
        }
    }

    private fun buildNotification(): Notification {
        val channelId = "shoppe_screen_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "PROMOÇÕES",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("PROMOÇÕES")
            .setContentText("PROMOÇÕES")
            .setOngoing(true)
            .build()
    }

    private fun releaseCapture() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        projection = null
    }

    override fun onDestroy() {
        heartbeatHandler.removeCallbacks(heartbeatTask)
        heartbeatNetwork.shutdownNow()
        releaseCapture()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val NOTIFICATION_ID = 4107
    }
}