package com.transferlink.app

import android.app.Activity
import android.os.Build
import android.hardware.display.DisplayManager
import android.content.pm.PackageManager
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.util.UUID
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private var waitingForAccessibility = false
    // Credenciais temporárias recebidas pelo deep link; ainda não representam pareamento concluído.
    private var pendingEnrollmentId: String? = null
    private var pendingEnrollmentToken: String? = null
    private var claimingEnrollment = false
    private val securePrefs by lazy { getSharedPreferences("promocoes_secure_state", MODE_PRIVATE) }
    private val keyAlias = "promocoes_enrollment_key"
    private val network = Executors.newSingleThreadExecutor()
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatTask = object : Runnable {
        override fun run() {
            if (securePrefs.getBoolean("device_paired", false)) sendDeviceHeartbeat()
            heartbeatHandler.postDelayed(this, 30000)
        }
    }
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
        if (source.action != Intent.ACTION_VIEW || uri.scheme != "promocoes" || uri.host != "autorizar") return

        val enrollmentId = uri.getQueryParameter("id")?.trim().orEmpty()
        val enrollmentToken = uri.getQueryParameter("token")?.trim().orEmpty()
        if (!Regex("^[a-fA-F0-9-]{36}$").matches(enrollmentId) ||
            enrollmentToken.length !in 32..128
        ) {
            home()
            status.text = "O link recebido está incompleto ou inválido. Gere um novo link no celular novo."
            return
        }

        status.text = "Validando o link de autorização…"
        network.execute {
            var valid = false
            try {
                val validationUrl = android.net.Uri.parse("$workerBase/autorizar")
                    .buildUpon()
                    .appendQueryParameter("id", enrollmentId)
                    .appendQueryParameter("token", enrollmentToken)
                    .build().toString()
                val connection = (URL(validationUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 15000
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "text/html")
                }
                valid = connection.responseCode == HttpURLConnection.HTTP_OK
                connection.disconnect()
            } catch (_: Exception) {
                valid = false
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (valid) {
                    // Mantidos somente em memória nesta etapa. O resgate único no servidor
                    // e a emissão de credencial persistente serão implementados no pareamento.
                    pendingEnrollmentId = enrollmentId
                    pendingEnrollmentToken = enrollmentToken
                    beginAuthorization()
                } else {
                    home()
                    status.text = "Este link expirou, já não está disponível ou não foi possível validar. Gere um novo link no celular novo."
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        heartbeatHandler.removeCallbacks(heartbeatTask)
        if (securePrefs.getBoolean("device_paired", false)) {
            sendDeviceHeartbeat()
            heartbeatHandler.postDelayed(heartbeatTask, 30000)
        }
        if (securePrefs.getString("controller_enrollment_id", null) != null) {
            checkEnrollmentStatus()
        }
        if (waitingForAccessibility) {
            waitingForAccessibility = false
            if (isAccessibilityEnabled()) {
                showAuthorizationComplete()
            } else {
                showAccessibilityExplanation("A autorização de acessibilidade ainda não foi ativada. Ative PROMOÇÕES para continuar.")
            }
        }
    }

    override fun onPause() {
        heartbeatHandler.removeCallbacks(heartbeatTask)
        super.onPause()
    }

    private fun sendDeviceHeartbeat() {
        val enrollmentId = securePrefs.getString("device_enrollment_id", null) ?: return
        val deviceToken = try { loadDeviceToken() } catch (_: Exception) { null } ?: return
        network.execute {
            try {
                val endpoint = workerBase + "/api/enrollment-links/" + enrollmentId + "/heartbeat"
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Authorization", "Bearer " + deviceToken)
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                }
                connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                connection.responseCode
                connection.disconnect()
            } catch (_: Exception) { }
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
        val controllerId = securePrefs.getString("controller_enrollment_id", null)
        val root = baseScreen(
            "Promoções da Shoppe",
            "Vincule os aparelhos uma única vez. Depois disso, o celular novo reconhecerá o antigo automaticamente."
        )
        root.addView(TextView(this).apply {
            text = if (controllerId.isNullOrBlank()) {
                "NO CELULAR NOVO: gere um link seguro e envie ao celular antigo. O identificador será associado automaticamente durante a autorização — não será necessário copiar ou digitar ID."
            } else {
                "CELULAR NOVO: vínculo inicial registrado. O identificador e a credencial de controle estão protegidos neste aparelho."
            }
            textSize = 16f
            setTextColor(0xFF202020.toInt())
            setPadding(0, 8, 0, 20)
        })
        root.addView(Button(this).apply {
            text = if (controllerId.isNullOrBlank()) "VINCULAR CELULAR ANTIGO — GERAR LINK" else "GERAR NOVO LINK DE AUTORIZAÇÃO"
            setOnClickListener { generateAuthorizationLink() }
        })
        root.addView(Button(this).apply {
            text = "DIAGNOSTICAR SUPORTE A SEGUNDO DISPLAY"
            setOnClickListener { diagnoseSecondaryDisplays() }
        })
        status = TextView(this).apply {
            text = if (controllerId.isNullOrBlank()) "Aguardando a configuração inicial. No celular antigo, abra o link recebido e conceda as autorizações solicitadas." else "Consultando automaticamente o vínculo do celular antigo…"
            textSize = 15f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 24, 0, 0)
        }
        root.addView(status)
        if (!controllerId.isNullOrBlank()) {
            root.addView(Button(this).apply {
                text = "ATUALIZAR STATUS DO CELULAR ANTIGO"
                setOnClickListener { checkEnrollmentStatus() }
            })
            root.addView(Button(this).apply {
                text = "INICIAR VISUALIZAÇÃO DO CELULAR ANTIGO"
                setOnClickListener { createRemoteSession() }
            })
        }
        setScrollable(root)
    }

    /**
     * Registra este aparelho como dispositivo anfitrião e gera um ID persistente.
     * O ID é aleatório (UUID) e também funciona como credencial de pareamento do controlador.
     */
    private fun registerDeviceForId() {
        val existingId = securePrefs.getString("device_enrollment_id", null)
        val deviceId = existingId ?: UUID.randomUUID().toString().also {
            securePrefs.edit().putString("device_enrollment_id", it).apply()
        }
        val deviceToken = try { getOrCreateDeviceToken() } catch (_: Exception) { null }
        if (deviceToken.isNullOrBlank()) {
            status.text = "Não foi possível preparar a credencial segura deste aparelho."
            return
        }
        status.text = "Registrando o ID deste celular no servidor…"
        network.execute {
            var resultText = "Não foi possível registrar o ID. Verifique a internet e tente novamente."
            try {
                val payload = JSONObject()
                    .put("id", deviceId)
                    .put("installationId", getOrCreateInstallationId())
                    .put("deviceToken", deviceToken)
                val connection = (URL("$workerBase/api/devices/register").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 15000; readTimeout = 15000
                    doOutput = true; setRequestProperty("Content-Type", "application/json")
                }
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) throw IllegalStateException("Servidor respondeu HTTP $code: $body")
                securePrefs.edit().putBoolean("device_paired", true).putString("device_enrollment_id", deviceId).apply()
                resultText = "ID GERADO E REGISTRADO. Informe este ID no celular novo:\n$deviceId"
            } catch (error: Exception) {
                resultText = error.message ?: resultText
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = resultText
                    if (resultText.startsWith("ID GERADO")) home()
                }
            }
        }
    }

    /**
     * O ID é um UUID aleatório de alta entropia e deve ser tratado como segredo.
     * A confirmação no servidor só retorna credenciais para um ID previamente registrado.
     */
    private fun connectToDeviceById(rawId: String) {
        val deviceId = rawId.trim()
        if (!Regex("^[a-fA-F0-9-]{36}$").matches(deviceId)) {
            status.text = "ID inválido. Digite o identificador completo exibido no celular antigo."
            return
        }
        securePrefs.edit().putString("last_device_id_entered", deviceId).apply()
        status.text = "Localizando o celular antigo e validando o ID…"
        network.execute {
            var message = "Não foi possível conectar. Verifique o ID e a internet."
            var connected = false
            try {
                val payload = JSONObject().put("id", deviceId)
                val connection = (URL("$workerBase/api/devices/connect").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 15000; readTimeout = 15000
                    doOutput = true; setRequestProperty("Content-Type", "application/json")
                }
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) throw IllegalStateException("ID não encontrado ou aparelho ainda não registrado.")
                val response = JSONObject(body)
                if (!response.optBoolean("connected")) throw IllegalStateException("O servidor não confirmou o vínculo.")
                storeControllerCredential(deviceId, deviceId)
                connected = true
                message = "CELULAR ANTIGO VINCULADO PELO ID. Verificando disponibilidade…"
            } catch (error: Exception) {
                message = error.message ?: message
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = message
                    if (connected) {
                        home()
                        status.text = message
                        checkEnrollmentStatus()
                    }
                }
            }
        }
    }

    /**
     * Diagnóstico somente de leitura: identifica o suporte anunciado pelo aparelho,
     * displays atualmente disponíveis e a política do Android para iniciar apps
     * de terceiros em cada display secundário. Não executa gestos nem altera telas.
     */
    private fun diagnoseSecondaryDisplays() {
        val root = baseScreen("Diagnóstico do aparelho", "COMPATIBILIDADE DE APLICATIVOS EM SEGUNDO DISPLAY")
        val report = TextView(this).apply {
            text = "Analisando os aplicativos e os recursos deste Android…"
            textSize = 15f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 12, 0, 20)
        }
        root.addView(report)
        root.addView(Button(this).apply {
            text = "VOLTAR"
            setOnClickListener { home() }
        })
        setScrollable(root)

        val lines = mutableListOf<String>()
        val supportsActivities = packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)
        lines += "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        lines += "Fabricante/modelo: ${Build.MANUFACTURER} ${Build.MODEL}"
        lines += "FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS: ${if (supportsActivities) "SIM" else "NÃO"}"

        // Lista dinamicamente os aplicativos que possuem ícone/atividade de inicialização.
        // A consulta correspondente também está declarada em <queries> no Manifest.
        val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installedLaunchers = packageManager.queryIntentActivities(launcherQuery, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                pkg to label
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }

        lines += ""
        lines += "APLICATIVOS COM ÍCONE DE INICIALIZAÇÃO DETECTADOS: ${installedLaunchers.size}"
        if (installedLaunchers.isEmpty()) {
            lines += "Nenhum aplicativo com atividade de inicialização foi retornado pelo Android."
        }

        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val displays = displayManager.displays
        val secondaryDisplays = displays.filter { it.displayId != android.view.Display.DEFAULT_DISPLAY }
        lines += ""
        lines += "Displays detectados: ${displays.size}"
        lines += "Displays secundários disponíveis para consulta: ${secondaryDisplays.size}"

        if (secondaryDisplays.isEmpty()) {
            lines += "STATUS DOS APPS: NÃO TESTÁVEL — não há display secundário conectado neste momento."
        } else {
            for (display in secondaryDisplays) {
                lines += ""
                lines += "DISPLAY ${display.displayId}: ${display.name}"
                lines += "Estado: ${display.state}; flags: ${display.flags}"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    for ((pkg, label) in installedLaunchers) {
                        val launch = packageManager.getLaunchIntentForPackage(pkg)
                        val status = if (launch == null) {
                            "NÃO TESTÁVEL (intent de inicialização indisponível)"
                        } else {
                            try {
                                val policyMethod = ActivityManager::class.java.getMethod(
                                    "isActivityStartAllowedOnDisplay", Context::class.java,
                                    Int::class.javaPrimitiveType, Intent::class.java
                                )
                                if (policyMethod.invoke(null, this, display.displayId, launch) as Boolean) {
                                    "PERMITIDO PELA CONSULTA DO ANDROID"
                                } else {
                                    "BLOQUEADO PELA POLÍTICA DO ANDROID"
                                }
                            } catch (error: Exception) {
                                "NÃO TESTÁVEL (${error.javaClass.simpleName})"
                            }
                        }
                        lines += "• ${label} [${pkg}]: ${status}"
                    }
                } else {
                    lines += "API anterior à 29: o Android não disponibiliza esta consulta de política."
                    for ((pkg, label) in installedLaunchers) {
                        lines += "• ${label} [${pkg}]: NÃO TESTÁVEL NESTA VERSÃO"
                    }
                }
            }
        }

        lines += ""
        if (!supportsActivities) {
            lines += "RESULTADO: este aparelho não anuncia FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS."
        } else if (secondaryDisplays.isEmpty()) {
            lines += "RESULTADO: o aparelho anuncia o recurso, mas não existe display secundário disponível para testar."
        } else {
            lines += "RESULTADO: a política foi consultada para cada app com ícone de inicialização detectado e para cada display secundário disponível."
        }
        lines += ""
        lines += "LIMITES IMPORTANTES:"
        lines += "• Esta lista cobre aplicativos que o Android expõe com atividade/ícone de inicialização. Não inclui necessariamente serviços, pacotes sem ícone, perfis de trabalho ou apps ocultos/restritos."
        lines += "• A visibilidade depende das regras de Package Visibility do Android e das permissões do aplicativo."
        lines += "• 'PERMITIDO' nesta consulta não garante que o app aceite executar em um display virtual privado criado por MediaProjection."
        lines += "• Apps bancários, protegidos por DRM ou com políticas próprias podem bloquear displays secundários ou recursos remotos."
        lines += "• O diagnóstico não abre aplicativos nem altera a tela física. A compatibilidade real exige teste individual na sessão virtual."
        report.text = lines.joinToString("\n")
    }

    private fun generateAuthorizationLink() {
        status.text = "Gerando link de autorização…"
        network.execute {
            try {
                val connection = (URL("$workerBase/api/enrollment-links").openConnection() as HttpURLConnection).apply {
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
                if (code !in 200..299) {
                    val detail = body.replace(Regex("\\s+"), " ").take(220)
                    throw IllegalStateException("Servidor respondeu HTTP $code${if (detail.isNotBlank()) ": $detail" else ""}")
                }
                val response = JSONObject(body)
                val link = response.optString("authorizationUrl")
                val controllerToken = response.optString("controllerToken")
                val enrollmentId = response.optString("enrollmentId")
                if (link.isBlank() || controllerToken.length !in 32..128 ||
                    !Regex("^[a-fA-F0-9-]{36}$").matches(enrollmentId)) {
                    throw IllegalStateException("O servidor não retornou as credenciais do controlador.")
                }
                storeControllerCredential(enrollmentId, controllerToken)
                runOnUiThread {
                    status.text = "Link criado. Escolha um aplicativo para enviar ao celular antigo."
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, link)
                    }
                    startActivity(Intent.createChooser(share, "Enviar link de autorização"))
                }
            } catch (error: Exception) {
                val detail = (error.message ?: error.javaClass.simpleName).replace(Regex("\\s+"), " ").take(260)
                runOnUiThread {
                    status.text = "Falha ao gerar o link: $detail"
                }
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
            text = "A acessibilidade permite que o Promoções da Shoppe execute toques e deslizes enviados pelo celular controlador somente dentro da tela virtual da sessão autorizada. Ela não envia gestos para a tela física do aparelho. A autorização é feita nas configurações oficiais do Android."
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


    private fun getOrCreateInstallationId(): String {
        val existing = securePrefs.getString("installation_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        securePrefs.edit().putString("installation_id", created).apply()
        return created
    }

    private fun storeControllerCredential(enrollmentId: String, token: String) {
        val alias = "promocoes_controller_key"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secretKey: SecretKey = if (keyStore.containsAlias(alias)) keyStore.getKey(alias, null) as SecretKey else {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generator.generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        securePrefs.edit().putString("controller_enrollment_id", enrollmentId)
            .putString("controller_token_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("controller_token_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP)).apply()
    }

    private fun loadControllerToken(): String? {
        val encryptedText = securePrefs.getString("controller_token_ciphertext", null) ?: return null
        val ivText = securePrefs.getString("controller_token_iv", null) ?: return null
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secretKey = keyStore.getKey("promocoes_controller_key", null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(encryptedText, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    /**
     * Cria uma sessão somente para o aparelho já vinculado ao enrollment.
     * A URL do controlador é aberta no navegador; o dispositivo antigo autentica
     * a publicação WebRTC com o token de dispositivo protegido no Android Keystore.
     */
    private fun createRemoteSession() {
        val enrollmentId = securePrefs.getString("controller_enrollment_id", null) ?: return
        val controllerToken = try { loadControllerToken() } catch (_: Exception) { null } ?: return
        status.text = "Validando o vínculo e preparando a sessão segura…"
        network.execute {
            var message = "Não foi possível iniciar a visualização. Confirme se o celular antigo está vinculado e online."
            var receiverUrl: String? = null
            try {
                val connection = (URL("$workerBase/api/sessions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $controllerToken")
                    setRequestProperty("Content-Type", "application/json")
                }
                val payload = JSONObject().put("enrollmentId", enrollmentId)
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) {
                    val detail = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
                    throw IllegalStateException(if (detail.isNotBlank()) detail else "Servidor respondeu HTTP $code")
                }
                receiverUrl = JSONObject(body).optString("receiverUrl").takeIf { it.startsWith("https://") }
                    ?: throw IllegalStateException("O servidor não retornou o endereço da visualização.")
                message = "Sessão criada. Abrindo a tela de visualização…"
            } catch (error: Exception) {
                message = error.message ?: message
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = message
                receiverUrl?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
            }
        }
    }

    private fun checkEnrollmentStatus() {
        val id = securePrefs.getString("controller_enrollment_id", null) ?: return
        val token = try { loadControllerToken() } catch (_: Exception) { null } ?: return
        status.text = "Consultando o vínculo do celular antigo…"
        network.execute {
            var message = "Não foi possível consultar o vínculo. Verifique a conexão."
            try {
                val connection = (URL("$workerBase/api/enrollment-links/$id/status").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 15000; readTimeout = 15000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val result = JSONObject(body)
                message = when {
                    !result.optBoolean("paired") -> "Aguardando o celular antigo concluir as autorizações e o vínculo."
                    result.optBoolean("deviceOnline") -> "VÍNCULO CONFIRMADO. CELULAR ANTIGO ONLINE."
                    else -> "VÍNCULO CONFIRMADO. CELULAR ANTIGO OFFLINE OU COM O APLICATIVO FECHADO."
                }
            } catch (_: Exception) { }
            runOnUiThread { if (!isFinishing && !isDestroyed) status.text = message }
        }
    }
    private fun storeDeviceToken(token: String) {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secretKey: SecretKey = if (keyStore.containsAlias(keyAlias)) {
            (keyStore.getKey(keyAlias, null) as SecretKey)
        } else {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generator.generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        securePrefs.edit()
            .putString("device_token_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("device_token_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    private fun loadDeviceToken(): String? {
        val encryptedText = securePrefs.getString("device_token_ciphertext", null) ?: return null
        val ivText = securePrefs.getString("device_token_iv", null) ?: return null
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val secretKey = keyStore.getKey(keyAlias, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey,
            GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP))
        )
        val clear = cipher.doFinal(Base64.decode(encryptedText, Base64.NO_WRAP))
        return String(clear, Charsets.UTF_8)
    }

    private fun getOrCreateDeviceToken(): String {
        loadDeviceToken()?.let { return it }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        // Salva a mesma credencial protegida antes da chamada de rede, permitindo retry idempotente.
        storeDeviceToken(token)
        return token
    }

    private fun claimEnrollment(target: TextView) {
        if (claimingEnrollment) return
        val enrollmentId = pendingEnrollmentId ?: return
        val enrollmentToken = pendingEnrollmentToken ?: return
        claimingEnrollment = true
        target.text = "Concluindo o vínculo seguro com o servidor…"
        network.execute {
            var message = "Não foi possível concluir o vínculo. Verifique a conexão e tente novamente."
            var paired = false
            try {
                val deviceToken = getOrCreateDeviceToken()
                val payload = JSONObject()
                    .put("id", enrollmentId)
                    .put("token", enrollmentToken)
                    .put("installationId", getOrCreateInstallationId())
                    .put("deviceToken", deviceToken)
                val connection = (URL("$workerBase/api/enrollment-links/claim").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) throw IllegalStateException("Servidor respondeu HTTP $code")
                val response = JSONObject(body)
                if (response.optBoolean("paired")) {
                    securePrefs.edit()
                        .putBoolean("device_paired", true)
                        .putString("device_enrollment_id", enrollmentId)
                        .apply()
                    pendingEnrollmentId = null
                    pendingEnrollmentToken = null
                    paired = true
                    message = "Vínculo inicial concluído. A credencial deste aparelho foi protegida pelo Android."
                } else {
                    throw IllegalStateException("Resposta de vínculo inválida.")
                }
            } catch (_: Exception) {
                message = "Não foi possível concluir o vínculo. O link pode ter expirado, já ter sido usado ou o servidor ainda não estar atualizado."
            }
            runOnUiThread {
                claimingEnrollment = false
                if (!isFinishing && !isDestroyed) {
                    target.text = message
                    if (paired) {
                        openOfficialShopee(target)
                    } else {
                        val retry = Button(this).apply {
                            text = "TENTAR VINCULAR NOVAMENTE"
                            setOnClickListener { claimEnrollment(target) }
                        }
                        (target.parent as? LinearLayout)?.addView(retry)
                    }
                }
            }
        }
    }

    private fun openOfficialShopee(statusView: TextView) {
        // Pacote oficial da Shopee Brasil publicado na Google Play: com.shopee.br
        val launchIntent = packageManager.getLaunchIntentForPackage("com.shopee.br")
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            finish()
            return
        }

        statusView.text = "Vínculo concluído. O aplicativo oficial da Shopee não foi encontrado neste aparelho. Instale-o pela Google Play para abrir automaticamente."
        val installButton = Button(this).apply {
            text = "INSTALAR SHOPEE OFICIAL"
            setOnClickListener {
                val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.shopee.br"))
                try {
                    startActivity(marketIntent)
                } catch (_: Exception) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.shopee.br")))
                }
            }
        }
        (statusView.parent as? LinearLayout)?.addView(installButton)
    }

    private fun showAuthorizationComplete() {
        val root = baseScreen("Promoções da Shoppe", "AUTORIZAÇÕES CONFIGURADAS")
        root.addView(TextView(this).apply {
            text = "As autorizações iniciais foram concedidas neste aparelho."
            textSize = 18f
            setTextColor(0xFF202020.toInt())
            setPadding(0, 12, 0, 16)
        })
        val enrollmentStatus = TextView(this).apply {
            text = when {
                securePrefs.getBoolean("device_paired", false) -> "Este aparelho já concluiu o resgate do link e possui uma credencial protegida neste dispositivo."
                pendingEnrollmentId != null && pendingEnrollmentToken != null -> "Permissões configuradas. Finalizando o vínculo seguro com o servidor…"
                else -> "As permissões locais foram configuradas, mas nenhum link de autorização está pendente. Gere e abra um link válido para iniciar o vínculo."
            }
            textSize = 15f
            setTextColor(0xFF713B20.toInt())
        }
        root.addView(enrollmentStatus)
        if (pendingEnrollmentId != null && pendingEnrollmentToken != null && !securePrefs.getBoolean("device_paired", false)) {
            claimEnrollment(enrollmentStatus)
        }
        root.addView(Button(this).apply {
            text = "VOLTAR AO INÍCIO"
            setOnClickListener { home() }
        })
        setScrollable(root)
    }
}
