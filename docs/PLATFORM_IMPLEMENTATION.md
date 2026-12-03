# ReiVex: evolução modular

Esta branch é a única linha de implementação aprovada para P0, P1 e P2. Não altera o identificador `com.reivex.browser` nem as chaves da fila existente. Sem merge automático e sem assistente de IA.

## P0: primeira validação

- Início adaptativo com dados locais reais, cartões configuráveis e rotas para os módulos entregues. Intents de navegador e Downloads continuam nas Activities existentes.
- Projetos, tarefas, notas, documentos e links usam banco SQLite separado e não recriam o banco de Downloads.
- Downloads: pasta via SAF com concessão persistente, hash opcional no diálogo, velocidade/tempo estimado quando medidos, ações em arquivos concluídos e histórico sem exclusão implícita do arquivo.
- Navegador: buscas configuráveis, abas/reabertura, favoritos e histórico, sem substituir o motor de transferência.
- As cores da plataforma seguem o fundo escuro e o roxo da referência; no celular não se comprimem painéis de desktop.
- O Node fixture do HLS agora fornece as APIs de DOM necessárias. As etapas do APK e testes focados validam o commit do candidato; não equivalem a instalação no Galaxy A15.
- A PR #21 continua sendo uma linha anterior independente. Não foi mesclada, duplicada em bloco ou considerada parte da main.

## Próximas integrações na mesma PR

- Concluir isolamento de sessão WebView, controles de permissões e preservar associação de credenciais de downloads.
- GitHub via APIs oficiais e GitHub App configurado, atividades e atualização por fonte; sem ação remota automática de escrita.
- Organização avançada, backup/restauração com confirmação, busca e exportação. Sincronização remota permanece condicionada a uma infraestrutura explicitamente escolhida.

As verificações no A15, assinatura estável e GitHub App real devem constar separadamente no relatório final.

## Integração P1/P2: estado da prévia

- A navegação usa a tela inicial nova como ponto de entrada. Downloads e navegador continuam em Activities separadas. Projetos, atividades e cache de releases não exigem migração destrutiva do banco de downloads.
- O painel lê downloads, projetos, atividades e atualizações dos módulos. A busca local cobre projetos/tarefas/anotações, favoritos normais e downloads concluídos; não consulta o GitHub nem navegação privada.
- A fila suporta prioridade, início agendado, limite global HTTP/HLS e retentativas. O limite não abrange processamento local do Android Transformer. Download com hash e destinos existentes seguem por caminhos compatíveis; vazão, reinício da fila, arquivos e persistência de permissões ainda exigem testes no dispositivo.
- Navegação privada exige suporte ao recurso de perfis do WebKit e funciona em uma sessão HTTPS restrita, sem reaproveitar dados da sessão normal. A sessão desativa JavaScript, login e encaminhamento de downloads. Permissões de câmera e microfone no navegador normal exigem confirmação; localização, arquivos e notificações de sites ainda não estão implementados.
- A linha do tempo recebe transições de downloads, ações em Projetos e Favoritos/Histórico do navegador normal e resultados de releases. Não persiste endereços ou nomes de arquivos para esses novos eventos. As operações confirmadas pelo GitHub também geram eventos genéricos, sem nomes de repositórios ou conteúdo. A trilha não monitora automaticamente todos os eventos remotos.
- Projetos locais incluem tarefas, notas, links, documentos, tags, ordem, favoritos, filtros salvos e indicadores. Backup/importação/exportação abrangem dados de projetos. O navegador tem um backup separado, somente das origens de favoritos da sessão normal, sem copiar caminhos, títulos, credenciais, configurações, histórico ou dados privados. A importação adiciona vínculos sem substituir os existentes. Não existe sincronização entre dispositivos.
- Updates consulta releases públicas, com cache, verificação manual e agendada, notificações e abertura de release; não instala automaticamente. Duas releases públicas podem ser comparadas pelas notas, commits informados pela API e link oficial. PRs relacionadas podem ser consultadas manualmente para uma amostra de até cinco commits; não é uma lista completa. Releases privadas seguem pendentes.
- A integração GitHub usa APIs oficiais, não tem merge/aprovação/exclusão de branches, e depende de configurar o Client ID público de um GitHub App com Device Flow. Consulte [Configuração GitHub](github-module.md). A configuração vazia na prévia bloqueia autenticação honestamente. A sessão, permissões, paginação e operações remotas precisam ser exercitadas em uma conta de testes. O Dashboard consulta, sob demanda, contagens separadas de PRs e issues abertas de um repositório público e guarda a última leitura com data. Cache autenticado/privado, dados amplos do GitHub em Projetos e monitoramento automático de eventos seguem pendentes.
- Os testes de Robolectric novos foram fixados numa versão de Android suportada pelo runner. O alvo do APK continua Android 36. Nenhum teste novo substitui a verificação de instalação, performance, navegação e privacidade no Galaxy A15.

- O GitHub salva e remove vínculos públicos no dispositivo e recebe, a partir de Projetos, a URL de repositório já vinculada. Vínculos privados continuam só na sessão.

Para validação em dispositivo, veja o [roteiro Galaxy A15](A15_TEST_PLAN.md). O registro de atividades oferece opt-out por categoria, sem apagar os eventos já existentes.
