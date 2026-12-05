package com.reivex.browser.settings

internal enum class SettingsTarget(val title: String, val description: String, private val keywords: String = "") {
    APPEARANCE("Aparência do aplicativo", "Tema, idioma e ícone do aplicativo.", "preto amoled escuro claro idioma português acesso rápido"),
    QUICK_TILES("Atalhos no painel do Android", "Configure os blocos de acesso rápido do ReiVex.", "ícones atalhos configurações rápidas"),
    DOWNLOAD_DISPLAY("Exibição de downloads", "Filtros, progresso, nomes de arquivos, mídias e atualização.", "velocidade tamanho cartões lista"),
    VIDEO_PLAYER("Player de vídeo", "Reprodução, gestos, biblioteca de vídeos, miniaturas locais.",
        "retomar continuar último ponto retomada posição reprodução orientação rotação tela cheia modo imersivo bloquear bloqueio controles ocultar margem inferior legendas zoom ampliar aproximar picture-in-picture picture in picture pip miniplayer gestos velocidade proporção autoplay áudio trilhas enquadramento resolução brilho volume avanço retrocesso miniatura miniaturas thumbnail thumbnails ordenação ordenar nome recentes tamanho cache miniaturas locais limpar continuar assistindo restaurar padrões"),
    PASSWORD_GENERATOR("Gerador de senha", "Crie uma senha local sem salvá-la.", "senha aleatória credenciais caracteres gerar"),
    SITE_DISPLAY("Visualização de sites", "Versão para computador e tamanho do texto.", "desktop fonte zoom sessão e visualização"),
    NOTIFICATIONS("Notificações", "Permissão e categorias de notificação no Android.", "permitir avisos"),
    ACTIVITY("Atividades", "Histórico de downloads e do navegador.", "eventos registro"),
    TORRENT("Configurações de torrent", "Importação, monitoramento, conexões, descoberta, criptografia e portas.", "torrent adição remoção automática transmissão transporte dht pex lsd semeadura rastreadores sequencial"),
    TORRENT_SEARCH("Buscar torrents", "Consulte o provedor Torznab que você configurar.", "jackett prowlarr magnet"),
    QUEUE("Fila e transferências", "Downloads simultâneos, conexões avançadas e novas tentativas.", "partes http tamanho mínimo para dividir buffer intervalo"),
    NETWORK("Rede e limites", "Restrições de rede e velocidade total.", "wifi wi-fi vpn dados móveis carregamento bateria velocidade limite segundo plano background download"),
    STATS("Estatísticas dos downloads", "Volume registrado e conclusões por período.", "histórico gráfico"),
    SMART("Download inteligente", "Detecção de links, episódios, extensões e ação da sugestão.", "séries área de transferência links copiados ao tocar"),
    FEEDS("Fontes RSS / Atom", "Atualizações periódicas, regras e itens de mídia.", "rss atom filtros anexos"),
    LINK_AUTH("Autenticação por link", "URL, usuário, senha, cookies e Referer.", "credenciais endereço"),
    FOLDER("Pasta padrão", "Escolha onde guardar novos downloads.", "diretório destino armazenamento"),
    ADVANCED("Configurações avançadas", "Arquivos e filtros, energia, vídeos, rede HTTP, guias e links.", "tela cpu wifi wi-fi converter ts para mp4 legendas divisão agendamento"),
    PROFILES("Perfis do navegador", "Separe sessões, histórico e preferências.", "perfil cookies isolamento"),
    ADS("Bloqueio de anúncios", "Nível de proteção e listas de filtros.", "desativado equilibrado agressivo publicidade adblock"),
    HTTPS_FIRST("Priorizar HTTPS", "Prefira conexões criptografadas no perfil atual do navegador.", "http conexão insegura segurança certificado ssl tls"),
    PRIVACY("Privacidade do navegador", "Cookies, armazenamento dos sites e cache do WebView.", "dados limpar android"),
    FAVORITES_BACKUP("Backup de favoritos", "Exporte ou restaure os sites favoritos.", "importar bookmark"),
    BATCH("Downloads em lote", "Cole uma lista de links ou abra um arquivo TXT.", "importar múltiplas urls"),
    LINK_CHECK("Checar link", "Verifique um endereço HTTP ou HTTPS.", "resposta tamanho retomada faixa"),
    INTEGRITY("Integridade e verificação", "Confira um arquivo e compare com um valor de referência.", "hash checksum sha256 validação"),
    SCHEDULE("Downloads agendados", "Consulte e gerencie os downloads programados.", "fila horários calendário"),
    DEVICES("Entre dispositivos", "Envie arquivos e links pela rede local e consulte o histórico.", "wifi wi-fi transferência qr pareamento"),
    SPACE("Espaço do ReiVex", "Aplicativo, dados locais, cache e downloads.", "espaço volume armazenamento arquivos ícones navegador"),
    CLEANUP("Limpar itens locais", "Remova os ícones de sites guardados neste aparelho.", "limpeza cache armazenamento"),
    TRANSFER_BACKUP("Backup da transferência", "Exporte ou restaure as preferências de download.", "conexões partes limites tentativas exportar importar"),
    ABOUT("Sobre o ReiVex", "Versão, licenças, créditos e avisos.", "compilação código termos privacidade"),
    ;

