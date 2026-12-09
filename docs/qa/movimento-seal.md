# Transições do ReiVex e referência Seal

Auditoria de código, a partir do ReiVex `f5360c5` e do Seal `5a4f5fb`.
Referências: [rotas do Seal](https://github.com/JunkFood02/Seal/blob/5a4f5fb920e668424b4ffffa321d36f269c2e019/app/src/main/java/com/junkfood/seal/ui/page/AppEntry.kt), [transições de navegação](https://github.com/JunkFood02/Seal/blob/5a4f5fb920e668424b4ffffa321d36f269c2e019/app/src/main/java/com/junkfood/seal/ui/common/AnimatedComposable.kt) e [composição de movimento e opacidade](https://github.com/JunkFood02/Seal/blob/5a4f5fb920e668424b4ffffa321d36f269c2e019/app/src/main/java/com/junkfood/seal/ui/common/motion/MaterialSharedAxis.kt).
Os comportamentos foram reimplementados usando o Compose já existente no ReiVex, sem importar código nem recursos gráficos do Seal.

| Fluxo do ReiVex | Tratamento |
| --- | --- |
| Configurações, categorias e páginas subordinadas, inclusive acesso por busca e voltar de Avançado | Eixo X compartilhado, opacidade em etapas, direção invertida na volta. Só a tela atual recebe ações de toque e voltar. O estado por rota continua sendo salvo pelo mesmo controlador. |
| Cinco abas da barra e seus equivalentes na barra lateral | Troca de conteúdo imediata. O Seal usa um menu lateral e navegação por rotas, não essa barra de cinco abas. Não foi acrescentado um deslize entre abas. |
| Downloads, fila, agendamentos, histórico, arquivos e categorias | Sem nova animação na troca de filtro ou seção. A navegação de tarefas/logs do Seal é entre páginas; não foi aplicada a filtros do ReiVex. Indicadores de transferência continuam funcionando. |
| Ferramentas, edição, verificações, servidores, transferências locais e telas secundárias sem contraparte | Sem transição adicional. Não reter essas telas durante uma animação evita manter duas sessões ou serviços ativos. |
| Navegador normal e privado, guias, Download Inteligente e sessão de mídia | Sem nova transição de janela, WebView ou troca de guia. Menus mantêm o `DropdownMenu` existente; não se simulou o menu lateral principal do Seal no menu do navegador. |
| Menus, submenus e seletores | Quando usam a janela Material, mantém-se seu abrir/fechar padrão, também usado nos menus do Seal. Trocas de conteúdo no mesmo menu não ganham animação de rota. |
| Diálogos de confirmação e painéis inferiores | Mantêm a janela Material/Android e `ModalBottomSheet` existentes. Sem aplicar a animação horizontal de navegação por cima do movimento do painel. |
| Player original, PiP, componentes nativos e seletores do Android | Intocados. Sem mexer nos gestos do player ou nas transições que pertencem ao sistema. |

Nas configurações: deslocamento de 300 ms com curva FastOutSlowIn; saída por opacidade em 105 ms (FastOutLinearIn); entrada por opacidade nos 195 ms seguintes (LinearOutSlowIn). Em API 34+, a entrada ao avançar usa 15% da largura e a volta usa 10% e escala de/para 0,90 em 350 ms. Nas versões anteriores, o deslocamento é de 10% nos dois sentidos e não há escala. Não foi trocado o sistema de voltar do ReiVex: o movimento acompanha a navegação efetivada, não o progresso interativo do gesto do Android.

## Conferência em aparelho

- Em claro e escuro, abrir Configurações → Geral → Aparência, voltar, e repetir via busca e via Configurações avançadas. Conferir cor de fundo e ausência de sobreposição de botões.
- Repetir com escala de animações do sistema em 0×, em retrato, paisagem e durante toques rápidos em Voltar. Confirmar restauração da rolagem.
- Verificar as cinco abas, a transição de janela para o navegador, a troca de guias e as entradas de Ferramentas. Confirmar que não ganharam movimentos próprios e que o local de cada controle não mudou.
- Abrir e fechar um menu, um submenu, um diálogo e um painel inferior via toque externo, Voltar e botão visível. Confirmar os comportamentos esperados sem atraso ou segunda transição.
- Testar PiP e player antes/depois da mudança de rota. O desempenho e a fidelidade visual em aparelho não são comprovados pela suíte unitária de temporização.
