# Redesign visual do ReiVex: referência e critérios

Referência: [CloudStream, revisão e8331f5](https://github.com/recloudstream/cloudstream/tree/e8331f5d067547868a2aa6af966ba39c0918b2f3). O ReiVex conserva Kotlin/Compose, modelos, permissões e fluxo de revisão de downloads. Os padrões abaixo são observações do design, não código importado.

| Referência no CloudStream | Observação | Decisão no ReiVex |
| --- | --- | --- |
| `app/src/main/res/layout/activity_main.xml`, `menu/bottom_nav_menu.xml`, `navigation/mobile_navigation.xml` | Uma estrutura principal usa barra inferior no telefone e trilho em telas largas; ferramentas abrem seus próprios destinos. CloudStream usa barra sem rótulos. | Manter os rótulos e a ordem pedida: Downloads, Navegador, Ferramentas, Arquivos, Configurações. A barra usa 70 dp como a referência; o trilho conserva espaço para os rótulos. Só usar ícones isolados no modo compacto, com descrição acessível. Fila dentro de Downloads, não como destino principal. |
| `layout/main_settings.xml`, `layout/settings_title_top.xml`, `xml/settings_general.xml` | Entrada por categoria; páginas agrupam preferências por tema, com resumos e controles no lugar da ação. | Manter seis categorias e busca única do ReiVex; títulos curtos, grupos visíveis e itens planos. |
| `layout/fragment_downloads.xml`, `layout/fragment_download_queue.xml`, `layout/download_child_episode.xml` | Cabeçalhos e ações focados no contexto; fila, históricos e detalhes não duplicam os mesmos controles. | Conservar filtros, lotes, retomada e histórico, clareando a separação entre Downloads e Fila. |
| `layout/bottom_selection_dialog.xml`, `layout/sort_bottom_single_choice.xml` | Escolhas em lista legível, com título, rolagem e seleção distinguível por componente. | Usar estilização comum de seleção, sem fazer ação destrutiva deixar de pedir confirmação ou substituir diálogos adequados a teclado. |
| `values/dimens.xml`, `anim/enter_anim.xml`, `anim/exit_anim.xml` e equivalentes `pop_*` | Recuo-base de 16 dp, entrada/saída por escala de 0,9 e fade, com transições simétricas. | 16 dp como margem padrão, linhas com alvos de toque e altura expansível, headers compartilhados. Preservar coordenação entre camadas Compose/Activity, duração curta e a preferência de reduzir movimento. |

## O que foi adaptado no ReiVex

- Início, Ferramentas e menu principal usam cabeçalho compacto e linhas de ação comuns; feedback do Download Inteligente aparece no próprio app, sem expor a URL que foi copiada.
- Downloads, Fila, arquivos concluídos, importação e torrents usam a hierarquia título/estado/ação. As escolhas de conexão e tentativas ficam agrupadas na própria página e abrem um seletor inferior; cancelamentos e outras ações destrutivas conservam a confirmação existente.
- Navegação normal e privada compartilham os componentes da barra. Guias preservam as prévias que já tinham, sem guardar dados do modo privado. Histórico, favoritos, perfis e biblioteca offline têm controles próximos do item.
- A página que um computador abre ao parear pela rede local segue a mesma paleta. As mudanças nela se limitam a CSS: scripts, campos, rotas e proteção TLS permanecem intactos.
- As rotas antigas de workspace, projetos e GitHub continuam retiradas da navegação. Não foram reativadas nem substituídas por funções externas.

## Roteiro de aceitação físico

- Em pé, paisagem e fonte grande: ordem da barra, abertura/volta em cada aba, opções longas sem corte, sono/retomada e barras do sistema. Conferir fundo AMOLED, ícones brancos e azul apenas nos cabeçalhos de seção e interruptores ligados.
- **Downloads e Fila:** download manual, vindo do navegador e compartilhado pelo Android, seletor Downloads/Fila, filtros, histórico, detalhes, falhas, velocidade, pausa/retomada e operações em lote. Conferir importação TXT e Agendados.
- **Navegador:** barra, guias, privado, histórico, favoritos, biblioteca offline e perfis. Verificar que a sugestão de download ainda requer o mesmo fluxo de revisão e que sessões não vazam entre perfis.
- **Arquivos, torrents e ferramentas:** abrir e compartilhar arquivos, pastas, prévia de arquivos compactados, listagem de torrents, semeadura, busca, integridade, cheque de link e RSS.
- **Entre dispositivos:** parear com outro aparelho por TLS local, enviar arquivo e texto, revogar sessão e voltar à aba de origem.
- **Configurações:** seis categorias e suas subseções, pesquisa, backups, links repetidos apontando para um único destino, temas existentes, interruptores e redução de movimento. Não mudar preferências no começo dos testes.
- Logs de CI e testes JVM não substituem a inspeção visual e interações reais no Galaxy A15.

## Central incorporada a Downloads

Em uma abertura a frio, a primeira tela é Downloads, com sua aba selecionada. A antiga Central não é um destino separado: seus dados de fila e revisão aparecem no resumo, e **Importar links** e **Configurações** ficam no menu da tela. Arquivos e Ferramentas continuam na barra. A Fila permanece acessível pelos controles internos de Downloads.

Se o Android restaurar o destino antigo da Fila, ele deve aparecer dentro de Downloads. Teste também Voltar da Fila para a lista e dos atalhos para Downloads; confirme a preservação dos filtros ao alternar para Configurações. Compartilhar uma URL para o ReiVex ainda abre a atividade de revisão autorizada, separada da navegação principal; não deve enfileirar sem seguir a confirmação já existente. Abra o navegador e volte para validar que a lista retoma a atualização sem outro ciclo em segundo plano.