    fun matches(query: String) = settingsLookupMatches(query, "$title $description $keywords")
}

internal data class SettingsSection(val title: String, val targets: List<SettingsTarget>)

/** Only groups with real settings routes belong in the browser index. */
internal enum class BrowserSettingsArea(
    val section: SettingsSection,
    val preview: String,
) {
    SITE_DISPLAY(section("Visualização de sites", SettingsTarget.SITE_DISPLAY), "Texto e versão para computador"),
    CONTENT(section("Bloqueio de conteúdo", SettingsTarget.ADS), "Bloqueio de anúncios e listas de filtros"),
    PRIVACY(section("Privacidade e segurança", SettingsTarget.PRIVACY, SettingsTarget.HTTPS_FIRST),
        "Cookies, dados dos sites e preferência por HTTPS"),
    PROFILES(section("Perfis e senhas", SettingsTarget.PROFILES, SettingsTarget.PASSWORD_GENERATOR),
        "Sessões independentes e geração local de senhas"),
    ;
}

internal fun findBrowserSettingsTargets(query: String): List<SettingsTarget> =
    BrowserSettingsArea.entries.flatMap { it.section.targets }.filter { it.matches(query) }

internal enum class SettingsGroup(val label: String, val preview: String, val sections: List<SettingsSection>) {
    GENERAL("Geral e Aparência", "Tema • Idioma • Exibição • Notificações", listOf(
        section("Aparência e Tema", SettingsTarget.APPEARANCE, SettingsTarget.QUICK_TILES),
        section("Exibição e Interface", SettingsTarget.DOWNLOAD_DISPLAY, SettingsTarget.VIDEO_PLAYER),
        section("Notificações e Histórico", SettingsTarget.NOTIFICATIONS, SettingsTarget.ACTIVITY),
    )),
    DOWNLOADS("Downloads e Torrents", "Fila • Conexões • Torrents • Download inteligente", listOf(
        section("Torrents", SettingsTarget.TORRENT, SettingsTarget.TORRENT_SEARCH),
        section("Fila e Conexões", SettingsTarget.QUEUE, SettingsTarget.NETWORK, SettingsTarget.STATS),
        section("Regras, RSS e Autenticação", SettingsTarget.SMART, SettingsTarget.FEEDS, SettingsTarget.LINK_AUTH),
        section("Avançado e Pastas", SettingsTarget.FOLDER, SettingsTarget.ADVANCED),
    )),
    BROWSER("Navegador", "Visualização • Bloqueio • Privacidade • Perfis",
        BrowserSettingsArea.entries.map { it.section }),
    TOOLS("Ferramentas e Rede", "Lotes • Verificação • Agendamento • Entre dispositivos", listOf(
        section("Verificação e Links", SettingsTarget.BATCH, SettingsTarget.LINK_CHECK, SettingsTarget.INTEGRITY),
        section("Agendamento e Envio", SettingsTarget.SCHEDULE, SettingsTarget.DEVICES),
    )),
    STORAGE("Armazenamento e Backup", "Espaço • Limpeza • Backups", listOf(
        section("Uso de Espaço", SettingsTarget.SPACE),
        section("Limpeza e Restauração", SettingsTarget.CLEANUP, SettingsTarget.TRANSFER_BACKUP),
        section("Favoritos", SettingsTarget.FAVORITES_BACKUP),
    )),
    ABOUT("Sobre o Aplicativo", "Versão • Licenças • Créditos", listOf(section("Informações do App", SettingsTarget.ABOUT))),
}

private fun section(title: String, vararg targets: SettingsTarget) = SettingsSection(title, targets.toList())

internal fun findSettingsTargets(query: String): List<SettingsTarget> = SettingsTarget.entries.filter { it.matches(query) }
