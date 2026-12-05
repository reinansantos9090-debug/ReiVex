# Overrides de rastreadores por torrent

## Comportamento esperado

- A lista separa rastreadores embutidos no descritor, padrões globais e overrides explícitos deste torrent.
- A interface mostra apenas o protocolo, host, porta (se presente) e um índice de cada tracker. Caminho, query e passkeys nunca aparecem na lista; a URL completa de um ajuste fica na preferência privada. Novos ajustes só aceitam rastreadores públicos com caminho vazio, /announce ou /announce.php, sem parâmetros ou credenciais. Rastreadores de origem e globais existentes preservam a política anterior.
- Só um torrent público confirmado pelos metadados locais aceita novos overrides. Um magnet sem metadados mantém privacidade desconhecida e bloqueia adição; a tela não consulta a rede.
- Torrents privados preservam os trackers de origem, não recebem padrões globais nem overrides. O motor faz a checagem independente de `TorrentInfo.isPrivate` antes de adicionar qualquer tracker extra.
- Adições e remoções alteram apenas a lista de overrides do identificador estável `btih` (preferido em híbridos) ou `btmh`. Aplicam-se na próxima inicialização do download ou da semeadura e não param, retomam ou reconfiguram tarefas ativas.
- Remover um override salvo não remove entradas embutidas ou padrões globais. O wrapper jlibtorrent 2.1.3.0 expõe `addTracker` e `replaceTrackers`, mas não uma remoção individual; o app não chama `replaceTrackers` para simular essa operação.

## Verificações

1. Usar fixtures locais públicas e privadas; confirmar `TorrentInfo.isPrivate` e os trackers retornados por `TorrentInfo.trackers()`.
2. Conferir separação de IDs `btih`/`btmh`, isolamento entre torrents e persistência após recriar a fila.
3. Adicionar e remover um override em torrent público; confirmar que a remoção não altera metadados embutidos e que a mudança só entra no próximo início.
4. Confirmar que a interface não mostra caminho/query e que mensagens/logs não contêm URLs completas ou passkeys.
5. Confirmar que magnet sem metadados e torrents privados não recebem overrides nem padrões globais adicionais.

Os testes JVM focados estão em `TorrentTrackerOverridesTest`. Não exigem tracker remoto nem emulador.
