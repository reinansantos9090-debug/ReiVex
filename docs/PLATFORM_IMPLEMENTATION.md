# ReiVex: evolução modular

Esta branch é a única linha de implementação aprovada para P0, P1 e P2. Não altera o identificador `com.reivex.browser` nem as chaves da fila existente. Sem merge automático e sem assistente de IA.

## P0: primeira validação

- Início adaptativo com dados locais reais, cartões configuráveis, atalhos selecionáveis e rotas para os módulos entregues. Intents de navegador e Downloads continuam nas Activities existentes.
- Projetos, tarefas, notas, documentos e links usam banco SQLite separado e não recriam o banco de Downloads.
- Downloads: pasta via SAF com concessão persistente, hash opcional no diálogo, velocidade/tempo estimado quando medidos, ações em arquivos concluídos e histórico sem exclusão implícita do arquivo. A biblioteca permite filtrar categorias reais, pesquisar pelo nome e mostrar cancelados, sem alterar a fila padrão.
- Navegador: buscas configuráveis, abas/reabertura, favoritos com pastas e ícones quando conhecidos, histórico, página inicial HTTPS opcional, modo desktop por aba e ações de link por toque longo onde o WebView identifica a âncora sem ambiguidade. O motor de transferência não é substituído.
- O [redesign AMOLED](AMOLED_REDESIGN.md) usa preto com destaque azul, preservando os dados do painel e as telas completas.
- O Node fixture do HLS agora fornece as APIs de DOM necessárias. O workflow testa a suíte JVM Android e gera os APKs do commit candidato; não equivalem a instalação no Galaxy A15.
- A PR #21 continua sendo uma linha anterior independente. Não foi mesclada, duplicada em bloco ou considerada parte da main.

## Próximas integrações na mesma PR

- Concluir isolamento de sessão WebView, controles de permissões e preservar associação de credenciais de downloads.
- GitHub via APIs oficiais e GitHub App configurado, atividades e atualização por fonte; sem ação remota automática de escrita.
- Organização avançada, backup/restauração com confirmação, busca e exportação. Sincronização remota permanece condicionada a uma infraestrutura explicitamente escolhida.

As verificações no A15, assinatura estável e GitHub App real devem constar separadamente no relatório final.

## Integração P1/P2: estado da prévia

