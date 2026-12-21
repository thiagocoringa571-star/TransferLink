package com.transferlink.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.webrtc.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Receiver-side WebRTC signaling and DataChannel lifecycle.
 * The old phone's browser remains the sender; file writes are delegated to IncomingFileAssembler.
 */
class WebRtcReceiver(
    context: Context,
    private val sessionId: String,
    private val token: String,
    private val assembler: IncomingFileAssembler,
    private val onStatus: (String) -> Unit,
    private val onCatalog: (List<JSONObject>) -> Unit,
    private val onClosed: () -> Unit
) {
    companion object {
        private const val BASE = "https://transferlink-relay.promocoesshoppbr.workers.dev"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val factory: PeerConnectionFactory
    private val peer: PeerConnection
    private var channel: DataChannel? = null
    @Volatile private var remoteDescriptionSet = false
    @Volatile private var remoteDescriptionPending = false
    private val seenCandidates = mutableSetOf<String>()
    @Volatile private var stopped = false
    @Volatile private var currentFileName: String? = null

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val config = PeerConnection.RTCConfiguration(
            listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        )
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                postStatus(when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> "Celulares conectados. Aguardando arquivos…"
                    PeerConnection.IceConnectionState.DISCONNECTED -> "Conexão interrompida. Tentando recuperar…"
                    PeerConnection.IceConnectionState.FAILED -> "A conexão direta falhou nesta rede. A rede pode exigir suporte TURN."
                    else -> "Preparando conexão segura…"
                })
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(candidate: IceCandidate) {
                executor.execute {
                    try {
                        post("/candidate", JSONObject()
                            .put("candidate", candidate.sdp)
                            .put("sdpMid", candidate.sdpMid)
                            .put("sdpMLineIndex", candidate.sdpMLineIndex))
                    } catch (_: Exception) { postStatus("Não foi possível enviar os dados de conexão.") }
                }
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(dataChannel: DataChannel) { attachChannel(dataChannel) }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<MediaStream>) {}
        }) ?: throw IllegalStateException("Não foi possível iniciar o mecanismo WebRTC.")

        channel = peer.createDataChannel("transferlink-files", DataChannel.Init().apply { ordered = true })
        channel?.let { attachChannel(it) }
        startOffer()
    }

    private fun attachChannel(dataChannel: DataChannel) {
        channel = dataChannel
        dataChannel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (dataChannel.state() == DataChannel.State.OPEN) postStatus("Conectado ao celular antigo. Pronto para receber arquivos.")
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                try {
                    val bytes = ByteArray(buffer.data.remaining())
                    buffer.data.get(bytes)
                    if (buffer.binary) {
                        assembler.acceptBinary(bytes)
                    } else {
                        val message = String(bytes, Charsets.UTF_8)
                        val control = JSONObject(message)
                        if (control.optString("type") == "file-catalog") {
                            val array = control.optJSONArray("files") ?: return
                            val items = (0 until array.length()).map { array.getJSONObject(it) }
                            handler.post { if (!stopped) onCatalog(items) }
                            return
                        }
                        if (control.optString("type") == "file-start") {
                            currentFileName = control.optString("name")
                        }
                        val saved = assembler.acceptText(message)
                        if (saved != null) {
                            val completedName = currentFileName ?: control.optString("name")
                            val acknowledgement = JSONObject()
                                .put("type", "file-received")
                                .put("name", completedName)
                            dataChannel.send(DataChannel.Buffer(
                                ByteBuffer.wrap(acknowledgement.toString().toByteArray(Charsets.UTF_8)),
                                false
                            ))
                            currentFileName = null
                            postStatus("Arquivo recebido, gravado e verificado.")
                        }
                    }
                } catch (error: Exception) {
                    postStatus(error.message ?: "Falha ao receber arquivo. A transferência foi interrompida.")
                    stop()
                }
            }
        })
    }

    fun requestFiles(ids: List<String>) {
        val active = channel ?: throw IllegalStateException("Canal de transferência indisponível.")
        check(active.state() == DataChannel.State.OPEN) { "Celulares ainda não estão conectados." }
        require(ids.isNotEmpty()) { "Selecione pelo menos um arquivo." }
        val payload = JSONObject()
            .put("type", "request-files")
            .put("ids", org.json.JSONArray(ids))
        check(active.send(DataChannel.Buffer(
            ByteBuffer.wrap(payload.toString().toByteArray(Charsets.UTF_8)),
            false
        ))) { "Não foi possível solicitar os arquivos ao celular antigo." }
        postStatus("Solicitando os arquivos selecionados no celular novo…")
    }

    private fun startOffer() {
        postStatus("Solicitando conexão ao celular antigo…")
        peer.createOffer(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                peer.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        executor.execute {
                            try {
                                post("/offer", JSONObject().put("type", description.type.canonicalForm()).put("sdp", description.description))
                                pollSignals()
                            } catch (error: Exception) {
                                postStatus(error.message ?: "Não foi possível iniciar o pareamento.")
                            }
                        }
                    }
                    override fun onSetFailure(error: String) { postStatus("Falha ao preparar a conexão: $error") }
                    override fun onCreateSuccess(description: SessionDescription) {}
                    override fun onCreateFailure(error: String) {}
                }, description)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String) { postStatus("Não foi possível criar a conexão: $error") }
            override fun onSetFailure(error: String) {}
        }, MediaConstraints())
    }

    private fun pollSignals() {
        if (stopped) return
        try {
            val signals = get("/signals")
            val answer = signals.optJSONObject("answer")
            if (answer != null && !remoteDescriptionSet && !remoteDescriptionPending) {
                remoteDescriptionPending = true
                val type = SessionDescription.Type.fromCanonicalForm(answer.getString("type"))
                peer.setRemoteDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        remoteDescriptionSet = true
                        remoteDescriptionPending = false
                        postStatus("Resposta do celular antigo recebida. Finalizando conexão…")
                    }
                    override fun onSetFailure(error: String) {
                        remoteDescriptionPending = false
                        postStatus("Falha ao validar a resposta: $error")
                    }
                    override fun onCreateSuccess(description: SessionDescription) {}
                    override fun onCreateFailure(error: String) { remoteDescriptionPending = false }
                }, SessionDescription(type, answer.getString("sdp")))
            }
            val candidates = signals.optJSONArray("candidates")
            if (remoteDescriptionSet && candidates != null) {
                for (i in 0 until candidates.length()) {
                    val item = candidates.getJSONObject(i)
                    val id = item.optString("id")
                    if (id.isBlank() || !seenCandidates.add(id)) continue
                    val c = item.getJSONObject("candidate")
                    peer.addIceCandidate(IceCandidate(
                        c.optString("sdpMid"),
                        c.optInt("sdpMLineIndex"),
                        c.getString("candidate")
                    ))
                }
            }
        } catch (error: Exception) {
            postStatus(error.message ?: "Aguardando o celular antigo…")
        }
        handler.postDelayed({ executor.execute { pollSignals() } }, 1500)
    }

    private fun get(path: String): JSONObject = request("GET", path, null)
    private fun post(path: String, body: JSONObject): JSONObject = request("POST", path, body)

    private fun request(method: String, path: String, body: JSONObject?): JSONObject {
        val connection = (URL("$BASE/api/sessions/$sessionId$path").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("Servidor respondeu HTTP $code.")
            return JSONObject(text)
        } finally { connection.disconnect() }
    }

    private fun postStatus(message: String) { handler.post { if (!stopped) onStatus(message) } }

    fun stop() {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        try { assembler.close() } catch (_: Exception) {}
        try { channel?.close() } catch (_: Exception) {}
        try { peer.close() } catch (_: Exception) {}
        try { factory.dispose() } catch (_: Exception) {}
        executor.shutdownNow()
        handler.post { onClosed() }
    }
}
