# Auditoria de ponta a ponta do ReiVex

Escopo: PR #42. Base da etapa ampliada: `5402b2c`. Este arquivo separa inventário, código rastreado, cenários executados e medições que exigem aparelho. Uma rota na lista não significa que foi executada. Não confundir aprovação do build com validação visual/física.

## Convenções de evidência

- **Código:** ligação identificada entre ação, estado persistente, serviço e efeito, incluindo caminhos de falha conhecidos.
- **Simulação:** teste JVM/Robolectric ou fixture local que produz uma transição e verifica o efeito.
- **Aparelho:** execução Android real, com versão, orientação e resultado. Ausência de aparelho não conta como aprovação.
- **Pendente:** item inventariado, sem evidência concluída. A leitura estática não prova ausência de vazamentos, travamentos, lentidão ou regressões de bateria.

## Superfícies a percorrer

1. **Downloads**: adicionar URL, recebimento de link compartilhado, confirmação, seleção de origem e edição, fila, busca e filtros, categorias, velocidade/ETA, ações individuais e em lote, detalhes e menu, pasta de destino, reciclagem do processo, estado cancelado e limpeza, métodos HTTP e RSS/Atom. Seguir até algoritmo, armazenamento, notificação e publicação para Arquivos.
2. **Navegador**: barra e sugestões, navegação/voltar, abas e lista, histórico, favoritos e backup, limites de coleta e Download Inteligente, permissão por site/Android, modo desktop, sessão privada, perfis, adblock, aba que perde renderer, páginas offline e retorno de arquivos/transferências.
3. **Ferramentas**: downloads agendados, importação por texto/TXT, checagem de link, cálculo e comparação de integridade, atividades, pareamento e transferências em rede local (arquivos/textos/links), progresso, cancelamento e acesso negado. Conferir rotas duplicadas e retorno ao mesmo menu.
4. **Arquivos**: vídeos, músicas, imagens, documentos, APKs e outros; busca, ordenação e menu; gerenciador SAF, subpastas, renomear/apagar e histórico, abrir internamente ou com outro app, permissões revogadas, nomes/MIME conflitantes, arquivo lento, ausente ou truncado, arquivo grande, retomada e erro de codec.
5. **Configurações**: comparar menu, pesquisa, valor persistido, quando o consumidor aplica e o que acontece em reinício. Verificar os 30 destinos atuais:
   - **Geral/aparência:** Aparência, Atalhos no painel do Android, Exibição de downloads, Player de vídeo, Notificações, Atividades.
   - **Downloads/torrents:** Configurações de torrent, Buscar torrents, Fila e transferências, Rede e limites, Estatísticas, Download inteligente, RSS/Atom, Autenticação por link, Pasta padrão, Configurações avançadas.
   - **Navegador:** Perfis, Visualização de sites, Bloqueio de anúncios, Privacidade.
   - **Ferramentas:** Downloads em lote, Checar link, Integridade, Agendados, Entre dispositivos.
   - **Armazenamento e informações:** Espaço do ReiVex, Limpar itens locais, Backup da transferência, Backup de favoritos e Sobre.
6. **Entradas e serviços do Android:** os dois ícones de launcher, intent Abrir com para vídeo, links HTTP/SEND, magnet/.torrent, atalhos do painel, notificações e pausa, provider de downloads/páginas offline, WorkManager/JobScheduler, processo privado, sessão de música, PiP, retomada após reinício. Revisar permissões mínimas; repetir com acesso revogado.

## Cenários transversais para executar ou sinalizar

- Abrir por Downloads e por uma pasta SAF, alternar app, voltar à lista, rodar retrato/paisagem e mudar tema durante diálogo. Conferir que a ação só dispara uma vez e que a navegação não some por baixo.
- Servidor lento, sem rede, resposta inválida, arquivo incompleto, cancelamento durante criação do destino, ausência de armazenamento e recuperação após matar/suspender processo. Confirmar o mesmo progresso ou justificativa para reiniciar, sem assumir que a retomada é possível.
- Conceder/negar/revogar notificações, SAF, câmera, microfone ou localização no ponto em que são usados. Conferir que a negação não desativa módulos sem motivo e não vaza dados entre perfis.
- Comparar interfaces em Android mais antigo (mínimo configurado: API 24), próximo das mudanças de permissões/SAF/execução em segundo plano e atual (target 36). Mostrar quais APIs foram simuladas e quais precisam de aparelho.
- Comparar tempo de resposta e uso de memória, bateria e CPU no mesmo roteiro e rede, com uma sessão longa incluindo troca de aba, torrent e reprodução. São medições, não inferências de build.

## Evidências de início

