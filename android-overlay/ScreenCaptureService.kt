package com.transferlink.app

import android.app.Notification
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.view.WindowManager
import android.os.HandlerThread
import org.webrtc.PeerConnectionFactory
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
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
 * Captura consentida de um display virtual independente.
 * O display virtual não espelha a tela física: não é usado AUTO_MIRROR.
 * A imagem RGBA do ImageReader é convertida para I420 e entregue ao WebRTC.
 * O lançamento de aplicativos de terceiros nesse display depende de permissões
 * e suporte do Android/fabricante e será tratado em etapa própria.
 */
class ScreenCaptureService : Service() {
    private var peerFactory: PeerConnectionFactory? = null
    private var videoSource: VideoSource? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureStarted = false
    private var releasingCapture = false
    private var screenTrack: VideoTrack? = null
    private var peerConnection: PeerConnection? = null
    private var activeSessionId: String? = null
    private var signalingStarted = false
    private var remoteIceSeen = 0
    private var commandPollInFlight = false
    private val inFlightCommandIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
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
        if (intent?.action == ACTION_LAUNCH_PACKAGE) {
            val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
            val message = launchPackageOnVirtualDisplay(packageName)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
            return START_NOT_STICKY
        }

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
            startCapture(resultData, resultCode)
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

    private fun startCapture(resultData: Intent, resultCode: Int) {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        // I420 exige dimensões pares. Mantemos a resolução do aparelho, sem
        // criar qualquer superfície que copie o display físico.
        val width = (metrics.widthPixels.coerceAtLeast(2) / 2) * 2
        val height = (metrics.heightPixels.coerceAtLeast(2) / 2) * 2
        captureWidth = width
        captureHeight = height

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
        )
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        peerFactory = factory
        val source = factory.createVideoSource(true)
        videoSource = source
        source.capturerObserver.onCapturerStarted(true)
        captureStarted = true
        screenTrack = factory.createVideoTrack("promocoes-virtual-display-track", source)
        screenTrack?.setEnabled(true)

