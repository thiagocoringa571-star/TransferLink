package com.transferlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import androidx.core.app.NotificationCompat

/**
 * Captura consentida via MediaProjection usando a fonte de vídeo WebRTC.
 * Nesta etapa a trilha é criada localmente; o envio remoto ainda depende da
 * negociação PeerConnection autenticada, implementada na próxima etapa.
 */
class ScreenCaptureService : Service() {
    private var eglBase: EglBase? = null
    private var peerFactory: PeerConnectionFactory? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var screenTrack: VideoTrack? = null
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
            startCapture(resultData)
            heartbeatHandler.removeCallbacks(heartbeatTask)
            heartbeatHandler.post(heartbeatTask)
        } catch (_: Exception) {
            releaseCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultData: Intent) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
        )
        val egl = EglBase.create()
        eglBase = egl
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        peerFactory = factory
        val source = factory.createVideoSource(true)
        videoSource = source
        val textureHelper = SurfaceTextureHelper.create(
            "PromocoesDaShoppeScreenCapture",
            egl.eglBaseContext
        )
        surfaceTextureHelper = textureHelper
        val capturer = ScreenCapturerAndroid(resultData, object : android.media.projection.MediaProjection.Callback() {
            override fun onStop() {
                releaseCapture()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        })
        screenCapturer = capturer
        capturer.initialize(textureHelper, this, source.capturerObserver)
        capturer.startCapture(width, height, 15)
        screenTrack = factory.createVideoTrack("promocoes-screen-track", source)
        screenTrack?.setEnabled(true)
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
        try { screenCapturer?.stopCapture() } catch (_: Exception) { }
        screenTrack?.setEnabled(false)
        screenTrack?.dispose()
        screenTrack = null
        screenCapturer?.dispose()
        screenCapturer = null
        surfaceTextureHelper?.dispose()
        surfaceTextureHelper = null
        videoSource?.dispose()
        videoSource = null
        peerFactory?.dispose()
        peerFactory = null
        eglBase?.release()
        eglBase = null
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