# Torrents recebidos do Nuvio no Android

O Nuvio Mobile **1.0.1** (3cfc311b) mantém a referência P2P
`torrent://<infoHash>?index=<índice>` separada da URL gerada pelo motor.
No player já aberto, a ação de player externo encaminha a referência por
`ACTION_VIEW` com MIME de vídeo. Ela não envia metadados, rastreadores nem
o arquivo .torrent original. O comando Baixar, por outro lado, usa a
fila interna do Nuvio. Não adicionamos integração com a fila do Nuvio.

- [Referência do stream](https://github.com/NuvioMedia/NuvioMobile/blob/3cfc311b494f25213f5b95a3afdfa619b83ceb50/composeApp/src/commonMain/kotlin/com/nuvio/app/StreamDestination.kt#L155-L156)
- [Ação de player externo](https://github.com/NuvioMedia/NuvioMobile/blob/3cfc311b494f25213f5b95a3afdfa619b83ceb50/composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreenRuntimeUi.kt#L452-L477)
- [Encaminhamento Android](https://github.com/NuvioMedia/NuvioMobile/blob/3cfc311b494f25213f5b95a3afdfa619b83ceb50/composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/ExternalPlayerPlatform.android.kt#L67-L77)

O ReiVex abre a revisão automaticamente, sem iniciar comunicação P2P.
Depois de **Buscar arquivos**, apresenta a lista verificada; quando o
Nuvio enviou o índice, pré-seleciona somente o arquivo correspondente.
Índice inválido ou não encontrado não vira download de todos os arquivos.
Um hash enviado sem rastreadores depende da descoberta disponível nos
pares. Não é possível inventar rastreadores ausentes. Entradas magnet e
descritores .torrent preservam os dados válidos já fornecidos.

O Nuvio TV **1.1.1** usa hash, índice e rastreadores internamente e
entrega ao player externo a [URL HTTP temporária](https://github.com/NuvioMedia/NuvioTV/blob/4cb3e3492a1e17a911702e74926bedecd593edea/app/src/main/java/com/nuvio/tv/ui/screens/stream/StreamScreenViewModel.kt#L1777-L1797).
Esse endereço não é um descritor nem um magnet. O ReiVex mantém o
encaminhamento HTTP existente, com as opções de cabeçalhos da revisão
normal, sem deduzir hash do link. Isso preserva também o fluxo HTTP
utilizado pelo Anikku e pelo Animuru. A URL temporária pode deixar de
funcionar quando a sessão do aplicativo de origem terminar.

## Validação

- Com dois arquivos pequenos de autoria própria, conferir o recebimento
  de um magnet, um descritor .torrent concedido pelo Android e um
  `torrent://` explícito com índice.
- A abertura da revisão não deve fazer requisições aos pares. Depois de
  buscar metadados, cancelar deve deixar fila e armazenamento sem tarefa.
- Confirmar que somente o arquivo selecionado é publicado e que um índice
  inexistente não inicia o download inteiro.
- Com conteúdo autorizado, repetir no Android físico pelo botão de player
  externo do Nuvio Mobile. No TV, testar o link HTTP somente enquanto a
  sessão original estiver ativa. Conferir também o compartilhamento HTTP
  com cabeçalhos do Anikku e do Animuru.
