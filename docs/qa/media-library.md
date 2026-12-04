# Arquivos e biblioteca multimídia: critérios de validação

A referência histórica é [PR #36, build #212](https://github.com/reinansantos9090-debug/ReiVex/actions/runs/47362684640), commit `58d7b061f4fab8c8dca93a75f46323135bc38a67`. Esse build não valida a versão atual. O snapshot é a referência do player original, sem importar o banco, as contas, as chaves ou os perfis do aplicativo antigo.

## Contratos comuns

- A aba Arquivos usa o índice de downloads. Vídeos ficam em uma lista direta pelo nome local, sem ficha de catálogo. O gerenciador só acessa pastas que o usuário escolheu pelo Android.
- Mostrar no máximo uma entrada por URI de saída; preservar arquivos de mesmo nome em pastas diferentes. Um registro removido do histórico não apaga o arquivo. Preservar o seletor externo, compartilhamento e fluxos de legendas existentes.
- As seis categorias usam a ordem do print aprovado: Vídeos/Músicas, Imagens/Documentos, APKs/Outros arquivos. Testar texto ampliado, orientação, retorno e restauração de aba.
- Cada leitor deve poder reportar indisponibilidade após exclusão externa, falha da mídia, permissão revogada ou formato incompatível. Não usar acesso geral a arquivos ou capturar credenciais de navegador.
- Componentes de mídia só abrem arquivos autorizados ou dados locais já produzidos pelo motor de downloads; o player não busca segmentos externos. Miniaturas são extraídas dos próprios vídeos.
- No Google Play, não contornar política do sistema de instalação. O recebimento de um APK é distinto de instalá-lo; exigir iniciativa do usuário e seguir as restrições auditadas para a distribuição.

## Checklist de aceite

- Baixar um arquivo de cada categoria, incluindo MIME genérico, e confirmar que aparece em uma única categoria. Conferir saídas por MediaStore, SAF e o provedor de saídas legadas.
- Abrir diretamente pela aba Arquivos, buscar, ordenar e voltar sem sair do aplicativo. Repetir com fonte ampliada e navegação por gestos. Conferir tema padrão escuro e preservar a seleção de tema.
- Reproduzir MP4/MKV locais, alternar faixas e legendas, retomar a posição após reabrir, reproduzir o episódio seguinte quando a fila local o identificar, sem passar por uma ficha.
- Reproduzir áudio local, confirmar metadados incorporados, navegar por artista, álbum, favoritos e playlists; validar fila, repetição e aleatório com mais de uma faixa. Verificar modo avião, segundo plano, controles no bloqueio, e o equalizador em aparelho com/sem suporte.
- Conferir galeria, zoom e slides; PDF, TXT e EPUB offline, inclusive arquivo truncado ou protegido por senha, sem carregar conteúdo remoto.
- Conferir rótulo, versão e ícone de APK normal; informar formato não instalável e exigir ação explícita em todos os caminhos. Não tratar APKs e bundles como instaláveis pela mesma regra.
- Ler, compactar e extrair arquivos compatíveis com pasta concedida; testar colisão, cancelamento e limites. Não apagar documento de origem nem sobrescrever destino implicitamente.
- Na atualização, verificar que apenas os dados e caches do catálogo remoto antigo são removidos. Configurações, histórico, progresso, downloads e arquivos locais permanecem.
- Executar as verificações automatizadas aplicáveis e conferir o build do último commit. Inspeção visual e testes físicos no Galaxy A15 são independentes do build.

## Dados e licenças

- Música usa tags e capas incorporadas nos próprios arquivos. A miniatura de vídeo é local; não existem provedores externos de catálogo nesta área.
- [Política de instalação de pacotes na Play](https://support.google.com/googleplay/android-developer/answer/12085295): o ReiVex não pede a permissão restrita, não instala silenciosamente e não tenta contornar recusas do Android. Ler metadados de um APK é independente de instalá-lo; o usuário decide abrir pelo sistema.

## Recuperação do player da versão #212

O player do histórico vivia em `com.reianix.reianix_local.NativePlayerActivity`, com componentes de controles e opções em `ui/player`. A versão de referência usava Media3/ExoPlayer. Não foi encontrada libmpv ativada nesse build. Comparar a árvore desse commit e seus componentes de controles, opções, recursos e Activity; adaptar integração de dados, sem copiar o banco, contas ou navegação.

No ReiVex atual, a biblioteca dá ao player apenas as URIs autorizadas daquela fila local e das legendas associadas. A configuração de mídia não reaproveita cookies do navegador nem permite que manifestos locais busquem segmentos externos. A conferência de fidelidade deve comparar os controles, dimensões, animações, menus, gestos, preferências, PiP e rotações com os componentes históricos; não aceitar uma interface apenas parecida.

- Verificar toque simples e duplo, seek lateral/horizontal, brilho/volume, toque longo com retorno à velocidade anterior, cancelamento, bloqueio e zoom/pan no dispositivo. Ao cancelar um gesto ou alternar o vídeo, não deixar controle temporário ativo.
- Verificar velocidade, intervalo, timer, proporção, orientação e barras do sistema, autoplay optativo, fila e marcadores de abertura/encerramento, reinício, controle em tela cheia e corte da cena. Ao sair, o app deve restaurar a janela e não sobrescrever a preferência de sistema do usuário.
- Verificar escolha de trilhas e idioma preferido, legendas embutidas e baixadas, tamanho/margem e estilo padrão do Android. Conferir opção de diagnóstico técnico em vídeo com várias trilhas.
- Verificar retomada em intervalo periódico e após navegar para outro vídeo, histórico persistente e deduplicação da sequência de episódios.
- Verificar PiP manual e, quando ativado, automático, com volume de sistema disponível como de costume, áudio contínuo, ações funcionais e retorno à mesma posição. O Android pode desabilitar PiP por aplicativo, aparelho ou política. A notificação de mídia em vídeo é opcional e distinta do serviço musical.
