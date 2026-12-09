# ReiVex: acompanhamento das nove frentes

Escopo solicitado após o build #243. Continuação na PR #43. A PR #37 já está mesclada; a #42 é auditoria separada, não incluída nesta branch. IDs abaixo são para rastreio, não representam implementação por si.

**Estado:** `#43` = entregou a parte descrita no checkpoint a3eeb1d (build #243, verificações físicas separadas); `=` = entrada e implementação localizadas no código de base, não adicionar duplicata; `~` = parcial ou precisa conferir integração; `✓` = implementado nesta etapa, aguarda CI do checkpoint; `→` = primeira etapa atribuída, não validada. Sem marcação = a cumprir. Um único PR e commits intermediários; nenhum merge sem autorização. A versão atual do APK não é prova de uma tarefa pendente.

## 1. Navegador

- **B01** #43 grupos de guias
- **B02** #43 guias fixadas
- **B03** guias em árvore
- **B04** reordenação por arraste
- **B05** #43 pesquisa em guias abertas
- **B06** ~ suspensão: só a guia ativa tem WebView; medir descarte de estado/miniatura restante
- **B07** #43 modo de leitura
- **B08** tradução de páginas completas ~ tradução local por idioma no documento ativo e ação de desfazer; extração limitada de texto, sem quadros externos nem formulários; verificação física pendente
- **B09** ✓ leitura dos artigos renderizados no modo de leitura com voz Android local
- **B10** ✓ salvar a página inteira em PNG no navegador normal, Android 8.0+; captura vertical com limites, via seletor do Android. Validação física pendente.
- **B11** ✓ abrir impressão do Android para imprimir ou salvar PDF, conforme destinos disponíveis
- **B12** exportar artigo para EPUB
- **B13** tela dividida
- **B14** barra personalizável
- **B15** gestos configuráveis
- **B16** posição da barra de endereço
- **B17** rolagem automática
- **B18** tema escuro no site
- **B19** pesquisa de texto selecionado em outra guia
- **B20** atalho de site na tela inicial Android
- **B21** busca unificada: favoritos, histórico, guias e offline
- **B22** ✓ endereço HTTPS personalizado por perfil normal, com consulta codificada e escolha explícita
- **B23** ✓ importar e exportar favoritos HTML por perfil, com prévia, deduplicação e backup JSON preservado
- **B24** pesquisa reversa de imagem com provedor selecionado

## 2. Privacidade

- **P01** controles por site e perfil (JavaScript, imagens, cookies, desktop)
- **P02** cofre por perfil ~ busca, gravação e remoção manuais com autenticação do Android; preenchimento interno disponível em navegador compatível; serviço Autofill do Android e testes físicos pendentes
- **P03** ✓ gerador local, cópia por toque com marca sensível, sem armazenamento
- **P04** ✓ limpeza por domínio com confirmação do perfil; somente WebViews com DELETE_BROWSING_DATA, sem fallback global
- **P05** limpeza ao sair quando habilitada
- **P06** ✓ ação opcional de link limpo: mantém assinatura conhecida, parâmetros úteis, fragmento e compartilhamento original
- **P07** ~ tratamento de cookies de terceiros existente; conferir ajuste por perfil
- **P08** HTTPS prioritário com aviso antes de HTTP ~ preferência opcional por perfil normal; reescreve endereços explícitos e GETs de quadro principal interceptados; redirecionamento HTTP exige confirmação. Histórico, POST e navegações internas do WebView não são uma garantia universal; validação física pendente.
- **P09** DNS seguro na API disponível
- **P10** proxy autenticado conforme suporte real
- **P11** ~ conferir proteção para abrir aplicativos externos automaticamente
- **P12** ocultação seletiva de elementos
- **P13** estatísticas de anúncios e rastreadores
- **P14** ✓ exceções do filtro de rede para origens HTTPS exatas, no perfil normal atual; não altera filtros visuais, navegação, janelas adicionais nem modo privado. Sem metadados de origem e tipo reconhecidos no WebView, os filtros permanecem ativos. Verificação no Galaxy A15 pendente.
- **P15** avisos verificáveis para endereços suspeitos
- **P16** compatibilidade do WebView com controles de WebRTC

## 3. Downloads

- **D01** = limite individual já aparece em DownloadsScreen e é aplicado em DownloadEngine/DownloadGlobalLimiter
- **D02** ✓ limite com ReiVex em segundo plano, sem monitorar apps externos
- **D03** ✓ perfis de velocidade, preservando configurações atuais
- **D04** espelhos verificados ~ fallback sequencial antes dos primeiros bytes, sem unir origens; SHA-256 completo exigido
- **D05** ✓ importar Metalink v3/v4 revisando cada arquivo e SHA-256; permite revisar todas as fontes
- **D06** FTP/FTPS
- **D07** SFTP com host key validada
- **D08** WebDAV ~ navegação HTTPS e cópia direta via seletor, sem credenciais persistentes; fila, retomada e envio ao servidor ainda não implementados
- **D09** filas independentes ✓ filas nomeadas, suspensão de novos inícios e movimentação sem perder progresso; limites globais preservados
- **D10** ~ limite de velocidade agregado por domínio exato para arquivos HTTP(S) diretos, combinado aos tetos global/individual, inclusive faixas e redirecionamentos. Ajustes entram em vigor quando as transferências ativas terminarem. Limite de conexões por domínio, HLS/DASH e teste físico pendentes.
- **D11** cotas diária/mensal
- **D12** ~ conferir limites por servidor nas conexões efetivas
- **D13** ~ verificação manual e automática antes de publicar: hash informado pelo usuário, Digest legado e SHA-256 RFC 9530 aplicável a downloads HTTP diretos; ensaio físico pendente
- **D14** importação SFV ✓ Ferramentas → Integridade → Verificar lista SFV; lê a pasta selecionada, verifica CRC32 sem modificar arquivos e exibe resultado individual. Teste físico do seletor pendente.
- **D15** renomeação por regras
- **D16** armazenamento por site/extensão/tamanho
- **D17** modelos de URLs numeradas
- **D18** download da versão mais recente por regra explícita em origem autorizada
- **D19** exportar registros/links
- **D20** backup/reimportação completos sem credenciais expostas
- **D21** ✓ desfazer a remoção de um registro concluído por 30 segundos no perfil em que foi removido. O arquivo e a fila não mudam; revalidação rejeita conflitos de identidade. Teste físico pendente.
- **D22** duplicar tarefa e configurações ~ ação para downloads HTTP diretos sem parâmetros nem sessão; cópia pausada, com nome novo, sem credenciais ou progresso. Mantém fila, prioridade, conexões, limite e checksum. Teste físico da ação pendente.
- **D23** sons e vibrações por resultado
- **D24** gráfico de velocidade por transferência ✓ no menu do download, medições recentes em memória, sem sondagem adicional
- **D25** informações de conexões e segmentos

## 4. Download Inteligente

- **I01** ✓ galeria com prévias quando o WebView libera os pixels e revisão de até 20 itens
- **I02** ~ filtro por formato e pixels implementado; tamanho em bytes fica desconhecido, não há sondagem extra
- **I03** melhor resolução declarada ✓ atalho agrupa variantes comparáveis, sem consultas novas ou download automático
- **I04** ✓ variantes responsivas declaradas e imagens carregadas ao rolar, com nova captura manual
- **I05** ✓ revisão e fila de pacotes com [leitura local em blocos](smart-download-large-packages.md); não varre várias páginas. Teste físico pendente.
- **I06** ~ detecção de arquivos por tipo já existe; conferir PDF/EPUB
- **I07** regras de detecção por domínio ~ controle por origem HTTPS exata no perfil normal, com ação na página atual; sem regras personalizadas de extração.
- **I08** exclusão por site ~ bloqueia sugestões e consultas inteligentes, sem bloquear o download explícito do site. Recarga necessária ao reativar; fluxo físico pendente.
- **I09** prévia visual de mídias
- **I10** checagem de link antes de baixar tudo
- **I11** ✓ exportação TXT/CSV e revisão dos links detectados pelo seletor do Android. Só no modo normal, sem parâmetros nem credenciais observadas; isso não comprova que o endereço seja público.
- **I12** ~ identidade para duplicação já existe; conferir detecção antes de enfileirar

## 5. Torrents

- **T01** ✓ download sequencial usando o motor real
- **T02** ~ reprodução progressiva já mapeia peças verificadas; validar cobertura
- **T03** criar .torrent a partir de arquivos do usuário
- **T04** magnet para torrents criados
- **T05** ~ seleção de arquivos já existe; distinguir níveis de prioridade
- **T06** detalhes dos pares
- **T07** ~ revisar rastreadores por torrent e adicionar/remover ajustes próprios para torrents públicos verificados. Aplica no próximo início; não altera originais/padrões globais e não adiciona a torrents privados ou sem metadados.
- **T08** ~ rechecagem avulsa: motor oferece forceRecheck, mas o ReiVex não mantém handle após conclusão; falta fluxo próprio
- **T09** mover arquivos sem perder progresso
- **T10** ✓ lista local IPv4/IPv6 para pares nas novas sessões; [limites e verificação](torrent-peer-blocklist.md). Teste físico do seletor e motor Android pendente.
- **T11** gráfico de peças
- **T12** ✓ gráfico passivo da disponibilidade das peças entre pares já conectados, sem confundir com peças verificadas no aparelho. Sem contagens durante semeadura; teste físico pendente.

## 6. Arquivos

- **A01** = extrair ZIP em SafeZipOperations
- **A02** = compactar arquivos em SafeZipOperations; ampliar pastas se não cobertas
- **A03** ~ GZIP em Arquivos: descomprime localmente para uma saída verificada; .tar.gz produz o .tar, ainda sem abrir TAR, 7Z e RAR. Teste físico pendente.
- **A04** ✓ extração seletiva
- **A05** descompactação opcional automática
- **A06** cofre com criptografia e biometria
- **A07** duplicação de arquivos por conteúdo
- **A08** arquivos grandes e downloads antigos
- **A09** lixeira/restauração
- **A10** renomeação múltipla
- **A11** ✓ editor UTF-8 via SAF até 512 KiB, com cópia separada e confirmação de descarte
- **A12** = visualização de documentos/imagens já existe
- **A13** ~ detalhes de APK existentes; conferir independência de instalação
- **A14** acesso a SMB/NAS
- **A15** favoritar pastas
- **A16** migrar pasta e dados parciais sem perder tarefas

## 7. Vídeo e áudio

- **M01** ✓ ferramenta local com MP4 H.264/AAC e M4A AAC: outros formatos e qualidade avançada pendentes
- **M02** ✓ extrair áudio para M4A para fonte compatível
- **M03** ✓ recortar vídeo MP4 com início e fim configuráveis
- **M04** ✓ perfis de compressão com limite de resolução, sem aumentar vídeos menores
- **M05** ✓ bitrate alvo ajustável no MP4; resultado depende do codificador do Android
- **M06** editar metadados
- **M07** incorporar capa em áudio
- **M08** incorporar legendas
- **M09** extrair áudio e legendas
- **M10** informações técnicas
- **M11** ~ PiP do player de vídeo já existe; avaliar navegador
- **M12** áudio em segundo plano no navegador

## 8. Dispositivos

- **C01** ✓ descobrir sessões ReiVex por mDNS na rede selecionada se o usuário ativar; anúncio opcional, sem segredos nem pareamento automático
- **C02** favoritos e confiança
- **C03** ✓ nome e ícone locais com padrões neutros. O nome só é enviado com escolha no pareamento e o ícone nunca sai do aparelho. Teste físico pendente.
- **C04** envio para múltiplos dispositivos
- **C05** retomada após falha
- **C06** fila do celular pelo computador com escopo e autorização
- **C07** ~ consulta manual de totais e velocidade disponível para um ReiVex pareado e autorizado. Não mostra progresso individual nem oferece controle remoto. Teste físico pendente.
- **C08** envio de pastas sem ZIP temporário
- **C09** aceitação opcional só de dispositivos confiáveis
- **C10** prévia antes de aceitar
- **C11** destino por dispositivo
- **C12** compatibilidade opt-in LocalSend

## 9. Offline

- **O01** #43 pesquisa no texto compatível (documento HTML principal no MHTML, com limites)
- **O02** ~ #43 coleções e tags; falta hierarquia de pastas
- **O03** destacar trechos
- **O04** #43 anotações
- **O05** #43 salvar apenas o artigo
- **O06** #43 controle lido/não lido
- **O07** atualizar cópia manualmente
- **O08** versões anteriores
- **O09** ✓ limite de espaço por perfil, padrão igual ao teto global anterior, não apaga cópias
- **O10** backup e importação de coleções ✓ ZIP do ReiVex pelo seletor do Android, cota e integridade validadas; sem sobrescrever páginas
  - No aviso de exportação, confirme que notas podem acompanhar as cópias e que os destaques dos artigos ficam no dispositivo. Cancele para conferir que a cópia local não mudou. Ao exportar e importar uma cópia de teste em outro perfil, confira que notas e pastas são preservadas e que os destaques não são transferidos.
- **O11** salvamento em lote
- **O12** ✓ comparação manual do texto local de páginas compatíveis, sem remover automaticamente

## Critérios de aceite e dependências

- Todas as entradas devem apontar para testes, integração e/ou impedimento comprovado antes da entrega. Não confundir preferência, protótipo ou build verde com implementação de ponta a ponta.
- WebView: não declarar suporte a DNS/proxy/WebRTC ou cookies por domínio sem comprovar API, escopo de processo e isolamento de perfis. Credenciais: biometria/Keystore, domínio e prevenção de autopreenchimento em origem indevida; não guardar segredo em texto puro. Tradução: avaliar solução local, licenças e política para conteúdo de sessão autenticada. Não enviar conteúdo de página a terceiros automaticamente.
- Downloads: limites da tarefa e servidor compõem, não substituem, o limite global. Espelhos exigem hash confiável antes de misturar partes; não transferir cookies/autorizações entre hosts. Arquivos e backups exigem contenção de caminhos, integridade e confirmação de sobrescrita. Não introduzir fontes ou funções YouTube específicas; RSS não entra como nova automação.
- Torrents: comparar API do libtorrent real e respeitar materiais autorizados. Mídia local: testar codecs no dispositivo e nunca substituir o arquivo original automaticamente.
- Rede local: descoberta não cria confiança. Autorização autenticada e escopos separados para gerenciar fila, receber ou abrir conteúdo. Não expor acesso fora da rede local por padrão.
- Testes físicos permanecem separados: WebView, ASR/TTS/biometria, SAF, rede local Android, encoders e rotas de segundo plano. Sem emulador nesta entrega.

### Referências técnicas conferidas

- [Android WebStorageCompat](https://developer.android.com/reference/androidx/webkit/WebStorageCompat): o armazenamento é associado ao perfil; a limpeza por site depende de DELETE_BROWSING_DATA. O código deve verificar a feature antes de oferecer uma ação destrutiva e selecionar o armazenamento do perfil correto.
- [Android NsdManager](https://developer.android.com/reference/android/net/nsd/NsdManager): descoberta e resolução são compatíveis conforme a versão. O anúncio deve incluir apenas metadados públicos de conexão, não token, PIN, arquivos ou controle da fila.
- [Media3 Transformer](https://developer.android.com/media/media3/transformer/transformations): a biblioteca já está no Gradle do ReiVex e atende algumas transformações locais. A combinação de entrada, codec e saída disponível ainda depende do Android/dispositivo.
- [AB Download Manager #449](https://github.com/amir1376/ab-download-manager/issues/449): pedido documentado de limite por tarefa, não evidência de ausência no ReiVex; D01 já usa a composição dos limites no motor.

### Critérios para a galeria do Download Inteligente

- Uma ação visível inicia a captura no documento atual do perfil ativo, com tamanho de resposta e número de elementos limitados. URL, dimensões naturais e lista de candidatos associados por elemento; trate `currentSrc` separado de `srcset` e não faça download só para descobrir a resolução.
- Mostrar prévias locais, lendo só a imagem já visível quando for viável sem violar origem/credenciais. Para URL externa, não enviar cookies/cabeçalhos do perfil padrão. Se a prévia não estiver disponível em segurança, rótulo explícito e sem arquivo baixado em silêncio.
- Filtrar/selecionar e adicionar como lote apenas após confirmação explícita. Cancelar não grava nada. Descartar resultado se guia, página ou perfil mudar durante a captura.
- Usar as políticas de origem e de duplicação existentes, sem canais novos de execução de JavaScript nativo. Não coletar imagens de sessão privada para a fila normal sem avaliação do contrato de privacidade.
- [AndroidX ProxyController](https://developer.android.com/reference/androidx/webkit/ProxyController): a configuração pública se aplica a todos os WebViews do app, não a cada perfil/guia. Não usar um toggle global para fingir proxy individual em perfis simultâneos. O cliente HTTP dos downloads tem contrato e configuração separados.

### Verificação HTTP do arquivo inteiro (D13)

O ReiVex compara o SHA-256 fornecido na resposta inicial HTTP direta conforme
[RFC 9530](https://www.rfc-editor.org/rfc/rfc9530.html), antes de publicar o
arquivo. `Repr-Digest` pode declarar o arquivo inteiro numa resposta parcial que
comece no byte zero; `Content-Digest` só vale se a resposta trouxer o arquivo
inteiro. Compatibilidade legada para respostas inteiras e hash explícito do
usuário continuam. O app não busca hashes à parte e não confunde hash de trecho
com hash do arquivo. O digest informado pelo servidor não autentica por si só a
origem. Esta mudança não adiciona verificação de peças nem de mídias adaptativas.
No A15 conferir arquivo direto conhecido, divergência e retomada.
