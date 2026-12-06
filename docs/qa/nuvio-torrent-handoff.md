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

O Android encaminha fontes externas de torrent à janela flutuante do
ReiVex, no lugar da tela principal de torrents. Com a janela ativa e
visível, o aplicativo consulta a lista em segundo plano, respeitando as
preferências de rede/energia. A consulta não cria uma tarefa ou baixa
o conteúdo. Um descritor local é lido sem rede. Só o botão **Iniciar**
agenda a transferência; **Adicionar** grava a tarefa pausada e **Cancelar**
fecha a janela sem gravá-la.

O fluxo de entrada foi inspirado na integração externa descrita
pelo [ADM na Google Play](https://play.google.com/store/apps/details?hl=pt-BR&id=com.dv.adm)
e no comportamento observado pelo usuário. A apresentação usa uma
[atividade Android com tema flutuante](https://developer.android.com/reference/android/R.style#Theme_Material_Dialog);
não solicita permissão de sobreposição e não abre a fila por cima do Nuvio.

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
- A janela deve iniciar apenas a consulta de metadados, sem tarefa na
  fila. Cancelar durante ou após a consulta não deve adicionar downloads.
- Conferir **Adicionar** (tarefa pausada, sem agendamento) e **Iniciar**
  (agendamento único, retorno ao Nuvio). Testar rotação durante a consulta,
  rede restrita, torrents desativados e abertura com índice inexistente.
- Confirmar que somente o arquivo selecionado é publicado e que um índice
  inexistente não inicia o download inteiro.
- Com conteúdo autorizado, repetir no Android físico pelo botão de player
  externo do Nuvio Mobile. No TV, testar o link HTTP somente enquanto a
  sessão original estiver ativa. Conferir também o compartilhamento HTTP
  com cabeçalhos do Anikku e do Animuru.

## Fork corrigido e revisão sem digitação

O fork analisado possui dois formatos. A [branch padrão no commit
13556a79](https://github.com/reinansantos9090-debug/NuvioMobile/blob/13556a79a826dd873c352851159de206542e3bd4/composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/ExternalPlayerPlatform.android.kt#L156-L167)
entrega o hash e o índice em `torrent://` e separa os rastreadores num
array. A [variante magnet-first no commit
f4117dfe](https://github.com/reinansantos9090-debug/NuvioMobile/blob/f4117dfe0e486ab24567ad56089e469ff321f9a0/composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/ExternalPlayerPlatform.kt#L82-L89)
usa um magnet com um único índice em `so=<índice>`, a extensão de seleção de arquivo de [BEP 53](https://www.bittorrent.org/beps/bep_0053.html). O ReiVex
consome esse índice antes de entregar o magnet ao motor. Seleção inválida
ou múltipla não vira seleção de todos os arquivos.

A janela mostra o magnet sem parâmetros privados, o nome recebido ou
confirmado e os domínios dos rastreadores compatíveis. O índice, quando
presente, é aplicado à lista verificada de arquivos, sem uma tela de
seleção. Um índice ausente não é inventado: só então a janela oferece a
transferência do conjunto informado pelos metadados. Índices inválidos,
indisponíveis, de tamanho zero ou ambíguos não iniciam nenhum download.
A tarefa preserva o hash, a seleção e a revisão verificada no motor.
As fontes automáticas aceitam somente as dicas compatíveis da política
existente e não expõem URLs de rastreadores ou parâmetros privados.

A validação no aparelho físico deve conferir que o Nuvio continua
visível sob o diálogo e retorna à mesma interação ao fechá-lo. O CI não
substitui essa verificação.
