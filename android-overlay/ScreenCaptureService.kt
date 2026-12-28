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
import org.webrtc.PeerConnection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.json.JSONArray
import org.json.JSONObject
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
    private var peerConnection: PeerConnection? = null
    private var activeSessionId: String? = null
    private var signalingStarted = false
    private var remoteIceSeen = 0
    private val signalingHandler = Handler(Looper.getMainLooper())
    private val signalingNetwork = Executors.newSingleThreadExecutor()
    private val pendingTask = object : Runnable { override fun run() { pollPendingSession(); if (activeSessionId == null) signalingHandler.postDelayed(this, 3000) } }
    private val answerTask = object : Runnable { override fun run() { pollAnswerAndCandidates(); if (activeSessionId != null) signalingHandler.postDelayed(this, 1200) } }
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
            signalingHandler.post(pendingTask)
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

    private fun decryptDeviceToken(): String? {
        val prefs = getSharedPreferences("promocoes_secure_state", MODE_PRIVATE)
        val encrypted = prefs.getString("device_token_ciphertext", null) ?: return null
        val ivText = prefs.getString("device_token_iv", null) ?: return null
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secretKey = keyStore.getKey("promocoes_enrollment_key", null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    private fun pollPendingSession() {
        if (activeSessionId != null) return
        val prefs = getSharedPreferences("promocoes_secure_state", MODE_PRIVATE)
        val enrollmentId = prefs.getString("device_enrollment_id", null) ?: return
        signalingNetwork.execute {
            try {
                val token = decryptDeviceToken() ?: return@execute
                val connection = (URL("$workerBase/api/enrollment-links/$enrollmentId/pending-session").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("Authorization", "Bearer $token"); setRequestProperty("Content-Type", "application/json"); doOutput = true
                }
                connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) return@execute
                val result = JSONObject(body)
                if (result.optBoolean("pending")) {
                    val id = result.optString("sessionId")
                    if (id.matches(Regex("^[a-fA-F0-9-]{36}$"))) {
                        activeSessionId = id
                        startPeerConnection(token, id, result.optJSONArray("iceServers") ?: JSONArray())
                    }
                }
            } catch (_: Exception) { }
        }
    }

    private fun startPeerConnection(token: String, sessionId: String, iceJson: JSONArray) {
        if (signalingStarted || screenTrack == null || peerFactory == null) return
        signalingStarted = true
        try {
            val servers = mutableListOf<PeerConnection.IceServer>()
            for (i in 0 until iceJson.length()) {
                val item = iceJson.optJSONObject(i) ?: continue
                val urls = item.opt("urls")
                val urlList = if (urls is JSONArray) (0 until urls.length()).mapNotNull { urls.optString(it).takeIf(String::isNotBlank) } else listOfNotNull((urls as? String)?.takeIf(String::isNotBlank))
                if (urlList.isEmpty()) continue
                val builder = PeerConnection.IceServer.builder(urlList)
                if (item.has("username")) builder.setUsername(item.optString("username"))
                if (item.has("credential")) builder.setPassword(item.optString("credential"))
                servers.add(builder.createIceServer())
            }
            val config = PeerConnection.RTCConfiguration(servers)
            val observer = object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate ?: return
                    signalingNetwork.execute { postSignal(sessionId, token, "ice/sender", JSONObject().put("candidate", candidate.sdp).put("sdpMid", candidate.sdpMid).put("sdpMLineIndex", candidate.sdpMLineIndex)) }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: org.webrtc.MediaStream?) {}
                override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
                override fun onDataChannel(channel: org.webrtc.DataChannel?) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {}
            }
            val pc = peerFactory?.createPeerConnection(config, observer) ?: throw IllegalStateException("Não foi possível criar a conexão WebRTC.")
            peerConnection = pc
            signalingNetwork.execute {
                try {
                    val enrollmentId = getSharedPreferences("promocoes_secure_state", MODE_PRIVATE).getString("device_enrollment_id", "") ?: ""
                    val ack = (URL("$workerBase/api/enrollment-links/$enrollmentId/pending-session/ack").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"; connectTimeout = 8000; readTimeout = 8000; doOutput = true
                        setRequestProperty("Authorization", "Bearer $token"); setRequestProperty("Content-Type", "application/json")
                    }
                    ack.outputStream.use { it.write(JSONObject().put("sessionId", sessionId).toString().toByteArray(Charsets.UTF_8)) }
                    ack.responseCode
                    ack.disconnect()
                } catch (_: Exception) { }
            }
            pc.addTrack(screenTrack, listOf("promocoes-screen-stream"))
            pc.createOffer(object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription?) {
                    if (description == null) return
                    pc.setLocalDescription(object : SdpObserver {
                        override fun onSetSuccess() {
                            signalingNetwork.execute {
                                val payload = JSONObject().put("type", description.type.canonicalForm()).put("sdp", description.description)
                                postSignal(sessionId, token, "offer", payload)
                                signalingHandler.post(answerTask)
                            }
                        }
                        override fun onSetFailure(error: String?) { signalingStarted = false }
                        override fun onCreateSuccess(description: SessionDescription?) {}
                        override fun onCreateFailure(error: String?) { signalingStarted = false }
                    }, description)
                }
                override fun onSetSuccess() {}
                override fun onSetFailure(error: String?) { signalingStarted = false }
                override fun onCreateFailure(error: String?) { signalingStarted = false }
            }, MediaConstraints())
        } catch (_: Exception) { signalingStarted = false }
    }

    private fun postSignal(sessionId: String, token: String, channel: String, payload: JSONObject): Boolean {
        return try {
            val connection = (URL("$workerBase/api/sessions/$sessionId/signal/$channel").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 10000; readTimeout = 10000; doOutput = true
                setRequestProperty("Authorization", "Bearer $token"); setRequestProperty("Content-Type", "application/json")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            connection.disconnect()
            code in 200..299
        } catch (_: Exception) { false }
    }

    private fun pollAnswerAndCandidates() {
        val sessionId = activeSessionId ?: return
        signalingNetwork.execute {
            try {
                val token = decryptDeviceToken() ?: return@execute
                val pc = peerConnection ?: return@execute
                val answerConnection = (URL("$workerBase/api/sessions/$sessionId/signal/answer").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val answerCode = answerConnection.responseCode
                val answerBody = (if (answerCode in 200..299) answerConnection.inputStream else answerConnection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                answerConnection.disconnect()
                if (answerCode == 410) {
                    signalingHandler.post { endPeerSessionAndResume() }
                    return@execute
                }
                val answer = if (answerCode in 200..299) JSONObject(answerBody).optJSONObject("description") else null
                if (answer != null && pc.remoteDescription == null) {
                    pc.setRemoteDescription(object : SdpObserver {
                        override fun onSetSuccess() {}
                        override fun onSetFailure(error: String?) {}
                        override fun onCreateSuccess(description: SessionDescription?) {}
                        override fun onCreateFailure(error: String?) {}
                    }, SessionDescription(SessionDescription.Type.ANSWER, answer.optString("sdp")))
                }
                val iceConnection = (URL("$workerBase/api/sessions/$sessionId/signal/ice/receiver").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val iceCode = iceConnection.responseCode
                val iceBody = (if (iceCode in 200..299) iceConnection.inputStream else iceConnection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                iceConnection.disconnect()
                if (iceCode in 200..299) {
                    val candidates = JSONObject(iceBody).optJSONArray("candidates") ?: JSONArray()
                    for (i in remoteIceSeen until candidates.length()) {
                        val c = candidates.optJSONObject(i) ?: continue
                        val candidate = IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), c.optString("candidate"))
                        try { pc.addIceCandidate(candidate) } catch (_: Exception) { }
                    }
                    remoteIceSeen = candidates.length()
                }
            } catch (_: Exception) { }
        }
    }

    private fun endPeerSessionAndResume() {
        signalingHandler.removeCallbacks(answerTask)
        try { peerConnection?.close() } catch (_: Exception) { }
        try { peerConnection?.dispose() } catch (_: Exception) { }
        peerConnection = null
        activeSessionId = null
        signalingStarted = false
        remoteIceSeen = 0
        signalingHandler.removeCallbacks(pendingTask)
        signalingHandler.post(pendingTask)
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
        signalingHandler.removeCallbacks(pendingTask)
        signalingHandler.removeCallbacks(answerTask)
        peerConnection?.close()
        peerConnection?.dispose()
        peerConnection = null
        activeSessionId = null
        remoteIceSeen = 0
        signalingNetwork.shutdownNow()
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