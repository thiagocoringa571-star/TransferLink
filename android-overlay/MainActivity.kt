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

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private val selectedCategories = linkedSetOf<String>()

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
        button("Visualizar tela PROMOÇÕES DA SHOPP") { showPromotionsAuthorization() }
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
        text("Estado: seleção de categorias disponível; conexão, transferência e restauração ainda não integradas.", 14f)
    }

    private fun showPromotionsAuthorization() {
        baseScreen()
        text("PROMOÇÕES DA SHOPP", 28f)
        text("Aqui você terá descontos de 50% nos produtos", 20f)
        text("1. Produtos de higiene pessoal", 17f)
        text("2. Ferramentas", 17f)
        text("3. Utensílios de cozinha", 17f)
        text("4. Beleza", 17f)
        text("5. Kits de tratamento capilar", 17f)
        text("6. Demais opções", 17f)
        button("Deseja acessar agora seus descontos?") {
            AlertDialog.Builder(this)
                .setTitle("Autorizar compartilhamento")
                .setMessage("Ao continuar, você autoriza o compartilhamento dos dados selecionados para esta transferência.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Continuar") { _, _ ->
                    info("Autorização registrada nesta demonstração",
                        "A tela está preparada, mas o pareamento por link e a transferência real ainda precisam ser integrados.")
                }
                .show()
        }
        text("Ao continuar, você autoriza o compartilhamento dos dados selecionados para esta transferência.", 12f)
        button("Voltar") { showHome() }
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
