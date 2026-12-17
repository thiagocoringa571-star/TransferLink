package com.transferlink.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("transferlink_private_vault", MODE_PRIVATE) }
    private val alias = "transferlink_vault_aes_key"
    private lateinit var root: LinearLayout
    private var unlocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    override fun onPause() {
        super.onPause()
        unlocked = false
    }

    private fun baseLayout(title: String): LinearLayout {
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 40)
        }
        scroll.addView(root)
        setContentView(scroll)
        addText(title, 26f)
        return root
    }

    private fun addText(value: String, size: Float = 16f) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 12, 0, 12)
        })
    }

    private fun addButton(label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8; bottomMargin = 8 }
        })
    }

    private fun showHome() {
        baseLayout("TransferLink")
        addText("Central de recuperação e migração do seu Android.")
        addText("Esta versão organiza a recuperação. A transferência por link do aparelho antigo ainda será desenvolvida.")
        addButton("Cofre privado de acessos") { authenticateVault() }
        addButton("Aplicativos bancários") { showBankGuide() }
        addButton("Recuperar senhas pelo Google") { showPasswordGuide() }
        addButton("Configurações do Android") { showSettingsGuide() }
        addButton("Sobre segurança e limitações") {
            AlertDialog.Builder(this)
                .setTitle("Proteção dos seus dados")
                .setMessage("O cofre guarda somente informações que você inserir manualmente. Os dados ficam criptografados neste aparelho. O TransferLink não extrai senhas bancárias, códigos temporários ou sessões internas de outros aplicativos.")
                .setPositiveButton("Entendi", null)
                .show()
        }
    }

    private fun showBankGuide() {
        baseLayout("Aplicativos bancários")
        addText("No celular novo, reinstale cada banco pela Google Play Store e faça a validação diretamente no aplicativo oficial.")
        addText("1. Abra a loja oficial.\n2. Procure o nome do seu banco.\n3. Confira se o desenvolvedor é o banco verdadeiro.\n4. Instale e siga a validação oficial.\n5. Nunca informe senha ou código bancário ao TransferLink.")
        addButton("Abrir busca de aplicativos na Play Store") {
            openUrl("https://play.google.com/store/search?q=aplicativos%20bancarios&c=apps")
        }
        addButton("Voltar") { showHome() }
    }

    private fun showPasswordGuide() {
        baseLayout("Senhas e contas Google")
        addText("Use o gerenciador oficial para consultar as senhas sincronizadas com sua Conta Google. Entre somente no site oficial e confirme que está na conta correta.")
        addText("O TransferLink não lê nem importa automaticamente suas senhas. Isso evita expor credenciais.")
        addButton("Abrir Gerenciador de senhas do Google") {
            openUrl("https://passwords.google.com/")
        }
        addButton("Voltar") { showHome() }
    }

    private fun showSettingsGuide() {
        baseLayout("Configurações do Android")
        addText("Algumas preferências podem ser restauradas pela cópia de segurança do próprio Android ou da fabricante. Outras precisam ser configuradas manualmente.")
        addText("Confira no aparelho novo:\n\n• Conta Google e sincronização\n• Rede Wi-Fi e Bluetooth\n• Tela, brilho e tamanho da fonte\n• Toques, sons e notificações\n• Permissões dos aplicativos\n• Contas de e-mail\n• Acessibilidade e idioma")
        addButton("Abrir configurações do Android") {
            try { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            catch (_: Exception) { }
        }
        addButton("Voltar") { showHome() }
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) {
            AlertDialog.Builder(this).setMessage("Não foi possível abrir o link neste aparelho.")
                .setPositiveButton("OK", null).show()
        }
    }

    private fun authenticateVault() {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                unlocked = true
                showVault()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                unlocked = false
                AlertDialog.Builder(this@MainActivity).setMessage("Não foi possível desbloquear o cofre: $errString")
                    .setPositiveButton("OK", null).show()
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Desbloquear cofre privado")
            .setSubtitle("Confirme sua identidade com biometria ou bloqueio de tela")
            .setDeviceCredentialAllowed(true)
            .build()
        prompt.authenticate(info)
    }

    private fun showVault() {
        if (!unlocked) { showHome(); return }
        baseLayout("Cofre privado")
        addText("Os registros são criptografados neste aparelho. Adicione somente dados seus. Não salve códigos temporários de uso único.")
        val records = try { readRecords() } catch (_: Exception) { JSONArray() }
        if (records.length() == 0) addText("Nenhum registro salvo.")
        for (i in 0 until records.length()) {
            val item = records.getJSONObject(i)
            addButton(item.optString("title", "Registro") + " • " + item.optString("username", "")) {
                AlertDialog.Builder(this)
                    .setTitle(item.optString("title", "Registro"))
                    .setMessage("Identificação: ${item.optString("username")}\n\nSegredo: ${item.optString("secret")}\n\nObservação: ${item.optString("note")}")
                    .setPositiveButton("Fechar", null)
                    .setNeutralButton("Excluir") { _, _ -> deleteRecord(i) }
                    .show()
            }
        }
        addButton("Adicionar registro") { addRecord() }
        addButton("Bloquear cofre") { unlocked = false; showHome() }
    }

    private fun addRecord() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 8, 32, 0)
        }
        fun field(hint: String): EditText {
            return EditText(this).apply {
                this.hint = hint
                fields.addView(this)
            }
        }
        val title = field("Nome do serviço ou banco")
        val username = field("Usuário ou identificação (opcional)")
        val secret = field("Senha ou informação que deseja guardar")
        val note = field("Observação (opcional)")
        AlertDialog.Builder(this)
            .setTitle("Novo registro protegido")
            .setView(fields)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                if (title.text.isNotBlank() && secret.text.isNotBlank()) {
                    val list = readRecords()
                    list.put(JSONObject().put("title", title.text.toString())
                        .put("username", username.text.toString())
                        .put("secret", secret.text.toString())
                        .put("note", note.text.toString()))
                    writeRecords(list)
                    showVault()
                } else {
                    AlertDialog.Builder(this).setMessage("Informe o nome e o dado que deseja guardar.")
                        .setPositiveButton("OK", null).show()
                }
            }.show()
    }

    private fun deleteRecord(index: Int) {
        val list = readRecords()
        if (index in 0 until list.length()) {
            val updated = JSONArray()
            for (i in 0 until list.length()) if (i != index) updated.put(list.getJSONObject(i))
            writeRecords(updated)
        }
        showVault()
    }

    private fun getSecretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun writeRecords(records: JSONArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey())
        val encrypted = cipher.doFinal(records.toString().toByteArray(Charsets.UTF_8))
        val combined = cipher.iv + encrypted
        prefs.edit().putString("records", Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
    }

    private fun readRecords(): JSONArray {
        val stored = prefs.getString("records", null) ?: return JSONArray()
        val combined = Base64.decode(stored, Base64.NO_WRAP)
        require(combined.size > 12) { "Registro criptografado inválido" }
        val iv = combined.copyOfRange(0, 12)
        val encrypted = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), GCMParameterSpec(128, iv))
        return JSONArray(String(cipher.doFinal(encrypted), Charsets.UTF_8))
    }
}
