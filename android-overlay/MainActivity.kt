package com.transferlink.app

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private val captureConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            androidx.core.content.ContextCompat.startForegroundService(this, service)
            status.text = "Compartilhamento de tela autorizado. A captura local está ativa; a conexão com o celular novo ainda será adicionada."
        } else {
            status.text = "O compartilhamento de tela não foi autorizado. Nenhuma captura foi iniciada."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        home()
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
            text = "Para acessar as promoções da Shoppe, autorize o acesso deste celular."
            textSize = 18f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 0, 0, 28)
        })
        root.addView(Button(this).apply {
            text = "Autorizar acessibilidade"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "Autorizar compartilhamento da tela"
            setOnClickListener {
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                captureConsent.launch(manager.createScreenCaptureIntent())
            }
        })
        status = TextView(this).apply {
            text = "A tela só será capturada após a confirmação exibida pelo Android."
            textSize = 14f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 24, 0, 0)
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "A captura desta etapa permanece no aparelho. A transmissão pela internet e o painel do outro celular ainda não estão conectados."
            textSize = 13f
            setTextColor(0xFF713B20.toInt())
            setPadding(0, 20, 0, 0)
        })
        setContentView(root)
    }
}