- A navegação principal tem cinco destinos reais: Downloads, Navegador, Ferramentas, Arquivos e Configurações. O redirecionamento de rotas antigas em `visibleDownloadRoute` não comprova que telas legadas de projetos/GitHub sejam acessíveis. Nenhum componente externo para esses módulos aparece no manifesto inicial.
- O player do gerenciador recebe a URI de arquivo autorizada numa Activity privada. Os testes focados do head inicial exercitaram a entrega de toque em duas dimensões de tela, classificação/intent do leitor e validação de SAF, totalizando 25 testes aprovados. O roteiro específico está em [player e abertura de arquivos](player-touch-and-file-opening.md).
- A inicialização da fila lê a mesma lista persistente em `DownloadSnapshots.refresh` e novamente em `downloads.all` antes de agendar. A correção precisa preservar a política de recuperação. A limpeza de perfis pendentes também faz I/O em inicialização; não deslocar operações WebView para outra thread sem verificar o contrato e a guarda de identidade.
- A PR #40 tornou permanente a restauração das guias normais. Em `DownloadBrowserActivity.normalTabSnapshot`, os endereços no estado da Activity passam pela mesma política de restauração local; o perfil ativo e a guia selecionada são preservados separadamente. Não atribuir a essa versão o antigo interruptor `restore_tabs`. Ainda é preciso testar relançamento do processo e perfil indisponível.
- A busca global legada aparece no repositório, mas a rota `SEARCH` é remapeada para Downloads no host atual. Isso não é evidência de um botão de busca global quebrado. Auditar as buscas efetivamente expostas de Configurações e Arquivos separadamente.
- Entradas exportadas verificadas no manifesto: vídeos locais (Abrir com), atividades/aliases de URL e compartilhamento, torrent e launcher. Os serviços de atalhos e transferência iniciada pelo usuário exigem permissões de sistema; os provedores de conteúdo e a prévia SAF são não exportados. O manifesto não substitui testes de negação no Android.
- Para perfil, fila e rede, há regressões existentes que encadeiam componentes em vez de validar só texto: `ProfileDownloadWireTest` redireciona duas origens locais para comparar cookies do perfil e cabeçalhos; `DownloadRecoveryHttpFixtureTest` simula retomada e tempo de resposta excedido; `DownloadQueueRecoveryTest` semeia estados persistidos e prazos; `ProfileBoundMediaDataSourceTest` verifica se o fluxo de mídia usa o contexto correto. Elas fazem parte da base, que teve 604 testes JVM aprovados, 9 ignorados e 28 do navegador no build #237; novos commits requerem nova evidência.

Referências de plataforma: [gerência de perfis WebView](https://developer.android.com/reference/androidx/webkit/ProfileStore) e [medição de inicialização](https://developer.android.com/topic/performance/appstartup/analysis-optimization). Use Perfetto/FrameTimeline no aparelho antes de atribuir ganhos de FPS ou bateria a uma alteração.

## Rastreio por módulo

- **Aparência, abas e menus:** a shell mantém o destino e a origem de Configurações e Ferramentas e remapeia as rotas aposentadas. `ReiVexShellNavigationTest` verifica o retorno e as rotas antigas; `SettingsCatalogTest` verifica destinos únicos e busca. No rastreio das opções de Downloads, as 17 flags avançadas mais aplicativo padrão, atraso e filtros chegam ao motor, ao navegador ou à UI; as 13 opções de exibição têm consumidores. Efeitos de Wi-Fi/CPU, desenho efetivo e retorno num telefone continuam em validação física. Campos de URL, cookies e Referer da revisão não usam `rememberSaveable`.
- **Privacidade do navegador:** limpar cookies e dados de sites usava os stores padrão ainda que a sessão selecionada fosse outra. A confirmação identifica o perfil, captura seu ID e não troca para o padrão se o perfil capturado for removido. A limpeza de cache WebView é global e fica rotulada como **todos os perfis**. `BrowserDataControlsTest` verifica a captura durante mudança de seleção, exclusão, WebView sem suporte e perfil ausente. Os testes de restauração defensiva cobrem usuário/senha, query/fragmento e headers; guias privadas não entram no snapshot. [Stores por perfil](https://developer.android.com/reference/androidx/webkit/Profile) e [cache WebView](https://developer.android.com/reference/android/webkit/WebView#clearCache(boolean)).
- **Leitores e arquivos:** o gerenciador passa apenas o item escolhido a uma Activity privada. A biblioteca de concluídos é outra entrada, mas reusa os leitores. Imagem usa decodificação amostrada e exibe erro; PDF renderiza uma página por vez; textos são limitados a 512 KiB; EPUB e ZIP têm limites de leitura/extração. Música é encaminhada a um serviço de mídia que não depende da tela. Não assuma suporte de decodificador no telefone; menus externos continuam disponíveis, e a instalação de APKs depende do Android.
- **Ferramentas:** na perda de rede, o host local agora usa o mesmo encerramento de sessão do botão Encerrar: revoga a sessão, fecha um conteúdo já aberto e descarta o texto de memória; mantém os metadados de histórico. O caminho de pareamento oferece colar o link se câmera for negada, e arquivos parciais de envio não são marcados concluídos. As rotas de backup de favoritos e preferências validam e mostram prévia antes de aplicar; os backups legados que não têm rota atual permanecem intactos. Histórico antigo de módulos aposentados não é apagado pela ação explicitamente restrita a Downloads/Navegador.
