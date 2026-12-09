# Lista de vídeos, player original e reprodução durante o download

O escopo é local. A aba Arquivos mantém as seis categorias, com vídeos em lista direta pelo nome real do arquivo. Um toque em um vídeo disponível abre o player, sem ficha, banner, sinopse ou navegação principal dentro dele. Miniaturas, quando disponíveis, vêm dos arquivos no aparelho. O gerenciador suporta pastas autorizadas pelo Android e não precisa de permissões amplas de armazenamento.

## Referência obrigatória do player

Comparar a árvore de [58d7b06](https://github.com/reinansantos9090-debug/ReiVex/tree/58d7b061f4fab8c8dca93a75f46323135bc38a67), da PR #36, com o [build #212](https://github.com/reinansantos9090-debug/ReiVex/actions/runs/47362684640). Comparar a Activity, controles, painel de opções, ícones/recursos e contratos de reprodução. Conferir em retrato e paisagem: tamanhos e posições, animações e gestos, menus e submenus, faixas de áudio, legendas, velocidade, proporções, rotação e PiP. Não importar componentes de catálogo antigo nem usar o build histórico como evidência do build atual.

## Reprodução durante o download

- O índice local atribui um ID estável por download. Informar progresso por arquivo e não inventar porcentagem para tamanho desconhecido. Nem o player nem a lista efetivam ou duplicam transferências.
- O motor de downloads verifica integridade e controla os intervalos. O player só lê bytes confirmados, aguarda lacunas sem simular fim do arquivo e preserva sessão, posição e pausa na publicação. Destinos e formatos incompatíveis ficam na lista e mostram por que ainda não podem ser abertos.
- Testar rede lenta, avanço para parte ausente, interrupção, pausa/retomada, cancelamento e publicação com player aberto. Medir requisições para provar que não há uma segunda transferência. Testar acesso negado, MediaStore e destinos SAF quando permitirem a leitura.
- O gerenciador distingue exclusão física de remoção do histórico. Testar renomeação, URI diferente, colisão, pasta aninhada, falta de permissão e preservação de progresso/marcadores.
- Na atualização a partir da antiga biblioteca, confirmar que apenas dados/caches do catálogo remoto foram removidos. Não testar apenas o build: o Galaxy A15 é a verificação física de gestos, rotação, PiP, ausência de piscada e responsividade.

## Matriz de paridade extraída do snapshot #212

| Arquivo histórico | Conferência |
| --- | --- |
| `ui/player/ReiAnixNativePlayerControls.kt` | Camadas superior, central e inferior na ordem e posição originais; retorno, estados de carregamento, ação central, barra de posição, bloqueio/desbloqueio, lista e avanço de episódio. |
| `ui/player/ReiAnixNativePlayerOptionsPanel.kt` | Painel principal com navegação, autoplay, velocidade, temporizador, gestos, outras opções, PiP e reinício. Gestos: horizontal, volume, brilho, toque duplo e pressão longa. Outras opções: histórico, marcadores e informações. |
| `ui/settings/ReiAnixSettings.kt`, seção de reprodução | Autoplay, continuar, velocidade padrão, modo de vídeo, resolução e FPS máximos, zoom, bloqueio, intervalo do toque duplo, multiplicador da pressão longa, gestos por eixo, canais de áudio, idiomas, escala/margem/estilo/ativação de legendas, modo imersivo, rotação, PiP e ocultação automática. Conferir que cada opção altera o comportamento, não apenas a interface. |
| `NativePlayerActivity.kt` e `res/layout/native_player_view.xml` | Ordem das camadas de vídeo, legenda e controles, consumo de gestos, posição após retomar, redimensionamento/rotação e estado antes e depois de PiP. Não confundir a preparação para troca de episódio com a publicação do mesmo arquivo progressivo. |
| `downloads/DownloadPlayback.kt` | O snapshot já usava uma identidade interna para leitura progressiva e evitava que o Matroska esperasse pelo índice de busca ao final. O contrato novo deve igualmente manter a URI interna estável e só expor bytes confirmados, sem herdar o acesso irrestrito a rede. |

## Limites de compatibilidade

- Durante a transferência, o MP4 precisa ter índice de abertura disponível (fast-start). Um MP4 com índice no fim fica acessível normalmente após concluir. Matroska/WebM e MPEG-TS dependem do codec do aparelho; HLS/DASH não são tratados como um arquivo único ainda aberto para escrita.
- Uma resposta 206 com faixa e ETag corretos que termina antes de entregar todos os bytes não confirma a parte atual. Quando já há um checkpoint esparso, a nova tentativa mantém os bytes previamente validados e confere novamente origem, identidade e hashes. Respostas incompletas repetidas sem avanço no prefixo (ou sem saldo de tentativas para esse modo) recorrem à retomada segura com uma conexão. ETag/faixa divergentes continuam acionando o caminho conservador.
- O player não abre rede. Na retomada de HTTP, apenas o prefixo contínuo durável é reaproveitado se não houver como ligar os intervalos esparsos à identidade verificada da origem e do destino; pode ser preciso baixar trechos novamente. Alguns provedores SAF não permitem leitura posicionada enquanto gravam.
- Preferências de áudio, legendas e tela ficam em Configurações → Player de vídeo. O seletor de faixas do código histórico não tinha chamada no painel Compose. Os controles e o painel originais foram reaproveitados com as adaptações de nomes/imports; o host permanece do ReiVex, sem importar banco ou catálogo. Isso não substitui a revisão física no Galaxy A15.
