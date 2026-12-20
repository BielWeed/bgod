package com.barberflow.app.contatos

/**
 * Os textos fixos das telas da permissão dos contatos (07, 07b, 08 e 08b), copiados do desenho
 * (docs/design/2026-12-clientes-conversas, `fonte/telas.py`). Mesma ideia de `ClientesTextos`: fonte única, para o Salão em
 * Dia e a Adega Flow trocarem só este arquivo ao portar. Português simples: quem lê é a dona da barbearia, não um técnico.
 */
internal object ContatosTextos {
    const val VOLTAR = "Voltar"
    const val CONTINUAR = "Continuar"
    const val AGORA_NAO = "Agora não"

    // ---- 07 e 07b: explicação ANTES de o Android perguntar (o aviso em destaque que a Play exige)
    const val TRAZER_TITULO = "Trazer clientes dos contatos"
    const val TRAZER_SUBTITULO = "Escolha quem vira cliente e quem o robô nunca responde."
    const val BLOQUEAR_TITULO = "Bloquear contatos"
    const val BLOQUEAR_SUBTITULO = "Marque quem o robô nunca deve responder, mesmo antes de escrever."

    const val ESCOLHE_TITULO = "Você escolhe cada pessoa"
    const val ESCOLHE_TEXTO = "Nada entra sozinho."
    const val BLOQUEIE_TITULO = "Bloqueie antes de escreverem"
    const val BLOQUEIE_TEXTO = "Fornecedor, família, amigos."
    const val GUARDADO_TITULO = "Só quem você escolher fica guardado no app"
    const val GUARDADO_TEXTO = "O resto continua só nos contatos do celular."

    /** Diz qual dado é lido e para onde vai (aviso em destaque da Play): logo abaixo dos benefícios, antes do botão. */
    const val DADOS_LIDOS = "O app lê só o nome e o telefone dos seus contatos. Nada sai do seu celular."

    const val AVISO_ANDROID = "O Android vai perguntar. Toque em Permitir."

    // ---- 08: negou uma vez
    const val NEGOU_TITULO = "Sem acesso aos contatos"
    const val NEGOU_TEXTO =
        "Tudo bem. Para escolher pelos contatos, o Android precisa da sua permissão. Ele ainda deixa perguntar de novo."
    const val NEGOU_ALTERNATIVA = "Prefere não liberar? Dá para cadastrar à mão em Novo cliente."
    const val TENTAR_DE_NOVO = "Tentar de novo"

    // ---- 08b: negou de vez. Os passos são numerados: a dona escolhe e segue por números.
    const val DE_VEZ_TITULO = "Libere nas configurações"
    const val DE_VEZ_INTRO = "O Android não pergunta mais. Faça assim:"
    const val ABRIR_CONFIGURACOES = "Abrir configurações"
    const val PASSO_1 = "Toque em Abrir configurações"
    const val PASSO_2 = "Toque em Permissões"
    const val PASSO_3 = "Toque em Contatos"
    const val PASSO_4 = "Escolha Permitir"
    val PASSOS: List<String> = listOf(PASSO_1, PASSO_2, PASSO_3, PASSO_4)
    /** Só aparece se o celular não tem a tela de configurações do app: o caminho escrito abaixo dos passos. */
    const val ERRO_ABRIR_CONFIGURACOES =
        "Não deu para abrir as configurações. Abra Configurações do celular, toque em Apps, depois em Barber Flow, Permissões e Contatos."
    const val DE_VEZ_AO_VOLTAR = "Ao voltar para o app, a lista de contatos abre sozinha."
}
