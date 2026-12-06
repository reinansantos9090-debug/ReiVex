# Matriz de aceitação da evolução do ReiVex

A presença de código ou de uma tela não equivale a validação no aparelho.
O README desta etapa, o CI da PR e o [roteiro do Galaxy A15](A15_TEST_PLAN.md)
são fontes diferentes de evidência. Use apenas o APK do SHA confirmado na revisão
que for entregue. O roteiro no dispositivo não é pré-requisito para continuar o desenvolvimento.

| # | Critério | Evidência prevista ou limite |
|---|---|---|
| 1 | Aplicativo original funciona | CI verifica identidade e entrada com o pacote original. Abertura e migração da versão instalada exigem Android. |
| 2 | Downloads originais preservados | Motor reaproveitado, testes JVM selecionados e fixture HLS no CI. Vazão, quedas e recuperação no roteiro A15. |
| 3 | Navegador interno | Activity existente com WebView, abas, histórico e favoritos. UI, suspensão e comportamento de sites no roteiro. |
| 4 | Navegador → Downloads | Fluxo confirmado no código; fixture cobre oferta e proteção contra interações sintéticas. Validação de rede real no roteiro. |
| 5–6 | Projetos utilizáveis, vários projetos | SQLite local, CRUD, tarefas, notas, filtros e testes de migração/portabilidade. |
| 7 | Integração GitHub | Leitura pública funciona sem conta. O login, a leitura privada e escritas precisam de GitHub App real autorizada no Device Flow. |
| 8–10 | Repositórios, commits e PRs | Rotas oficiais, paginação, visualização e testes de escopo; dados privados não entram no cache local. |
| 11 | Administração de issues | Operações explícitas, permissão e confirmação. Issues públicas podem ser vinculadas aos links de projetos. Testar escritas remotas com repositório de teste e conta autorizada. |
| 12 | Comparação de código | Compare oficial, diff unificado e indicação de conteúdo omitido ou cortado. |
| 13 | GitHub Actions | Consulta execução/checks e logs limitados, disparo confirmado só com configuração/permissão. Nenhuma execução de produção é usada como teste. |
| 14 | Atividades reais | Eventos dos módulos e monitor público opcional, com referência inicial silenciosa e amostragem. |
| 15 | Atualizações identificadas | Releases públicas, tags, cache e origem vinculada por ID de projeto. Releases privadas não são consultadas automaticamente. |
| 16 | Notificações Android | Canais e escolhas por módulo onde existem eventos reais. Entrega em segundo plano depende de permissão, Android e bateria. |
| 17 | Dashboard real | Contagens locais/atualizações, leitura pública GitHub sob demanda com cache datado. Sem métricas inventadas. |
| 18 | Configurações persistentes | Opções de downloads, navegador, painel e atalhos em armazenamento local. |
| 19 | Backup e restauração | Projetos, origens de favoritos normais e layout e atalhos do painel em fluxos separados. Sem credenciais, histórico privado ou preferências sensíveis. |
| 20 | Pesquisa global | Busca local; diálogo separado para pesquisa pública GitHub sem enviar o texto usado localmente. |
| 21 | Desempenho | Dados e chamadas limitados, sem alterar o padrão do motor. Não há benchmark no A15 executado pelo CI. |
| 22 | Dados locais preservados | Sem recriar a fila; migração SQLite explícita. APK de assinatura temporária não é caminho de migração de produção. |
| 23 | Credenciais protegidas | Keystore, escopo da GitHub App, armazenamento privado, sem tokens exportados. |
| 24–25 | Testes principais e build | Conferir execução do último SHA. Sucesso em commit anterior não valida o seguinte. |
| 26 | Ausência de regressões | CI reduz risco. Não é possível confirmar ausência de regressão física antes da instalação e de uso real. |
| 27 | Sem IA integrada | Nenhum módulo de assistente, chat, análise por IA ou chamada a provedor de IA no app. |

Pontos externos ou deliberadamente limitados:

- É preciso informar um Client ID **público** de GitHub App com Device Flow
  para testar autenticação; permissões de repositório vêm da instalação autorizada.
- A assinatura estável e os testes físicos não são substituídos por artefatos temporários.
- A origem do quadro solicitante não é exposta de forma adequada no seletor
  de arquivos do WebView; a solicitação é bloqueada. Não existe uma opção
  simulada de notificações de sites.
- O navegador privado depende de suporte a perfis do WebView e funciona com
  restrições. Não promete anonimato ou todos os recursos da sessão normal.
- Não há serviço de sincronização entre dispositivos configurado. A restauração
  local oferece validação, prévia e confirmação sem simular sincronização remota.
