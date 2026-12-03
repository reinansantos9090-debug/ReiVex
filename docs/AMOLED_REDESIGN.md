# ReiVex: redesign AMOLED

## Auditoria anterior à mudança

Base revisada: `34b6a30c9304b149143e8b15471975e9196e7d50`. A UI é
Jetpack Compose/Material 3. Início, Projetos, GitHub, Atividades, Atualizações
e Configurações são rotas Compose; Downloads e Navegador têm Activities
próprias, com ciclos de vida e intenções externas que não devem ser fundidos.

| Área | Achado no código-base | Contrato de preservação |
| --- | --- | --- |
| Início | O cartão selecionava um painel interno duplicado; cores e contornos ignoravam parte do tema. | Mostrar dados reais, manter ordem, visibilidade, atalhos, contagem GitHub e busca. |
| Navegação | Mais era uma folha de atalhos; GitHub e outras áreas nem sempre destacavam a seleção; Back físico de Backup saía para Início enquanto a seta voltava para Configurações. | Rotas completas, mais ferramentas como diretório, retorno consistente e preservação de índices/estado que são apropriados para salvar. |
| Downloads | O filtro “Baixando” também incluía pausados, falhas e itens na fila; ações primárias ficavam escondidas no menu, abaixo de filtros redundantes. | Fila, arquivos, limites, notificações, diagnósticos, agendamento, SAF, HTTP/HLS/DASH e credenciais continuam no mesmo motor. |
| Navegador | Barra com dimensões e gradiente próprios, página inicial com espaços fixos e menu longo. Abas, sessão privada e biblioteca já tinham telas dedicadas. | Conservar WebView, isolamento privado, permissões, recuperação de abas, favoritos e encaminhamento de download. Não persistir sessão privada. |
| Projetos | Filtros e comandos ocupavam diversas linhas antes da lista; resumo, edição e tarefas competiam na página; diálogos independentes podiam se sobrepor em falhas. | CRUD, tarefas, notas, links, ranking, filtros salvos, pesquisa, backup e navegação a partir do GitHub. |
| GitHub | Pilha interna real, mas cabeçalho/agrupamentos inconsistentes e estado apos troca de rota efêmero. | Repositórios, paginação, PRs, issues, ações e autorizações; não salvar tokens em estado de tela. |
| Atividades | Busca e filtros junto ao cabeçalho ficavam fixos, comprimindo a lista; detalhes apenas em diálogo. | Eventos reais, filtros, leitura, monitoramento e limpeza explícita. |
| Atualizações | Card de origem exibia todas as releases inline; comparação e detalhes empilhavam diálogos. | Fontes, sincronização, releases, comparação, histórico, notificações e links já funcionais. |
| Configurações | Uma lista longa misturava grupos, cards e controles; subáreas usavam retornos diferentes. | Armazenamento, privacidade, conta, backup, integrações, informações e configurações existentes. |

## Sistema visual

Preto `#000000` no canvas e barras; cinzas neutros `#0B0B0D` e
`#151518` para níveis de superfície; azul `#8AB4FF` em seleção e ações.
Acento com texto `#081A37`, contraste calculado 8,29:1. Branco e cinza
`#B7B8BF` mantêm hierarquia. A cor não é o único indicador. Paleta e
tipografia vivem em `ReiVexTokens`, com 28/20/16/14 sp para os níveis de
texto principais, 16 dp de margem e alvos interativos de pelo menos 48 dp.

Fluxo: Início › Downloads › Navegador › Projetos › Mais (diretório de telas).
GitHub, Atividades, Atualizações e Configurações têm rotas completas a partir
do diretório. Busca, personalização e backup são tarefas focadas com retorno.
As telas Compose usam transições breves de opacidade/deslocamento, mantêm
superfície opaca e respeitam a escala de animação do Compose/Android.
Activities existentes conservam a transição e pilha nativas.

## Verificação

A validação de CI da branch deve cobrir Kotlin/JVM, navegador, APKs e
identidade de pacote. O smoke visual usa build Debug x86_64 separado dos APKs
arm64 de distribuição. A inspeção do emulador não substitui benchmark,
permissões, desempenho ou atualização de uma versão instalada no Galaxy A15.
Registrar capturas e resultados observados antes de declarar o redesign
concluído. Veja também [roteiro A15](A15_TEST_PLAN.md).
