package com.reivex.browser.settings

internal enum class SettingsTarget(val title: String, val description: String, private val keywords: String = "") {
    APPEARANCE("Aparência", "Tema, idioma e ícone", "Aparência do aplicativo Tema, idioma e ícone do aplicativo. aparência do aplicativo escuro claro idioma português acesso rápido cores dinâmicas papel de parede"),
    QUICK_TILES("Atalhos do Android", "Acesso rápido", "Atalhos no painel do Android Configure os blocos de acesso rápido do ReiVex. atalhos no painel do android ícones atalhos configurações rápidas"),
    DOWNLOAD_DISPLAY("Exibição de downloads", "Filtros, progresso e lista", "Exibição de downloads Filtros, progresso, nomes de arquivos, mídias e atualização. nomes de arquivos mídias atualização velocidade tamanho cartões lista densidade altura das linhas cores menus grupos fila concluídos"),
    PROGRESS_OVERLAY("Janela flutuante de progresso", "Progresso sobre outros aplicativos", "sobreposição janela superior transparência opacidade posição tamanho cor barra flutuante mostrar sobre outros apps"),
    VIDEO_PLAYER("Player de vídeo", "Reprodução, gestos e biblioteca",
        "Player de vídeo Reprodução, gestos, biblioteca de vídeos, miniaturas locais. miniaturas locais retomar continuar último ponto retomada posição reprodução orientação rotação tela cheia modo imersivo bloquear bloqueio controles ocultar margem inferior legendas zoom ampliar aproximar picture-in-picture picture in picture pip miniplayer gestos velocidade proporção autoplay áudio trilhas enquadramento resolução brilho volume avanço retrocesso miniatura miniaturas thumbnail thumbnails ordenação ordenar nome recentes tamanho cache miniaturas locais limpar continuar assistindo restaurar padrões"),
    PASSWORD_GENERATOR("Gerador de senha", "Crie uma senha local sem salvá-la.", "senha aleatória credenciais caracteres gerar"),
    SITE_MANAGER("Gerenciador de sites", "Regras, permissões e credenciais por perfil", "site domínio endereço controles regras permissões cookies popup pop-up senha autenticação user-agent origem js javascript filtros detecção"),
    SITE_DISPLAY("Visualização de sites", "Modo desktop, User-Agent e texto", "Visualização de sites Versão para computador, identificação do navegador User-Agent user agent personalizado e tamanho do texto. Controles deste site, JavaScript, imagens e cookies de terceiros. versão para computador desktop fonte zoom sessão e visualização"),
    NOTIFICATIONS("Notificações", "Permissões e avisos", "Notificações Permissão e categorias de notificação no Android. permitir avisos som vibração toque downloads concluídos falhas de download não perturbe interceptação de links fim da fila todos downloads"),
    EXIT_DIAGNOSTICS("Diagnóstico de encerramentos", "Histórico local do Android, sem dados sensíveis",
        "crash travamento falha encerramento fechar downloads diagnóstico processo memória ANR"),
    ACTIVITY("Atividades", "Histórico do aplicativo", "Atividades Histórico de downloads e do navegador. downloads navegador eventos registro"),
    TORRENT("Configurações de torrent", "Conexões e preferências", "Configurações de torrent Importação, monitoramento, conexões, descoberta, criptografia e portas. importação monitoramento descoberta criptografia portas torrent adição remoção automática transmissão transporte dht pex lsd semeadura rastreadores sequencial forçar anúncio rechecagem verificação em lote bloqueio de IP lista de pares IPv4 IPv6 CIDR blocklist"),
    TORRENT_SEARCH("Buscar torrents", "Provedor de pesquisa", "Buscar torrents Consulte o provedor Torznab que você configurar. torznab jackett prowlarr magnet"),
    QUEUE("Fila e conexões", "Downloads simultâneos e partes", "Fila e transferências Downloads simultâneos, conexões avançadas e novas tentativas. fila e transferências novas tentativas partes http tamanho mínimo para dividir buffer intervalo"),
    NETWORK("Rede e limites", "Velocidade e restrições", "Rede e limites Restrições de rede, velocidade total, limite por domínio e conexões HTTP por servidor. rede velocidade total velocidade por rede limite Wi-Fi limite dados móveis perfis de velocidade wifi wi-fi vpn dados móveis carregamento bateria nível mínimo bateria percentual pausa bateria baixa velocidade limite segundo plano background download host domínio domínio exato site por domínio taxa conexões HTTP por servidor conexões simultâneas tamanho máximo por arquivo nos dados móveis limite celular"),
    DOWNLOAD_PROXY("Proxy dos downloads", "Conexão HTTP e autenticação do proxy", "proxy http https proxy autenticação servidor porta conexão downloads rede"),
    STATS("Estatísticas", "Histórico de transferências", "Estatísticas dos downloads Volume registrado e conclusões por período. estatísticas dos downloads volume registrado conclusões histórico gráfico"),
    SMART("Download inteligente", "Detecção automática de links", "Download inteligente Detecção de links, episódios, extensões e ação da sugestão. episódios extensões ação da sugestão séries área de transferência links copiados ao tocar"),
    FEEDS("RSS / Atom", "Fontes e atualizações", "Fontes RSS / Atom Atualizações periódicas, regras e itens de mídia. fontes rss atom atualizações periódicas regras itens de mídia rss atom filtros anexos"),
    LINK_AUTH("Autenticação", "Cookies e credenciais", "Autenticação por link URL, usuário, senha, cookies e Referer. autenticação por link url usuário senha referer credenciais endereço"),
    CUSTOM_CATEGORIES("Categorias personalizadas", "Nome, ícone, extensões e pasta",
        "downloads arquivos extensão destino classificação organizar editar criar categorias"),
    FOLDER("Pasta padrão", "Destino e regras de nome dos downloads", "Pasta padrão Escolha onde guardar novos downloads. guardar novos downloads diretório destino armazenamento regras de nome do arquivo renomear prefixo sufixo substituir extensão"),
    ADVANCED("Avançado", "Opções adicionais", "Configurações avançadas Arquivos e filtros, energia, vídeos, rede HTTP, guias e links. configurações avançadas arquivos filtros energia vídeos rede HTTP guias links tela cpu wifi wi-fi converter ts para mp4 mkv formato de saída transmissões hls dash legendas divisão agendamento equilibrar últimas partes HTTP segmento final reduzir conexões adaptar 429 503 descompactar ZIP automaticamente extrair descompactação automática extração pasta dos ZIP adiar downloads aparelho aquecer aquecimento meta tráfego diária mensal UTC temperatura proteção térmica energia ligar android inicialização boot reinício recuperação fila limpeza automática do histórico retenção registros antigos concluídos"),
    PROFILES("Perfis", "Sessões e preferências", "Perfis do navegador Separe sessões, histórico e preferências. perfis do navegador histórico perfil cookies isolamento"),
    ADS("Bloqueio de anúncios", "Proteção e filtros", "Bloqueio de anúncios Nível de proteção e listas de filtros. nível de proteção listas de filtros desativado equilibrado agressivo publicidade adblock"),
    HTTPS_FIRST("Priorizar HTTPS", "Prefira conexões criptografadas no perfil atual do navegador.", "http conexão insegura segurança certificado ssl tls"),
    PRIVACY("Privacidade", "Cookies, cache e dados dos sites", "Privacidade do navegador Cookies, armazenamento dos sites e cache do WebView. privacidade do navegador armazenamento webview dados limpar android"),
    FAVORITES_BACKUP("Backup de favoritos", "Exportar e restaurar favoritos", "Backup de favoritos Exporte ou restaure os sites favoritos. sites favoritos importar bookmark"),
    BATCH("Downloads em lote", "Importar vários links", "Downloads em lote Cole uma lista de links ou abra um arquivo TXT. lista de links arquivo TXT importar múltiplas urls gerar letras números marcadores intervalos passo zeros"),
    LINK_CHECK("Checar link", "Verificar disponibilidade", "Checar link Verifique um endereço HTTP ou HTTPS. HTTP HTTPS resposta tamanho retomada faixa"),
    INTEGRITY("Integridade", "Verificação de arquivos", "Integridade e verificação Confira um arquivo e compare com um valor de referência. integridade e verificação valor de referência hash checksum sha256 validação"),
    SCHEDULE("Agendamento", "Downloads programados", "Downloads agendados Consulte e gerencie os downloads programados. downloads agendados fila horários calendário"),
    DEVICES("Entre dispositivos", "Transferências pela rede local", "Entre dispositivos Envie arquivos e links pela rede local e consulte o histórico. envie arquivos links histórico wifi wi-fi transferência qr pareamento"),
    SPACE("Espaço do ReiVex", "Aplicativo, dados e cache", "Espaço do ReiVex Aplicativo, dados locais, cache e downloads. downloads espaço volume armazenamento arquivos ícones navegador"),
    CLEANUP("Limpeza", "Limpar itens locais", "Limpar itens locais Remova os ícones de sites guardados neste aparelho. ícones de sites guardados limpeza cache armazenamento"),
    TRANSFER_BACKUP("Backup da transferência", "Preferências e tarefas públicas", "Backup da transferência Exporte ou restaure as preferências de download e tarefas públicas protegidas por senha. fila tarefas senha exporte restaure preferências conexões partes limites tentativas exportar importar"),
    ABOUT("Sobre o ReiVex", "Versão, licenças, créditos e avisos.", "compilação código termos privacidade"),
    ;

