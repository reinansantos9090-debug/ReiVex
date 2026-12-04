# Arquivos e biblioteca multimídia: critérios de validação

A referência histórica é [PR #36, build #212](https://github.com/reinansantos9090-debug/ReiVex/actions/runs/47362684640), commit `58d7b061f4fab8c8dca93a75f46323135bc38a67`. Esse build não valida a versão atual. O histórico serve para recuperar técnicas testadas, não para importar outro aplicativo, banco, conta, chave ou perfil.

## Contratos comuns

- A aba Arquivos lê saídas concluídas do índice já existente de downloads. Não varre outras pastas, não promove downloads parciais e não abre resultados de rede.
- Mostrar no máximo uma entrada por URI de saída; preservar arquivos de mesmo nome em pastas diferentes. Um registro removido do histórico não apaga o arquivo. Preservar o seletor externo, compartilhamento e fluxos de legendas existentes.
- As seis categorias usam a ordem do print aprovado: Vídeos/Músicas, Imagens/Documentos, APKs/Outros arquivos. Testar texto ampliado, orientação, retorno e restauração de aba.
- Cada leitor deve poder reportar indisponibilidade após exclusão externa, falha da mídia, permissão revogada ou formato incompatível. Não usar acesso geral a arquivos ou capturar credenciais de navegador.
- Componentes de mídia devem tocar somente arquivos locais nesta biblioteca. Uma fonte pública de metadados não autoriza imagens por si só. Imagens remotas precisam de proveniência, permissões de reutilização e atribuição; usar thumbnail local quando não houver licença verificável.
- No Google Play, não contornar política do sistema de instalação. O recebimento de um APK é distinto de instalá-lo; exigir iniciativa do usuário e seguir as restrições auditadas para a distribuição.

## Checklist de aceite

- Baixar um arquivo de cada categoria, incluindo MIME genérico, e confirmar que aparece em uma única categoria. Conferir saídas por MediaStore, SAF e o provedor de saídas legadas.
- Abrir diretamente pela aba Arquivos, buscar, ordenar e voltar sem sair do aplicativo. Repetir com fonte ampliada e navegação por gestos. Conferir tema padrão escuro e preservar a seleção de tema.
- Reproduzir MP4/MKV locais, alternar faixas e legendas, retomar a posição após reabrir, reproduzir o episódio seguinte e conferir agrupamentos da mesma obra com temporadas diferentes.
- Reproduzir áudio local, confirmar metadados incorporados, navegar por artista, álbum, favoritos e playlists; validar fila, repetição e aleatório com mais de uma faixa. Verificar modo avião, segundo plano, controles no bloqueio, e o equalizador em aparelho com/sem suporte.
- Conferir galeria, zoom e slides; PDF, TXT e EPUB offline, inclusive arquivo truncado ou protegido por senha, sem carregar conteúdo remoto.
- Conferir rótulo, versão e ícone de APK normal; informar formato não instalável e exigir ação explícita em todos os caminhos. Não tratar APKs e bundles como instaláveis pela mesma regra.
- Ler, compactar e extrair arquivos compatíveis com pasta concedida; testar colisão, cancelamento e limites. Não apagar documento de origem nem sobrescrever destino implicitamente.
- Para fontes de metadados: falhas HTTP, indisponibilidade, limite de API, acertos divergentes e fallback local. Verificar que somente títulos normalizados são enviados e que atribuições aparecem quando obrigatórias.
- Executar as verificações automatizadas aplicáveis e conferir o build do último commit. Inspeção visual e testes físicos no Galaxy A15 são independentes do build.

## Dados e licenças

- [Documentação TVmaze](https://www.tvmaze.com/api): resultados textuais e contagens públicas com crédito/link e obrigações CC BY-SA. Não são tratados como autorização de redistribuição de pôsteres do CDN.
- [Acesso a dados do Wikidata](https://www.wikidata.org/wiki/Wikidata:Data_access): dados estruturados CC0. O app só associa automaticamente um resultado de classe de mídia com título normalizado exato e, quando conhecido, ano coincidente. Mais de um candidato exato não substitui os dados locais.
- [Commons: reutilizar conteúdo](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia/en): P18 só é indicação de arquivo. Consultar a licença de cada imagem, aceitar apenas CC0, domínio público e versões reconhecidas de CC BY/CC BY-SA, guardar crédito/link/licença e evitar imagens com restrições registradas. Direitos não autorais ainda podem se aplicar. Não manter uma imagem após expirar o prazo de conferência se a fonte não responder.
- [API OFDb](https://ofdb.cc/api-info) e [licença OFDb](https://ofdb.cc/copyright): integração textual ODbL, isolada e com identificação de origem. Links de pôsteres externos não são utilizados. A consulta de amostra ao endpoint oficial de filmes trouxe título, texto e data (não representa cobertura para todos os títulos).
- [Termos da API AniList](https://docs.anilist.co/guide/terms-of-use) e [limites](https://docs.anilist.co/guide/rate-limiting): fonte prioritária para reconhecimento por título, sinopse, gêneros, nota e exibição de anime. Consulta pública de leitura, com correspondência conservadora e cache curto somente em RAM. Não há coleta em lote, exportação, backup, réplica de catálogo ou autenticação compartilhada. O limite atual foi confirmado em uma consulta de amostra (30/min); o código respeita pausas e cabeçalhos de bloqueio. Os termos atuais permitem uso não comercial e descrevem a faixa comercial gratuita inferior a US$ 150 mensais e licença acima do limite; não usar a API em serviços concorrentes não complementares.
- [Kitsu JSON:API](https://hummingbird-me.github.io/api-docs/) e [Termos do Kitsu, §§ 1.3 e 4](https://github.com/hummingbird-me/kitsu-web/blob/the-future/markdown/terms.md): fallback de fatos públicos sob demanda (título, datas, categorias, nota e episódios), sem conta, catálogo persistente, cópia de sinopses ou imagens. A documentação descreve a consulta pública, mas os Termos restringem reprodução/reuso separado de conteúdo e remetem a termos específicos da API disponíveis mediante solicitação. As descrições ou imagens protegidas do Kitsu não são copiadas.
- A [referência AniList de mídia](https://docs.anilist.co/reference/object/media) documenta URLs de capa e banner, mas não estabelece licença de redistribuição das imagens fornecidas por terceiros. Isso não equivale a uma proibição geral do AniList nem a permissão automática. O app prioriza capas/banners com autorização verificável por arquivo no Commons, preserva autores/fontes/licenças e usa miniatura local quando não há imagem elegível ou o recurso está indisponível. A ficha do provedor fica acessível no link de origem.
- Música: tags e arte incorporada em arquivos locais são a primeira fonte. [MusicBrainz](https://musicbrainz.org/doc/MusicBrainz_API) separa as condições do serviço web das [licenças dos dados](https://musicbrainz.org/doc/About/Data_License); tanto serviços comerciais quanto uso de arte do Cover Art Archive têm condições próprias. Wikidata CC0 pode complementar referências musicais, mas não oferece catálogo/arte comercial com cobertura garantida. Nenhuma API paga ou de licença comercial incerta é chamada pelo player musical.
- [Política de instalação de pacotes na Play](https://support.google.com/googleplay/android-developer/answer/12085295): o ReiVex não pede a permissão restrita, não instala silenciosamente e não tenta contornar recusas do Android. Ler metadados de um APK é independente de instalá-lo; o usuário decide abrir pelo sistema.

## Recuperação do player da versão #212

O player do histórico vivia em `com.reianix.reianix_local.NativePlayerActivity`, com componentes de controles e opções em `ui/player`. A versão de referência usava Media3/ExoPlayer. Não foi encontrada libmpv ativada nesse build. Não foi copiada a Activity antiga, pois ela depende do banco, da aplicação, das contas e da navegação do ReiAnix.

No ReiVex atual, a biblioteca dá ao player apenas as URIs autorizadas daquela fila local e das legendas associadas. A configuração de mídia não reaproveita cookies do navegador nem permite que manifestos locais busquem segmentos externos. As preferências antigas inspiram novos controles, gravados separadamente, sem migrar dados de outro aplicativo.

- Verificar toque simples e duplo, seek lateral/horizontal, brilho/volume, toque longo com retorno à velocidade anterior, cancelamento, bloqueio e zoom/pan no dispositivo. Ao cancelar um gesto ou alternar o vídeo, não deixar controle temporário ativo.
- Verificar velocidade, intervalo, timer, proporção, orientação e barras do sistema, autoplay optativo, fila e marcadores de abertura/encerramento, reinício, controle em tela cheia e corte da cena. Ao sair, o app deve restaurar a janela e não sobrescrever a preferência de sistema do usuário.
- Verificar escolha de trilhas e idioma preferido, legendas embutidas e baixadas, tamanho/margem e estilo padrão do Android. Conferir opção de diagnóstico técnico em vídeo com várias trilhas.
- Verificar retomada em intervalo periódico e após navegar para outro vídeo, histórico persistente e deduplicação da sequência de episódios.
- Verificar PiP manual e, quando ativado, automático, com volume de sistema disponível como de costume, áudio contínuo, ações funcionais e retorno à mesma posição. O Android pode desabilitar PiP por aplicativo, aparelho ou política. A notificação de mídia em vídeo é opcional e distinta do serviço musical.