- A navegação usa a tela inicial nova como ponto de entrada. Downloads e navegador continuam em Activities separadas. Projetos, atividades e cache de releases não exigem migração destrutiva do banco de downloads.
- O painel lê downloads, projetos, atividades e atualizações dos módulos. A busca local cobre projetos/tarefas/anotações, favoritos normais e downloads concluídos; não consulta navegação privada. Um diálogo separado consulta repositórios públicos, commits, PRs e issues no GitHub, sem enviar o termo usado na busca local.
- A fila suporta prioridade, início agendado, limite global HTTP/HLS e retentativas. Cada item HTTP/HLS pode ter limite individual opcional, aplicado a partir da próxima transferência e combinado com o global sem somar as esperas. O caminho DASH no Android Transformer não usa esses limites. Download com hash e destinos existentes seguem por caminhos compatíveis; vazão, reinício da fila, arquivos e persistência de permissões ainda exigem testes no dispositivo.
- Navegação privada exige suporte ao recurso de perfis do WebKit e funciona em uma sessão HTTPS restrita, sem reaproveitar dados da sessão normal. A sessão desativa JavaScript, login e encaminhamento de downloads. Permissões de câmera e microfone no navegador normal exigem confirmação; a localização aproximada exige consentimento a cada pedido da origem HTTPS principal e autorização do Android. Arquivos e notificações de sites não são concedidos porque o WebView não expõe callbacks adequados para verificar com segurança a origem solicitante.
- A linha do tempo recebe transições de downloads, ações em Projetos e Favoritos/Histórico do navegador normal e resultados de releases. Não persiste endereços ou nomes de arquivos para esses novos eventos. As operações confirmadas pelo GitHub também geram eventos genéricos, sem nomes de repositórios ou conteúdo. Em Atividades, o usuário pode ativar monitoramento periódico de uma amostra de eventos GitHub de até quatro repositórios públicos. A primeira leitura só cria a referência; as próximas registram eventos novos com deduplicação, sem títulos nem conteúdo. A política de rede/bateria do Android pode adiar a verificação.
- Projetos locais incluem tarefas, notas, links, documentos, tags, ordem, favoritos, filtros salvos e indicadores. O ranking opcional dos últimos 7 ou 30 dias usa datas reais de tarefas criadas/concluídas; pendências atuais aparecem separadas. Backup/importação/exportação abrangem dados de projetos. O navegador tem um backup separado, somente das origens de favoritos da sessão normal, sem copiar caminhos, títulos, credenciais, configurações, histórico ou dados privados. A importação adiciona vínculos sem substituir os existentes. Não existe sincronização entre dispositivos.
- Atualizações consulta releases públicas, com cache, verificação manual e agendada, notificações e abertura de release; não instala automaticamente. Uma origem pode usar ID de projeto local para refletir nome e versão atuais. Origens manuais e o histórico anterior continuam disponíveis. Duas releases públicas podem ser comparadas pelas notas, commits informados pela API e link oficial. PRs relacionadas podem ser consultadas manualmente para uma amostra de até cinco commits; não é uma lista completa. Releases privadas seguem pendentes.
- A integração GitHub usa APIs oficiais, não tem merge/aprovação/exclusão de branches, e depende de configurar o Client ID público de um GitHub App com Device Flow. Consulte [Configuração GitHub](github-module.md). A configuração vazia na prévia bloqueia autenticação honestamente. A sessão, permissões, paginação e operações remotas precisam ser exercitadas em uma conta de testes. O Dashboard consulta, sob demanda, contagens separadas de PRs e issues abertas de um repositório público e guarda a última leitura com data. Projetos consulta, sob demanda, até três commits, PRs e issues por seção de um repositório público vinculado. A frequência de commits públicos pode ser consultada para 7 ou 30 dias, com indicador de amostra parcial. Consultas públicas anônimas elegíveis (repositórios, listas e comparações) podem ser reabertas offline por até sete dias, com data de verificação. O armazenamento offline de conteúdo autenticado ou privado não é disponibilizado.
- Os testes Robolectric usam API 35 por padrão, com substituições explícitas para cenários de outras APIs que o runner suporta. O alvo do APK continua Android 36. Nenhum teste novo substitui a verificação de instalação, performance, navegação e privacidade no Galaxy A15.

- O GitHub salva e remove vínculos públicos no dispositivo e recebe, a partir de Projetos, a URL de repositório já vinculada. Vínculos privados continuam só na sessão.

Para validação em dispositivo, veja o [roteiro Galaxy A15](A15_TEST_PLAN.md). O registro de atividades oferece opt-out por categoria, sem apagar os eventos já existentes.

O backup de preferências do Dashboard inclui ordem/visibilidade dos cartões e seleção dos atalhos internos. Arquivos da primeira versão mantêm os atalhos locais. O app revisa a prévia e rejeita uma restauração desatualizada antes de gravar. Nenhum endereço, credencial ou permissão é exportado nesse formato.

Consulte também a [matriz de aceitação](ACCEPTANCE_MATRIX.md) e a [documentação de privacidade](PRIVACY.md). Configurações separa a limpeza de cookies, armazenamento de sites e cache WebView.

Validação da suíte completa: corrigida a identificação de episódio explícito
no mesmo segmento da URL. O teste de metadados HTTP cobre agora cada etapa
real de fallback sem baixar o corpo. Os testes do gráfico de commits usam
o JSON do Android no Robolectric; o teste de migração mantém a API 28 e
fecha o banco sem assumir que SQLiteOpenHelper implementa AutoCloseable.

O painel de armazenamento consulta o [StorageStatsManager do Android](https://developer.android.com/reference/android/app/usage/StorageStatsManager)
apenas para o próprio aplicativo (API 26+), fora da thread da interface.
Não soma duas vezes o cache nem vasculha pastas compartilhadas. Downloads
registrados são uma medida separada; o total não inventa o tamanho de backups
fora do app nem uma leitura exclusiva do cache WebView.

Na biblioteca de favoritos e na página inicial, o ícone vem apenas do cache
local já preenchido pelo WebView normal. As leituras rodam fora da interface
com concorrência limitada, sem consulta externa nem dados da sessão privada.
