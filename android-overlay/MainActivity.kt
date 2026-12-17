package com.transferlink.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    private fun showHome() {
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 56, 48, 48)
        }
        scroll.addView(root)
        setContentView(scroll)

        text("TransferLink", 30f)
        text("Central de transferência entre celulares", 19f)
        text("Conecte o celular antigo ao novo para preparar a migração dos seus arquivos.", 16f)

        button("Receber arquivos neste celular") {
            AlertDialog.Builder(this)
                .setTitle("Recepção em desenvolvimento")
                .setMessage("A tela antiga foi removida. A conexão WebRTC e a gravação dos arquivos ainda estão sendo integradas e testadas. Esta versão ainda não recebe arquivos; não use dados pessoais nela.")
                .setPositiveButton("Entendi", null)
                .show()
        }

        button("Como funcionará a transferência") {
            AlertDialog.Builder(this)
                .setTitle("Como funciona")
                .setMessage("1. Abra o TransferLink no celular novo.\n\n2. Gere uma sessão segura de recebimento.\n\n3. Abra o link temporário no navegador do celular antigo.\n\n4. Escolha os arquivos e confirme o envio.\n\n5. Confira os arquivos recebidos no celular novo.\n\nA conexão e a confirmação de gravação ainda precisam ser concluídas nesta versão.")
                .setPositiveButton("Fechar", null)
                .show()
        }

        button("Segurança e limitações") {
            AlertDialog.Builder(this)
                .setTitle("Segurança")
                .setMessage("O objetivo é transferir os arquivos diretamente entre os aparelhos usando WebRTC. O servidor de sinalização coordena a conexão, mas não deve armazenar o conteúdo dos arquivos. A transferência real ainda não foi validada de ponta a ponta.")
                .setPositiveButton("Fechar", null)
                .show()
        }

        text("Estado do projeto: interface atualizada. Integração de conexão e recebimento ainda pendente.", 14f)
    }

    private fun text(value: String, size: Float) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 0, 0, 28)
        })
    }

    private fun button(label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 }
        })
    }
}
