package com.transferlink.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private val selectedCategories = linkedSetOf<String>()

    private data class Category(val id: String, val title: String, val detail: String)

    private val categories = listOf(
        Category("apps", "Aplicativos e dados dos aplicativos",
            "Identificar os aplicativos instalados no celular antigo e preparar a transferência para o novo. Quando o Android e o aplicativo permitirem, restaurar também configurações e dados; dados privados e sessões podem exigir backup oficial ou novo acesso. A intenção é evitar uma simples lista de reinstalação, mas não é possível garantir cópia automática de todos os aplicativos."),
        Category("accounts", "Contas e e-mails",
            "Preparar contas e configurações por meios oficiais. Senhas e sessões não podem ser extraídas de outros aplicativos."),
        Category("contacts", "Contatos", "Transferência mediante autorização no celular antigo."),
        Category("calendar", "Calendário", "Eventos e calendários mediante autorização."),
        Category("messages", "SMS e histórico de chamadas",
            "Disponibilidade depende das permissões e dos mecanismos de backup permitidos pelo Android."),
        Category("photos", "Fotos e vídeos", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("audio", "Músicas e áudios", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("documents", "Documentos, downloads e pastas", "Arquivos escolhidos e autorizados no celular antigo."),
        Category("interface", "Interface e aparência",
            "Reproduzir o máximo possível da tela inicial do celular antigo: papel de parede, ícones dos aplicativos que forem transferidos, posição e organização dos ícones, pastas, atalhos e widgets compatíveis. Também incluir tamanho da fonte, exibição, toques e tema quando permitido. Não inclui a tela de bloqueio. A cópia da disposição depende do Android, fabricante e launcher; algumas opções exigem configuração manual no celular novo.")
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
        text("Central de transferência entre celulares", 19f)
        text("Escolha no celular novo o que deseja migrar. O celular antigo deverá autorizar o acesso e o envio.", 16f)
        button("Preparar migração neste celular") { showSelection() }
        button("Como funcionará a transferência") {
            info("Como funciona",
                "1. No celular novo, você escolhe as categorias que deseja receber.\n\n" +
                "2. O celular antigo identifica os dados disponíveis e pede sua autorização.\n\n" +
                "3. O novo aparelho controla a seleção final.\n\n" +
                "4. O TransferLink transfere e verifica os itens compatíveis.\n\n" +
                "A conexão entre aparelhos e a restauração ainda estão em desenvolvimento.")
        }
        button("Segurança e limitações") {
            info("Segurança",
                "O TransferLink não deve copiar senhas, tokens ou sessões privadas à força. " +
                "Aplicativos só poderão ser restaurados com seus dados e acessos quando o Android " +
                "ou o próprio aplicativo oferecer um mecanismo oficial. Alguns poderão exigir nova autenticação. " +
                "O servidor de sinalização não deve armazenar o conteúdo transferido.")
        }
        text("Estado: seleção de categorias em desenvolvimento; conexão e restauração ainda não integradas.", 14f)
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
        button("Continuar com " + selectedCategories.size + " categorias") {
            if (selectedCategories.isEmpty()) {
                info("Selecione uma categoria", "Marque pelo menos uma categoria para preparar a migração.")
            } else {
                val names = categories.filter { selectedCategories.contains(it.id) }.joinToString("\n") { "• " + it.title }
                info("Seleção registrada nesta tela",
                    "Você selecionou:\n\n" + names + "\n\nA próxima etapa será conectar o celular antigo, obter a autorização e verificar quais dados podem ser transferidos. A transferência ainda não começa nesta versão.")
            }
        }
        button("Voltar") { showHome() }
    }

    private fun text(value: String, size: Float) {
        root.addView(TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 0, 0, 18)
        })
    }

    private fun button(label: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = label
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