    fun matches(query: String) = settingsLookupMatches(query, "$title $description $keywords")
}

internal data class SettingsSection(val title: String, val targets: List<SettingsTarget>)

internal enum class SettingsGroup(val label: String, val preview: String, val sections: List<SettingsSection>) {
    GENERAL("Geral", "Aparência, idioma e player", listOf(
        section("Personalização", SettingsTarget.APPEARANCE, SettingsTarget.QUICK_TILES),
        section("Exibição", SettingsTarget.DOWNLOAD_DISPLAY, SettingsTarget.PROGRESS_OVERLAY, SettingsTarget.VIDEO_PLAYER),
        section("Notificações e histórico", SettingsTarget.NOTIFICATIONS, SettingsTarget.ACTIVITY, SettingsTarget.EXIT_DIAGNOSTICS),
    )),
    DOWNLOADS("Downloads e torrents", "Conexões, filas, rede e automação", listOf(
        section("Fila e conexões", SettingsTarget.QUEUE, SettingsTarget.STATS),
        section("Rede e limites", SettingsTarget.NETWORK, SettingsTarget.DOWNLOAD_PROXY),
        section("Gerenciamento", SettingsTarget.FOLDER, SettingsTarget.CUSTOM_CATEGORIES, SettingsTarget.SMART, SettingsTarget.FEEDS,
            SettingsTarget.LINK_AUTH, SettingsTarget.TORRENT, SettingsTarget.TORRENT_SEARCH, SettingsTarget.ADVANCED),
    )),
    BROWSER("Navegador", "Perfis, sites e privacidade", listOf(
        section("Navegação", SettingsTarget.PROFILES, SettingsTarget.SITE_MANAGER, SettingsTarget.SITE_DISPLAY),
        section("Segurança e privacidade", SettingsTarget.ADS, SettingsTarget.PRIVACY, SettingsTarget.HTTPS_FIRST, SettingsTarget.PASSWORD_GENERATOR),
    )),
    TOOLS("Ferramentas e rede", "Utilitários e dispositivos", listOf(
        section("Downloads e arquivos", SettingsTarget.BATCH, SettingsTarget.LINK_CHECK, SettingsTarget.INTEGRITY),
        section("Automação e rede", SettingsTarget.SCHEDULE, SettingsTarget.DEVICES),
    )),
    STORAGE("Armazenamento e backup", "Espaço, limpeza e restauração", listOf(
        section("Armazenamento local", SettingsTarget.SPACE, SettingsTarget.CLEANUP),
        section("Backup e restauração", SettingsTarget.TRANSFER_BACKUP, SettingsTarget.FAVORITES_BACKUP),
    )),
    ABOUT("Sobre o ReiVex", "Versão e informações", listOf(section("Informações", SettingsTarget.ABOUT))),
}

private fun section(title: String, vararg targets: SettingsTarget) = SettingsSection(title, targets.toList())

internal fun findSettingsTargets(query: String): List<SettingsTarget> = SettingsTarget.entries.filter { it.matches(query) }


internal fun findBrowserSettingsTargets(query: String): List<SettingsTarget> =
    SettingsGroup.BROWSER.sections.flatMap(SettingsSection::targets).filter { it.matches(query) }