        val densityDpi = metrics.densityDpi.coerceAtLeast(1)
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        val thread = HandlerThread("PromocoesVirtualDisplayFrames")
        thread.start()
        imageThread = thread
        val handler = Handler(thread.looper)
        imageHandler = handler
        reader.setOnImageAvailableListener({ imageSource ->
            val image = try { imageSource.acquireLatestImage() } catch (_: Exception) { null }
            if (image != null) {
                try { publishI420Frame(image) } catch (_: Exception) { } finally { image.close() }
            }
        }, handler)

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        val projection = projectionManager.getMediaProjection(
            resultCode, resultData
        ) ?: throw IllegalStateException("O Android não forneceu a autorização de projeção.")
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                releaseCapture()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, handler)

        // OWN_CONTENT_ONLY é essencial em displays PUBLIC: impede que o Android
        // faça espelhamento automático da tela física quando não há janelas próprias.
        // AUTO_MIRROR não é habilitado.
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        virtualDisplay = projection.createVirtualDisplay(
            "PromocoesDaShoppe-Virtual",
            width,
            height,
            densityDpi,
            flags,
            reader.surface,
            null,
            handler
        ) ?: throw IllegalStateException("Não foi possível criar o display virtual.")
    }

    private fun publishI420Frame(image: Image) {
        val source = videoSource ?: return
        val plane = image.planes.firstOrNull() ?: return
        val rgba = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = captureWidth
        val height = captureHeight
        if (width < 2 || height < 2 || pixelStride < 4) return

        val frameBuffer = JavaI420Buffer.allocate(width, height)
        try {
            val yPlane = frameBuffer.dataY
            val uPlane = frameBuffer.dataU
            val vPlane = frameBuffer.dataV
            val yStride = frameBuffer.strideY
            val uStride = frameBuffer.strideU
            val vStride = frameBuffer.strideV

            fun channel(x: Int, y: Int, component: Int): Int {
                val offset = y * rowStride + x * pixelStride + component
                return rgba.get(offset).toInt() and 0xFF
            }
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val r = channel(x, y, 0)
                    val g = channel(x, y, 1)
                    val b = channel(x, y, 2)
                    val value = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
                    yPlane.put(y * yStride + x, value.toByte())
                }
            }
            for (y in 0 until height step 2) {
                for (x in 0 until width step 2) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dy in 0..1) for (dx in 0..1) {
                        rSum += channel(x + dx, y + dy, 0)
                        gSum += channel(x + dx, y + dy, 1)
                        bSum += channel(x + dx, y + dy, 2)
                    }
                    val r = rSum / 4
                    val g = gSum / 4
                    val b = bSum / 4
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val chromaIndex = (y / 2) * uStride + (x / 2)
                    uPlane.put(chromaIndex, u.toByte())
                    vPlane.put((y / 2) * vStride + (x / 2), v.toByte())
                }
            }
            val frame = VideoFrame(frameBuffer, 0, System.nanoTime())
            try { source.capturerObserver.onFrameCaptured(frame) } finally { frame.release() }
        } finally {
            frameBuffer.release()
        }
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
                pollAndDispatchControlCommands(sessionId, token)
            } catch (_: Exception) { }
        }
    }

    /**
     * Busca comandos autenticados do controlador e os envia ao serviço de
     * acessibilidade explicitamente habilitado pelo usuário. Os gestos são
     * direcionados ao display virtual da sessão, nunca ao display físico.
     */
    private fun pollAndDispatchControlCommands(sessionId: String, token: String) {
        if (commandPollInFlight) return
        commandPollInFlight = true
        try {
            val displayId = virtualDisplay?.display?.displayId ?: return
            val connection = (URL("$workerBase/api/sessions/$sessionId/control-commands").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 6000; readTimeout = 6000
                setRequestProperty("Authorization", "Bearer $token")
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            connection.disconnect()
            if (code == 410) {
                signalingHandler.post { endPeerSessionAndResume() }
                return
            }
            if (code !in 200..299) return
            val commands = JSONObject(body).optJSONArray("commands") ?: JSONArray()
            for (i in 0 until commands.length()) {
                val command = commands.optJSONObject(i) ?: continue
                val commandId = command.optString("id")
                if (!commandId.matches(Regex("^[a-fA-F0-9-]{36}$"))) continue
                if (!inFlightCommandIds.add(commandId)) continue
                val type = command.optString("type")
                val accepted = when (type) {
                    "tap", "swipe" -> RemoteAccessibilityService.dispatchRemoteGesture(
                        displayId = displayId,
                        type = type,
                        x = command.optDouble("x", -1.0),
                        y = command.optDouble("y", -1.0),
                        x2 = command.optDouble("x2", -1.0),
                        y2 = command.optDouble("y2", -1.0),
                        durationMs = command.optInt("durationMs", 350)
                    ) { completed ->
                        signalingNetwork.execute {
                            try {
                                // Só confirma a fila depois que o Android concluir o gesto.
                                if (completed) acknowledgeControlCommand(sessionId, token, commandId)
                            } finally {
                                inFlightCommandIds.remove(commandId)
                            }
                        }
                    }
                    else -> false
                }
                if (!accepted) {
                    inFlightCommandIds.remove(commandId)
                    break
                }
            }
        } catch (_: Exception) {
            // Mantém comandos não executados na fila para uma nova tentativa.
        } finally {
            commandPollInFlight = false
        }
    }

    private fun acknowledgeControlCommand(sessionId: String, token: String, commandId: String) {
        try {
            val connection = (URL("$workerBase/api/sessions/$sessionId/control-commands/ack").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 6000; readTimeout = 6000; doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            connection.outputStream.use {
                it.write(JSONObject().put("commandId", commandId).toString().toByteArray(Charsets.UTF_8))
            }
            connection.responseCode
            connection.disconnect()
        } catch (_: Exception) { }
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

    /**
     * Tenta abrir um aplicativo explicitamente solicitado no display virtual ativo.
     * O Android pode bloquear aplicativos de terceiros em displays criados por MediaProjection;
     * nesse caso a falha é informada, sem tentar contornar a política do sistema.
     */
    private fun launchPackageOnVirtualDisplay(packageName: String): String {
        val display = virtualDisplay ?: return "Display virtual ainda não está ativo."
        if (mediaProjection == null) return "A autorização de captura não está ativa."
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return "Este Android não oferece ActivityOptions.setLaunchDisplayId."
        }
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            return "Este aparelho não declara suporte a atividades em telas secundárias."
        }
        if (!packageName.matches(Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$"))) {
            return "Identificador de aplicativo inválido."
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return "O aplicativo solicitado não está instalado ou não possui tela inicial."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            val displayId = display.display.displayId
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                if (!activityManager.isActivityStartAllowedOnDisplay(this, displayId, launchIntent)) {
                    return "Android bloqueou a abertura de $packageName neste display virtual. Apps de terceiros podem ser proibidos por segurança."
                }
            }
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            startActivity(launchIntent, options.toBundle())
            "Solicitação de abertura enviada para $packageName no display virtual."
        } catch (_: SecurityException) {
            "Android negou a abertura de $packageName no display virtual por política de segurança."
        } catch (_: Exception) {
            "Não foi possível abrir $packageName no display virtual neste aparelho."
        }
    }

    private fun buildNotification(statusText: String = "PROMOÇÕES"): Notification {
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
            .setContentText(statusText)
            .setOngoing(true)
            .build()
    }

    private fun releaseCapture() {
        if (releasingCapture) return
        releasingCapture = true
        try { virtualDisplay?.release() } catch (_: Exception) { }
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
        imageReader = null
        try { imageThread?.quitSafely() } catch (_: Exception) { }
        imageThread = null
        imageHandler = null
        try { mediaProjection?.stop() } catch (_: Exception) { }
        mediaProjection = null
        screenTrack?.setEnabled(false)
        screenTrack?.dispose()
        screenTrack = null
        if (captureStarted) {
            try { videoSource?.capturerObserver?.onCapturerStopped() } catch (_: Exception) { }
            captureStarted = false
        }
        videoSource?.dispose()
        videoSource = null
        peerFactory?.dispose()
        peerFactory = null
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
        // Ação interna: só deve ser chamada após validação de sessão e autorização do usuário.
        const val ACTION_LAUNCH_PACKAGE = "com.transferlink.app.action.LAUNCH_ON_VIRTUAL_DISPLAY"
        const val EXTRA_PACKAGE_NAME = "package_name"
        private const val NOTIFICATION_ID = 4107
    }
}