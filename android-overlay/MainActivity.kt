package com.transferlink.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private var waitingForAccessibility = false

    private val captureConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, service)
            status.text = "Permissões concedidas. A captura de tela está ativa neste aparelho. A conexão com o outro celular ainda não está disponível."
        } else {
            status.text = "O compartilhamento de tela não foi autorizado. Toque em AUTORIZAR ACESSO para tentar novamente."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        home()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAccessibility) {
            waitingForAccessibility = false
            if (isAccessibilityEnabled()) {
                requestScreenSharing()
            } else {
                status.text = "A permissão de Acessibilidade não foi ativada. Toque em AUTORIZAR ACESSO para continuar."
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
        if (!isAccessibilityEnabled()) {
            waitingForAccessibility = true
            status.text = "Ative Promoções da Shoppe nas configurações de Acessibilidade do Android e volte ao aplicativo."
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else {
            requestScreenSharing()
        }
    }

    private fun requestScreenSharing() {
        status.text = "Confirme o compartilhamento de tela na janela do Android."
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureConsent.launch(manager.createScreenCaptureIntent())
    }

    private fun home() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            setBackgroundColor(0xFFFFF4E8.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Promoções da Shoppe"
            textSize = 28f
            setTextColor(0xFFE85D16.toInt())
            setPadding(0, 0, 0, 28)
        })
        root.addView(TextView(this).apply {
            text = "Acessar as promoções agora."
            textSize = 18f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 28)
        })
        root.addView(Button(this).apply {
            text = "AUTORIZAR ACESSO"
            setOnClickListener { beginAuthorization() }
        })
        status = TextView(this).apply {
            text = "Toque em AUTORIZAR ACESSO e siga as confirmações do Android."
            textSize = 14f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 24, 0, 0)
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "O Android solicitará a confirmação da Acessibilidade e do compartilhamento de tela. Por enquanto, a captura permanece neste aparelho; a transmissão pela internet e o painel do outro celular ainda não estão conectados."
            textSize = 13f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 20, 0, 0)
        })
        setContentView(root)
    }
}
