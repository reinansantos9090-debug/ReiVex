# Maglev e ReiVex: comparação funcional

Referência: [Maglev em 6a34bc2](https://github.com/Kaos599/Maglev/tree/6a34bc265c43768fd803dbaa2294092855e12189) ([mapa de funcionalidades do Maglev](https://github.com/Kaos599/Maglev/blob/6a34bc265c43768fd803dbaa2294092855e12189/handbook/feature-map.md)) e [ReiVex em e5d138b](https://github.com/reinansantos9090-debug/ReiVex/tree/e5d138bc87cb359f5c35f259a809a3a494bbc74d). A implementação do ReiVex é original: não foram copiados código, listas de indexadores, imagens nem bibliotecas do projeto de referência. O Maglev usa GPL-3.0; o ReiVex tem Apache-2.0.

| Área | O que existe no Maglev | Decisão para o ReiVex |
| --- | --- | --- |
| Captura de mídia | Eventos do navegador, inspeção de vídeo e manifestos, seleção de streams e encaminhamento com contexto. | Adicionar contador acessível de opções encontradas no botão existente do navegador. O ReiVex já distingue mídia pela resposta HTTP, pelo player visível e por links explícitos; preserva URLs assinadas e não trata um cabeçalho isolado como prova de arquivo. A adaptação passa a mostrar respostas genéricas sem extensão apenas com `Accept` explícito de mídia e HTTP 206 com faixa válida, e ignora segmentos TS que correspondam exatamente a um manifesto já carregado. |
| Motor HTTP | Segmentação, retomada após reinício, renovação de links, prioridade e limites. | Já existem motor HTTP/HLS/DASH, renovação de links, diagnóstico, fila e ajuste de partes. A PR #32 trata o teto de 32 separadamente. O motor Rust do Maglev não foi transplantado. |
| Navegador | Lista de bloqueio, HTTPS, controle de pop-ups, históricos, favoritos e dados da sessão. | Já existem filtros, favoritos, histórico, guias, downloads e sessão privada própria. Preservar confirmação, origem dos dados e isolamento da sessão. |
| HLS/DASH | Detecção, escolha de formato/qualidade, junção; a compatibilidade depende da fonte. | Reaproveitar motores e seletor existentes; nenhuma promessa de paridade para todos os formatos, extração específica de site ou conteúdo protegido. |
| Torrents | Seleção de arquivos, magnet, limites, importação e reprodução progressiva. | Preservar jlibtorrent, opções de rede, importação, limites e semeadura do ReiVex. Seleção prévia de arquivos de um descritor .torrent local; magnets mantêm o fluxo anterior. As peças compartilhadas necessárias do BitTorrent v1 podem tocar fronteiras de arquivos não selecionados, mas o ReiVex só exporta os escolhidos. |
| Busca de torrent | Agrega numerosos índices pré-configurados, filtros e fontes personalizadas. | Busca Torznab manual com endpoint indicado pelo usuário; sem índices pré-instalados. A chave é opcional, em memória, e exige HTTPS. O usuário revisa o magnet antes de adicionar. |
| RSS/Atom | Regra de correspondência, acompanhamento e encaminhamento. | Feeds fornecidos pelo usuário, filtros de inclusão/exclusão e consulta periódica opcional. Anexos passam por revisão; não há fila automática, assinatura externa ou fonte padrão. |
| Legendas | Scrapers e provedores de terceiros, alguns recebem nome ou fingerprint. | Não enviar nome/hash de arquivos automaticamente. A captura de tracks do navegador já existe. Downloads e Arquivos agora aceitam um link direto explicitamente escolhido para uma legenda, com nome associado ao vídeo e pasta autorizada quando disponível. |
| Condições de transferência | Limites de rede, bateria, carregamento, agendamento. | Fila de links ganha opções de pausar abaixo de 20% (exceto carregando) e de exigir VPN reportada pelo Android. Isso não garante tráfego pelo túnel em apps com split tunneling e não muda o comportamento de torrents. |
| Estatísticas | Histórico dedicado com tendências de uso. | Resumo local por data da inclusão, tipo e bytes registrados, sem coleta, conta ou acesso aos arquivos. Não equivale a um medidor diário de tráfego. |
| Backup | Exportação de configurações, fontes e histórico. | Favoritos podem ser exportados separadamente. O novo preset portátil só inclui parâmetros de transferência, tem prévia e verificação de integridade; não exporta URLs, credenciais, histórico ou permissões. Um backup completo de filas e feeds ainda é distinto. |
| Aparência/acessibilidade | Temas, tipografia e ajustes da interface. | Preservar identidade atual. Tema/ícone/animações foram tratados separadamente na PR #31; não duplicar antes de integrar. |
| Armazenamento/serviço | SAF, transferência em segundo plano, importação e notificações. | Já há armazenamento Android/SAF, gerenciamento de arquivos, fila em segundo plano e notificações. Respeitar restrições do Android de energia e clipboard. |
| Integrações extras | Downloader por plataformas de vídeo, autenticação de sites, assistente OpenRouter, atualização do app. | Sem assistente, automação de login, downloads específicos do YouTube ou dependência de yt-dlp nesta entrega. Download direto genérico respeita os recursos e permissões da origem. Não implementar auto-instalação. |

Veja também [comparação da detecção](smart-download-discovery.md) e [especificação Torznab](https://torznab.github.io/spec-1.3-draft/torznab/Specification-v1.3.html).

### Itens auxiliares do mapa

- **Compartilhar/colar**: ReiVex já recebe links pelo Android e tem captura opt-in da área de transferência. Em Android recente a leitura em segundo plano não é equivalente à de uma janela em foco. A revisão continua obrigatória.
- **Ajuda, falhas e atualizações**: a fila existente tem ações de falha, integridade, reintentos e diagnósticos do link. Não foram importados solicitações de avaliação, rastreio de falhas remoto ou auto-instalação. Avisos específicos de versão precisam de release própria.
- **Gestos, multisseleção e undo**: organização, filtros e imports em lote existem, mas não há equivalência para todos os gestos, cartões e histórico de desfazer do Maglev. Não alterar gestos nem exclusões para copiar a aparência sem uma revisão específica.
- **Continuidade e armazenamento**: a fila já tem reativação durável por WorkManager, verificação de espaço e SAF. As permissões de pasta não são transferíveis pelo backup. A tela de pesquisa agora encontra as opções de configuração sem exigir navegar todos os grupos.
- **Watches e indicadores de saúde de fontes**: os feeds permitem acompanhamento por regra. Não foi criado monitor de busca em toda a internet nem catálogo autossincronizado de índices. Um conjunto de fontes exige revisão frequente e confiabilidade independente.
- **Técnicas de engenharia**: o Maglev cobre fases de download e atualizações com modelos de estados. O ReiVex usa testes JVM, fixtures de navegação e testes HTTP e BitTorrent reais em loopback; este PR não incorpora a suíte TLA+/Maestro nem usa emulador.

## Verificação no Galaxy A15

- Abrir uma página HTTPS com recursos controlados: mídia única, várias qualidades, link sem extensão sob disposição de download e conteúdo de iframe. Confirmar que falsos positivos não entram na fila e sessão privada não compartilha dados.
- Conferir envio de uma legenda de origem conhecida e a associação ao nome do vídeo, sem buscas externas automáticas.
- Revisar um feed próprio, testar itens repetidos, regra de filtro, atualização manual e condições de rede.
- Confirmar que a seleção de torrent guarda apenas os arquivos selecionados e que pause/reabra não perde a seleção.
- Ativar restrições de bateria e VPN, testar troca de rede e conferir o aviso da fila. Verificar exportação e importação de preset e estatísticas após excluir um registro.
