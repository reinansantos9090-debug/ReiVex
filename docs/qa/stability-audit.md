# Auditoria de estabilidade do ReiVex

Base revisada: `bf3807d`, que já contém a PR #39. Referência de interface do player: `58d7b06` (build #212). A reprodução é local e a lista de vídeos não consulta catálogo ou APIs de metadados.

## Navegação e downloads

- **Adicionar:** reproduzir as quatro combinações do atalho Navegador e da inversão. A inversão só ordena os botões; não controla se Adicionar aparece.
- **Filtros e contagem:** alterar os controles em Avançado, voltar a Downloads sem fechar o app e conferir as guias. As alterações relevantes invalidam a leitura em cache; preferências persistidas continuam usando as mesmas chaves.
- **Tema:** conferir Claro manual com Android escuro e AMOLED com Android claro. Abrir e fechar navegador/Downloads e alternar abas rapidamente. A composição e animação nativa devem usar a mesma cor. Testar a abertura a frio separadamente, pois o Android cria a tela inicial antes da leitura das preferências do app.
- **Animações:** verificar a escala e o fade nas duas direções, com e sem a preferência de redução; nenhum frame deve mostrar conteúdo sobreposto das duas páginas. Conferir retrato, paisagem, fontes ampliadas e barras transparentes.

## Configurações e armazenamento

- A busca abre os mesmos destinos dos menus. Visualização de sites é canônica em Navegador; Backup de favoritos é canônico em Armazenamento e Backup. Não mudou o formato de backup.
- As preferências de rede e privacidade não são equivalentes a seus estados no sistema: testar regras para novas conexões, dados por perfil, revogação de permissões, e sobrevivência das preferências após reinício. Não usar a persistência da chave como prova de que o serviço aplicou um ajuste.
- No gerenciador, a URI de uma subpasta possui seu próprio ID mesmo quando pertence a uma árvore concedida. Navegar dois níveis, voltar, rotacionar, renomear um arquivo concluído, tentar abrir uma árvore sem autorização e preservar o histórico ao apagar um arquivo. A autorização SAF e a confirmação de descendência não devem ser ampliadas.

## Player e estabilidade

- Comparar a interface atual com `58d7b06` em retrato e paisagem. Testar gestos de posição, brilho, volume e velocidade; áudio, legendas embutidas e externas; modo imersivo, rotação e PiP no Galaxy A15. Um teste JVM aprova uma regra isolada, não a fidelidade visual ou a resposta do decodificador.
- Conferir a posição salva após pausar, reabrir ou trocar de vídeo, incluindo um vídeo de menos de cinco segundos. Para reprodução progressiva: pausar a transferência, retomá-la, aguardar um intervalo ainda ausente e verificar que não abre outra transferência nem reinicia ao concluir.
- Rodar download HTTP com retomada válida e inválida; cancelar com pasta SAF autorizada, revogar o acesso e tentar novamente; confirmar que arquivos parciais não ficam esquecidos. Conferir uso de rede e bateria em sessão longa do navegador e dos torrents, notificações revogadas e retorno do background.
- Cancelamento e remoção de registro não devem esquecer o arquivo parcial quando o provedor não confirma exclusão ou ausência. Testar cancelamento antes de criar o destino, durante escrita e com permissão revogada; fechar o processo depois de cancelar e então tentar limpar/reiniciar. Um arquivo concluído não é apagado ao remover seu registro.

## O que a revisão não comprova

- A inspeção dos serviços, da fila de torrents, do WebView, das permissões e dos consumidores de preferências não equivale a uma medição de vazamentos, bateria ou desempenho em aparelho. Para procurar regressões, repetir o mesmo roteiro em versão anterior e nova, registrar tempo, interrupções, consumo e crescimento de memória, e comparar os resultados.
- A restauração opcional de guias normais grava por perfil; as guias privadas não entram no snapshot. A leitura do código não valida a sobrevivência da Activity ao término forçado do processo. Não alterar o padrão dessa opção durante a auditoria.
- A descoberta tardia de legenda pode exigir reconstruir a fonte do vídeo que está tocando; a posição e o estado são preservados, mas a continuidade visual depende do aparelho. Alterar a legenda de outro item da fila não deve reconstruir a fonte ativa.

## Fontes

- [Contratos de URI de documentos no Android](https://developer.android.com/reference/android/provider/DocumentsContract)
- [Tela inicial controlada pelo Android](https://developer.android.com/develop/ui/views/launch/splash-screen)
- [Contrato de substituição de mídia do Media3](https://developer.android.com/reference/androidx/media3/common/Player#replaceMediaItem(int,androidx.media3.common.MediaItem))
