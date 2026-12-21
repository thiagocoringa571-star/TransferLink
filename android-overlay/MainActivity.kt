package com.transferlink.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private val selectedCategories = linkedSetOf<String>()
    private var destinationTree: Uri? = null
    private var activeReceiver: WebRtcReceiver? = null
    private var receiverStatusView: TextView? = null
    private val folderRequestCode = 701

    private data class Category(val id: String, val title: String, val detail: String)

    private val categories = listOf(
        Category("apps", "Aplicativos e dados dos aplicativos",
            "Identificar os aplicativos instalados no celular antigo e preparar a migração. Restaurar dados e configurações quando houver suporte oficial do Android ou do próprio aplicativo. Alguns aplicativos exigirão novo acesso."),
        Category("accounts", "Contas e e-mails",
            "Preparar a migração de contas por mecanismos oficiais. Senhas e sessões privadas não serão extraídas; alguns serviços pedirão autenticação no novo aparelho."),
        Category("contacts", "Contatos", "Transferência mediante autorização no celular antigo."),
        Category("calendar", "Calendário", "Eventos e calendários mediante autorização."),
        Category("messages", "SMS e histórico de chamadas",
            "Disponibilidade depende das permissões, do aplicativo padrão e dos mecanismos de backup permitidos pelo Android."),
        Category("photos", "Fotos e vídeos", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("audio", "Músicas e áudios", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("documents", "Documentos, downloads e pastas", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("interface", "Interface e aparência",
            "Reproduzir o máximo possível da tela inicial do celular antigo: papel de parede, ícones dos aplicativos migrados, posição, pastas, atalhos e widgets compatíveis. Incluir tamanho da fonte, exibição, toques e tema quando permitido. Não inclui a tela de bloqueio. A disposição depende do Android, fabricante e launcher.")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    private fun baseScreen() {
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun showHome() {
        baseScreen()
        text("TransferLink", 30f)
        text("Assistente de migração entre celulares", 19f)
        text("Prepare o celular novo para receber o máximo possível de aplicativos, dados e configurações do antigo.", 16f)
        button("Preparar migração neste celular") { showSelection() }
        button("Acesso avançado e preparação do Android") { showAdvancedAccess() }
        button("Como funcionará a transferência") {
            info("Migração completa",
                "1. No celular novo, você escolhe o que deseja receber.\n\n" +
                "2. O celular antigo identifica os dados disponíveis e pede sua autorização.\n\n" +
                "3. O TransferLink combina transferência direta com os mecanismos oficiais de backup e migração.\n\n" +
                "4. O novo aparelho restaura os itens compatíveis e verifica o resultado.\n\n" +
                "A migração real e a restauração ainda precisam ser implementadas.")
        }
        button("Segurança e limitações") {
            info("Segurança",
                "O botão de acesso avançado não desativa as proteções do Android. Ele ajuda a abrir as configurações oficiais e conceder permissões autorizadas. " +
                "Dados privados, senhas e sessões de outros aplicativos não podem ser copiados à força. O servidor de sinalização não deve armazenar o conteúdo transferido.")
        }
        text("Estado: seleção de arquivos e recebimento por WebRTC implementados no código; transferência real entre aparelhos ainda precisa de teste. As demais categorias de migração ainda não estão integradas.", 14f)
    }

    private fun showAdvancedAccess() {
        baseScreen()
        text("Acesso avançado à transferência", 25f)
        text("Prepare o Android para permitir a migração mais completa possível. Estas opções abrem configurações oficiais; nenhuma proteção é desligada.", 15f)
        button("Ver backup e opções de privacidade do Android") {
            openSettings(Settings.ACTION_PRIVACY_SETTINGS, "Não foi possível abrir as opções de privacidade neste aparelho.")
        }
        button("Abrir permissões do TransferLink") {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            try { startActivity(intent) } catch (_: Exception) {
                info("Configurações indisponíveis", "Abra Configurações do Android e procure TransferLink em Aplicativos.")
            }
        }
        text("O que este assistente prepara:", 17f)
        text("• Permissões para arquivos e mídias, quando necessárias.\n• Backup e restauração oferecidos pelo Android.\n• Autorizações para contatos, calendário e outros dados compatíveis.\n• Identificação dos aplicativos que oferecem migração oficial.\n• Restauração da aparência e da tela inicial quando o launcher permitir.", 14f)
        text("Importante: o Android e cada aplicativo controlam quais dados privados podem ser restaurados. Alguns aplicativos podem pedir que você entre novamente.", 14f)
        button("Voltar") { showHome() }
    }

    private fun openSettings(action: String, fallback: String) {
        try { startActivity(Intent(action)) } catch (_: Exception) {
            info("Configuração não disponível", fallback)
        }
    }

    private fun showSelection() {
        baseScreen()
        text("O que deseja migrar?", 26f)
        text("Marque as categorias no celular novo. A disponibilidade será confirmada quando o celular antigo estiver conectado e autorizar o acesso.", 15f)
        categories.forEach { category ->
            val check = CheckBox(this).apply {
                text = category.title
                textSize = 17f
                isChecked = selectedCategories.contains(category.id)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedCategories.add(category.id) else selectedCategories.remove(category.id)
                }
                setPadding(0, 12, 0, 4)
            }
            root.addView(check)
            text(category.detail, 13f)
        }
        button("Gerar link para o celular antigo") {
            if (selectedCategories.isEmpty()) {
                info("Selecione uma categoria", "Marque pelo menos uma categoria antes de gerar o link.")
            } else {
                chooseDestinationFolder()
            }
        }
        button("Voltar") { showHome() }
    }


    private fun chooseDestinationFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, folderRequestCode)
        } catch (_: Exception) {
            info("Pasta indisponível", "Não foi possível abrir a seleção de pasta neste aparelho.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != folderRequestCode) return
        if (resultCode != RESULT_OK || data?.data == null) {
            info("Transferência cancelada", "Escolha uma pasta de destino para receber os arquivos.")
            return
        }
        val tree = data.data!!
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try { contentResolver.takePersistableUriPermission(tree, flags) } catch (_: Exception) {}
        destinationTree = tree
        createPairingLink()
    }

    private fun createPairingLink() {
        val chosen = selectedCategories.toList()
        info("Preparando conexão", "Vamos gerar um link temporário para abrir no aparelho antigo. O link expira em até duas horas.")
        Thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL("https://transferlink-relay.promocoesshoppbr.workers.dev/api/sessions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                val payload = JSONObject().put("selectedCategories", org.json.JSONArray(chosen)).toString()
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val response = stream.bufferedReader().use { it.readText() }
                if (code !in 200..299) throw IllegalStateException("Servidor respondeu HTTP $code.")
                val data = JSONObject(response)
                val senderUrl = data.getString("senderUrl")
                val receiverToken = data.getString("receiverToken")
                val sessionId = data.getString("sessionId")
                runOnUiThread {
                    val tree = destinationTree
                    if (tree == null) {
                        info("Pasta de destino ausente", "Escolha novamente a pasta de destino e gere outro link.")
                        return@runOnUiThread
                    }
                    try {
                        activeReceiver?.stop()
                        activeReceiver = WebRtcReceiver(
                            this,
                            sessionId,
                            receiverToken,
                            IncomingFileAssembler(contentResolver, tree) { _, fileName ->
                                runOnUiThread { info("Arquivo recebido", "$fileName foi recebido e verificado.") }
                            },
                            { status -> runOnUiThread { updateReceiverStatus(status) } },
                            { catalog -> runOnUiThread { showFileCatalog(catalog) } },
                            {
                                activeReceiver = null
                                runOnUiThread { updateReceiverStatus("Receptor encerrado.") }
                            }
                        )
                        showReceiverScreen(senderUrl)
                    } catch (error: Exception) {
                        info("Não foi possível preparar o receptor", error.message ?: "Verifique o aplicativo e tente novamente.")
                    }
                }
                // Token is used only in memory for this active session; it is not logged or persisted.
            } catch (error: Exception) {
                runOnUiThread {
                    info("Não foi possível gerar o link", error.message ?: "Verifique a conexão com a internet e tente novamente.")
                }
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private fun showReceiverScreen(senderUrl: String) {
        baseScreen()
        text("TransferLink — receptor", 26f)
        text("No celular antigo, abra o link e autorize uma pasta uma única vez. A lista de arquivos aparecerá aqui; selecione neste celular novo o que deseja receber.", 15f)
        receiverStatusView = TextView(this).apply {
            text = "Preparando conexão segura…"
            textSize = 16f
            setPadding(0, 20, 0, 24)
        }
        root.addView(receiverStatusView)
        text("Link temporário (válido por até duas horas):", 14f)
        text(senderUrl, 13f)
        button("Compartilhar link com o celular antigo") {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, senderUrl)
            }
            startActivity(Intent.createChooser(share, "Enviar link para o aparelho antigo"))
        }
        button("Copiar link") {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Link TransferLink", senderUrl))
            updateReceiverStatus("Link copiado. Envie-o ao celular antigo.")
        }
        button("Encerrar sessão") {
            activeReceiver?.stop()
            activeReceiver = null
            updateReceiverStatus("Sessão encerrada.")
        }
        text("O navegador antigo compartilha somente os arquivos da pasta autorizada. Esta versão lista até 100 arquivos por sessão. Contatos, SMS, dados privados de aplicativos e configurações não são acessados por esse fluxo.", 13f)
    }

    private fun showFileCatalog(catalog: List<JSONObject>) {
        if (catalog.isEmpty()) {
            updateReceiverStatus("A pasta autorizada não contém arquivos disponíveis.")
            return
        }
        val labels = catalog.map { item ->
            val name = item.optString("name")
            val size = item.optLong("size")
            name + " (" + android.text.format.Formatter.formatFileSize(this, size) + ")"
        }.toTypedArray()
        val checked = BooleanArray(catalog.size)
        AlertDialog.Builder(this)
            .setTitle("Escolha os arquivos neste celular")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Transferir selecionados") { _, _ ->
                val ids = catalog.indices.filter { checked[it] }.map { catalog[it].optString("id") }
                try {
                    activeReceiver?.requestFiles(ids)
                } catch (error: Exception) {
                    info("Não foi possível iniciar", error.message ?: "Tente novamente.")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
        updateReceiverStatus(catalog.size.toString() + " arquivos encontrados. Escolha os arquivos nesta tela.")
    }

    private fun updateReceiverStatus(message: String) {
        receiverStatusView?.text = message
    }

    override fun onDestroy() {
        activeReceiver?.stop()
        activeReceiver = null
        receiverStatusView = null
        super.onDestroy()
    }

    private fun text(value: String, size: Float) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            setTextColor(android.graphics.Color.rgb(230, 105, 20))
            setPadding(0, 0, 0, 18)
        })
    }

    private fun button(label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            setTextColor(android.graphics.Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                android.graphics.Color.rgb(242, 126, 28)
            )
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        })
    }

    private fun info(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Entendi", null)
            .show()
    }
}
