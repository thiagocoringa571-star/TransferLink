package com.transferlink.app

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONObject
import java.io.OutputStream
import java.security.MessageDigest

/**
 * File-by-file receiver for the TransferLink DataChannel protocol.
 *
 * The user must first choose a destination folder with ACTION_OPEN_DOCUMENT_TREE
 * and grant access. This class writes each file directly to that folder; it does
 * not keep whole files in memory.
 *
 * UI/WebRTC integration is intentionally kept outside this class.
 */
class IncomingFileAssembler(
    private val resolver: ContentResolver,
    private val destinationTree: Uri,
    private val onFileSaved: (Uri, String) -> Unit = { _, _ -> }
) {
    companion object {
        private const val MAX_FILE_BYTES = 20L * 1024L * 1024L * 1024L
        private const val MAX_FILES_PER_SESSION = 1000
        private const val MAX_NAME_LENGTH = 240
    }

    data class FileInfo(val name: String, val size: Long, val mime: String)

    private var current: FileInfo? = null
    private var currentUri: Uri? = null
    private var output: OutputStream? = null
    private var written = 0L
    private var digest: MessageDigest? = null
    private var completedFiles = 0

    /** Process a UTF-8 JSON control message from the ordered DataChannel. */
    @Synchronized
    fun acceptText(message: String): Uri? {
        val json = JSONObject(message)
        return when (json.optString("type")) {
            "file-start" -> {
                beginFile(json)
                null
            }
            "file-end" -> finishFile(json)
            else -> throw IllegalArgumentException("Mensagem de controle desconhecida.")
        }
    }

    /** Process one binary DataChannel message. Copy the ByteBuffer before calling. */
    @Synchronized
    fun acceptBinary(chunk: ByteArray) {
        val info = current ?: throw IllegalStateException("Bloco recebido fora de um arquivo.")
        val stream = output ?: throw IllegalStateException("Destino do arquivo não está aberto.")
        require(chunk.isNotEmpty()) { "Bloco vazio inválido." }
        require(written + chunk.size.toLong() <= info.size) { "O arquivo excedeu o tamanho informado." }
        stream.write(chunk)
        digest?.update(chunk)
        written += chunk.size.toLong()
    }

    @Synchronized
    fun cancelCurrentFile() {
        closeQuietly()
        currentUri?.let { try { resolver.delete(it, null, null) } catch (_: Exception) { } }
        resetCurrent()
    }

    @Synchronized
    fun close() {
        cancelCurrentFile()
    }

    private fun beginFile(json: JSONObject) {
        check(current == null) { "Já existe um arquivo em andamento." }
        require(completedFiles < MAX_FILES_PER_SESSION) { "Limite de arquivos da sessão atingido." }

        val rawName = json.optString("name", "").trim()
        val safeName = rawName.substringAfterLast('/').substringAfterLast('\\')
            .filter { it >= ' ' && it != '\u007f' }
            .take(MAX_NAME_LENGTH)
        require(safeName.isNotBlank() && safeName != "." && safeName != "..") { "Nome de arquivo inválido." }

        val size = json.optLong("size", -1L)
        require(size in 0..MAX_FILE_BYTES) { "Tamanho de arquivo inválido ou acima do limite de 20 GiB." }

        val requestedMime = json.optString("mime", "application/octet-stream")
        val mime = if (requestedMime.matches(Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+"))) {
            requestedMime
        } else {
            "application/octet-stream"
        }

        val treeId = DocumentsContract.getTreeDocumentId(destinationTree)
        val rootDocument = DocumentsContract.buildDocumentUriUsingTree(destinationTree, treeId)
        val uri = DocumentsContract.createDocument(resolver, rootDocument, mime, safeName)
            ?: throw IllegalStateException("Não foi possível criar o arquivo na pasta escolhida.")

        try {
            val stream = resolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("Não foi possível abrir o arquivo para gravação.")
            current = FileInfo(safeName, size, mime)
            currentUri = uri
            output = stream
            written = 0L
            digest = MessageDigest.getInstance("SHA-256")
        } catch (error: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            throw error
        }
    }

    private fun finishFile(json: JSONObject): Uri {
        val info = current ?: throw IllegalStateException("Finalização recebida sem arquivo aberto.")
        require(json.optString("name") == info.name) { "O nome no encerramento não corresponde ao arquivo atual." }
        require(json.optLong("size", -1L) == info.size) { "O tamanho no encerramento não corresponde ao arquivo atual." }
        require(written == info.size) { "Arquivo incompleto: recebido $written de ${info.size} bytes." }

        val stream = output ?: throw IllegalStateException("Arquivo não está aberto.")
        stream.flush()
        stream.close()
        output = null

        val uri = currentUri ?: throw IllegalStateException("Destino do arquivo ausente.")
        val actualHash = digest?.digest()?.joinToString("") { "%02x".format(it) }
        val expectedHash = json.optString("sha256", "")
        if (expectedHash.isNotBlank() && !actualHash.equals(expectedHash, ignoreCase = true)) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            resetCurrent()
            throw IllegalStateException("A verificação SHA-256 do arquivo falhou.")
        }

        completedFiles++
        onFileSaved(uri, info.name)
        resetCurrent()
        return uri
    }

    private fun closeQuietly() {
        try { output?.close() } catch (_: Exception) { }
        output = null
    }

    private fun resetCurrent() {
        current = null
        currentUri = null
        output = null
        written = 0L
        digest = null
    }
}
