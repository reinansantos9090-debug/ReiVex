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

## Fork corrigido e revisão sem digitação

O fork analisado possui dois formatos. A [branch padrão no commit
13556a79](https://github.com/reinansantos9090-debug/NuvioMobile/blob/13556a79a826dd873c352851159de206542e3bd4/composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/ExternalPlayerPlatform.android.kt#L156-L167)
entrega o hash e o índice em `torrent://` e separa os rastreadores num
array. A [variante magnet-first no commit
f4117dfe](https://github.com/reinansantos9090-debug/NuvioMobile/blob/f4117dfe0e486ab24567ad56089e469ff321f9a0/composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/ExternalPlayerPlatform.kt#L82-L89)
usa um magnet com um único índice em `so=<índice>`, a extensão de seleção de arquivo de [BEP 53](https://www.bittorrent.org/beps/bep_0053.html). O ReiVex
consome esse índice antes de entregar o magnet ao motor. Seleção inválida
ou múltipla não vira seleção de todos os arquivos.

O campo mostra o magnet contendo apenas a identidade do torrent. A
revisão informa o índice e a quantidade de rastreadores aceitos, sem
expor seus endereços, e mantém os dados em memória na recriação da tela.
Rastreadores inválidos, destinos locais óbvios e excesso de dados são
ignorados. Na entrada externa com índice ou array, rastreadores com
consulta ou caminho não padrão não são adicionados, pois podem conter
chaves de acesso; nenhum rastreador é inventado. Só há rede após **Buscar
arquivos** (ou depois da confirmação explícita de baixar todos quando
não houver índice). O índice, se fornecido, pré-seleciona somente o
arquivo correspondente. O seletor desse recebimento não oferece baixar os
demais arquivos. Se o aplicativo só enviar uma URL HTTP de
reprodução, não há dados do torrent para recuperar.

Verificar em Android físico com conteúdo próprio: escolher ReiVex no
seletor do fork, comparar índice recebido com o arquivo pré-selecionado,
girar a tela antes de confirmar, cancelar sem criar tarefa e repetir com
as duas variantes do fork.
