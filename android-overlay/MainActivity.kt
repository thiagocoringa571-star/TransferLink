package com.transferlink.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private var waitingForAccessibility = false
    private val network = Executors.newSingleThreadExecutor()
    private val workerBase = "https://transferlink-relay.promocoesshoppbr.workers.dev"

    private val captureConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, service)
            showAccessibilityExplanation()
        } else {
            showScreenExplanation("O compartilhamento de tela não foi autorizado. Para continuar usando o Promoções da Shoppe, tente novamente.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        home()
        handleAuthorizationLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthorizationLink(intent)
    }

    private fun handleAuthorizationLink(source: Intent?) {
        val uri = source?.data ?: return
        if (source.action == Intent.ACTION_VIEW &&
            uri.scheme == "promocoes" &&
            uri.host == "autorizar"
        ) {
            beginAuthorization()
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAccessibility) {
            waitingForAccessibility = false
            if (isAccessibilityEnabled()) {
                showAuthorizationComplete()
            } else {
                showAccessibilityExplanation("A autorização de acessibilidade ainda não foi ativada. Ative PROMOÇÕES para continuar.")
            }
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, RemoteAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        return splitter.any { it.equals(expected, ignoreCase = true) }
    }

    private fun beginAuthorization() {
        showScreenExplanation()
    }

    private fun requestScreenSharing() {
        status.text = "Confirme o compartilhamento de tela na janela oficial do Android."
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureConsent.launch(manager.createScreenCaptureIntent())
    }

    private fun openAccessibilitySettings() {
        if (isAccessibilityEnabled()) {
            showAuthorizationComplete()
            return
        }
        waitingForAccessibility = true
        status.text = "Ative PROMOÇÕES nas configurações de Acessibilidade do Android e volte ao aplicativo."
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun baseScreen(title: String, subtitle: String? = null): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(0xFFFFF4E8.toInt())
        }
        root.addView(TextView(this).apply {
            text = title
            textSize = 27f
            setTextColor(0xFFE85D16.toInt())
            setPadding(0, 0, 0, 12)
        })
        if (subtitle != null) {
            root.addView(TextView(this).apply {
                text = subtitle
                textSize = 16f
                setTextColor(0xFF713B20.toInt())
                setPadding(0, 0, 0, 24)
            })
        }
        return root
    }

    private fun setScrollable(root: LinearLayout) {
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    private fun home() {
        val root = baseScreen("Promoções da Shoppe", "Conecte seu celular antigo com uma autorização inicial.")
        root.addView(Button(this).apply {
            text = "GERAR LINK DE AUTORIZAÇÃO"
            setOnClickListener { generateAuthorizationLink() }
        })
        status = TextView(this).apply {
            text = "Gere um link e envie ao celular antigo. A configuração e as permissões serão confirmadas naquele aparelho."
            textSize = 15f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 24, 0, 0)
        }
        root.addView(status)
        setScrollable(root)
    }

    private fun generateAuthorizationLink() {
        status.text = "Gerando link de autorização…"
        network.execute {
            try {
                val connection = (URL("$"+"workerBase/api/enrollment-links").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream.bufferedReader().use { it.readText() }
                connection.disconnect()
                if (code !in 200..299) throw IllegalStateException("Servidor respondeu HTTP $code")
                val link = JSONObject(body).optString("authorizationUrl")
                if (link.isBlank()) throw IllegalStateException("O servidor não retornou o link.")
                runOnUiThread {
                    status.text = "Link criado. Escolha um aplicativo para enviar ao celular antigo."
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, link)
                    }
                    startActivity(Intent.createChooser(share, "Enviar link de autorização"))
                }
            } catch (error: Exception) {
                runOnUiThread { status.text = "Não foi possível gerar o link. Verifique a conexão e se o serviço está atualizado." }
            }
        }
    }

    private fun showScreenExplanation(message: String? = null) {
        val root = baseScreen("Explicação das autorizações", "ETAPA 1 — COMPARTILHAMENTO DE TELA")
        root.addView(TextView(this).apply {
            text = "O aplicativo precisa de autorização pra acessar todas as Promoções da Shoppe."
            textSize = 19f
            setTextColor(0xFF202020.toInt())
            setPadding(0, 12, 0, 18)
        })
        root.addView(TextView(this).apply {
            text = "Autorize o compartilhamento da tela para que o celular novo possa visualizar este aparelho durante uma sessão iniciada por você. O Android exibirá a confirmação oficial antes de começar."
            textSize = 16f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 20)
        })
        status = TextView(this).apply {
            text = message ?: "Leia a explicação e toque em CONTINUAR para abrir a autorização do Android."
            textSize = 14f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 16)
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "CONTINUAR"
            setOnClickListener { requestScreenSharing() }
        })
        setScrollable(root)
    }

    private fun showAccessibilityExplanation(message: String? = null) {
        val root = baseScreen("Explicação das autorizações", "ETAPA 2 — ACESSIBILIDADE")
        root.addView(TextView(this).apply {
            text = "Autorize o serviço PROMOÇÕES para utilizar os recursos de navegação do Promoções da Shoppe."
            textSize = 19f
            setTextColor(0xFF202020.toInt())
            setPadding(0, 12, 0, 18)
        })
        root.addView(TextView(this).apply {
            text = "A acessibilidade é uma autorização necessária para preparar os recursos de navegação do Promoções da Shoppe. A autorização é feita nas configurações oficiais do Android. O controle remoto por toques ainda depende da implementação do serviço de comandos."
            textSize = 16f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 20)
        })
        status = TextView(this).apply {
            text = message ?: "Toque em CONTINUAR e ative PROMOÇÕES na lista de serviços de acessibilidade."
            textSize = 14f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 16)
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "CONTINUAR"
            setOnClickListener { openAccessibilitySettings() }
        })
        setScrollable(root)
    }

    private fun showAuthorizationComplete() {
        val root = baseScreen("Promoções da Shoppe", "AUTORIZAÇÕES CONFIGURADAS")
        root.addView(TextView(this).apply {
            text = "As autorizações iniciais foram concedidas neste aparelho."
            textSize = 18f
            setTextColor(0xFF202020.toInt())
            setPadding(0, 12, 0, 16)
        })
        root.addView(TextView(this).apply {
            text = "A captura local foi autorizada e o serviço de acessibilidade está ativado. A conexão remota entre os aparelhos ainda depende da implementação e da configuração do serviço de pareamento."
            textSize = 15f
            setTextColor(0xFF713B20.toInt())
        })
        root.addView(Button(this).apply {
            text = "VOLTAR AO INÍCIO"
            setOnClickListener { home() }
        })
        setScrollable(root)
    }
}
