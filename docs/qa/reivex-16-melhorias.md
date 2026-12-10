# ReiVex: 16 melhorias de estabilidade e gestão de downloads

Base: `a6272fd3` (já incorpora a MR !9). Uma única MR de trabalho, sem merge
automático. O ADM 14.0.43 é referência funcional; não se utiliza código,
recursos gráficos ou configurações proprietárias do aplicativo.

| # | Entrega e evidência exigida |
|---|---|
| 1 | Handoff Nuvio: validar URI/cabeçalhos, isolamento, GET inicial e redirecionamento. Distinguir DNS inicial, pós-redirecionamento e erro HTTP. Confirmar no A15, sem coletar URLs assinadas nem trocar o DNS do Android. |
| 2 | Aba Downloads: separar falha fatal de WebView, falha de leitura e uso de memória. Cobrir estados, abertura/retorno rápido, histórico grande e concorrência. A pilha ou reprodução no A15 é necessária para confirmar o encerramento relatado. |
| 3 | Metadados P2P: medir da janela até metadados/arquivo acionável; quantificar descoberta e espera interna, não só o timeout. Mesmo torrent autorizado, rede e aparelho; cache frio e quente separados, mediana/p90 e falhas; preservar índice do Nuvio. |
| 4 | Rechecagem real pelo handle que pertence à sessão existente. Testar estado inválido, callbacks atrasados, cancelamento e invalidar dados oferecidos ao player até nova confirmação. |
| 5 | Anúncio real pelo handle e seus rastreadores existentes, sem ignorar intervalo mínimo do servidor; distinguir pedido aceito de resposta do tracker. |
| 6 | Retomada autenticada por faixa e versão, reaproveitando somente bytes confirmados; regressões de interrupção, processo reiniciado, range inválido, redirecionamento e mudança de versão. |
| 7 | Menu central de sites que opere as regras existentes. Separar perfil do navegador, origem exata e credenciais protegidas por link; não mostrar cookies/senhas em texto ao abrir a lista, não copiar sessão privada ou de outro perfil. |
| 8 | Sobreposição opcional inicialmente desligada, com permissão de sistema solicitada após escolha explícita. Sem nomes/segredos; reutilizar progresso, ajustar posição/tamanho/cores/opacidade, remover ao desativar/ficar ocioso e testar revogação. |
| 9 | Proxy opt-in, escopo claramente declarado e autenticação protegida; autenticação do proxy não pode chegar ao destino. Falha fechada se o proxy obrigatório está indisponível, sem proxy global para simular isolamento por perfil. |
| 10 | Um único gerador inclui números/letras, múltiplos marcadores, faixas, passos e zeros; preserva o formato antigo e revisão manual. Testar expansões grandes, URLs inválidas e ausência de sondagem. |
| 11 | Seleção de múltiplos torrents elegíveis para semear, usando os limites/serviço atuais. Não semear sem arquivos verificados nem reiniciar automaticamente downloads. |
| 12 | Som e vibração por interceptação, erro, conclusão individual e última conclusão da fila. Respeitar canais/DND, notificações desativadas, idempotência e limites de eventos. |
| 13 | Limite por tamanho em rede móvel, separado da cota de tráfego; testar tamanho conhecido/desconhecido, redirecionamento, VPN, mudança de rede e preservação de progresso. Comunicar o que está aguardando e por quê. |
| 14 | Limpeza de registros datados configurável, desligada por padrão; preservar arquivos físicos, tarefas ativas, dados em quarentena e entradas legadas sem data confiável. |
| 15 | Automatizar com agendamento e restrições Android sem serviço permanente novo; restaurar fila após reinício, respeitar conectividade, energia e inatividade. Tornar ações pós-fila explícitas e limitadas ao que Android permite. |
| 16 | Controles reais para altura, cores, campos visíveis, menu e visão conjunta de ativos/concluídos; manter padrões Seal, contraste, chaves de lista e ações existentes. |

## Validação

Testes direcionados por etapa e compilação do commit final. ZIP/APK de teste,
ensaios host e CI não substituem testes no Galaxy A15 ou comparação com ADM.
Nenhuma alteração de CI, assinatura, Android TV ou ReiAnix é parte deste trabalho.

## Caminhos e verificações desta rodada

- Handoff externo: confirmação automática deixa de buscar cookies do
  WebView comum quando a tarefa vem de outro aplicativo. Credenciais
  explícitas continuam vinculadas à origem. A etapa DNS identifica a
  falha observada sem mudar resolvedor, VPN ou validação TLS.
- Downloads: leituras da tela respondem a transações confirmadas e são
  agrupadas durante atualizações. A tela em repouso não varre o histórico
  a cada segundo. O teste do servidor e o teste de transação não são a
  reprodução de um encerramento real no Galaxy A15.
- Torrents: nos metadados, o evento nativo antecipa a leitura e preserva
  o fallback por consulta periódica. Modo avançado expõe tempos sem hosts.
  Rechecagem pede confirmação nativa antes de oferecer peças ao player.
  Anúncio manual usa somente os rastreadores da tarefa e respeita os limites.
  Semeadura em lote só admite dados privados preservados verificáveis
  (itens exportados sem os dados de semeadura não são copiados ou baixados).
- Após erro sem validador, bytes antigos não são usados na nova resposta:
  o prefixo é mantido até uma resposta de substituição segura. Se a origem
  não permitir confirmar a identidade, não há como prometer retomada sem
  baixar novamente esses bytes.
- Rede móvel: tamanho máximo por arquivo HTTP direto, não cota de volume.
  Valores desconhecidos aguardam Wi-Fi/Ethernet; o limite não serve como
  política global para torrents, mídias adaptativas ou protocolos externos.
- Janela flutuante: desabilitada por padrão, Android 8+, aprovação do próprio
  Android. Mostra apenas progresso agregado, sem abertura automática de serviço.
- Automação: a nova opção ao ligar reaproveita o agendamento durável e os
  limites ativos. Não abre o aplicativo nem muda rádios, não transforma
  trabalho comum em UIDT, não tem serviço novo em espera. O aviso opcional
  de fila finalizada é informativo; não interfere em outros aplicativos.
- Limpeza automática somente das entradas concluídas antigas com data
  válida, em lotes limitados e se explicitamente habilitada. Os arquivos,
  pastas e registros indeterminados continuam intocados.
- Para validação física: testar Nuvio com o mesmo fluxo/host e exportar
  somente diagnóstico sanitizado se falhar; em um crash anotar ação/build
  e classe da exceção ou tipo de saída, nunca enviar cookies/URLs assinadas.
  P2P: comparar cache frio/quente nas mesmas condições e registrar mediana,
  p90 e taxa de sucesso. Conferir permissões da janela e canais, reboot
  com espera, integridade ao trocar de rede, contraste e rotação.
