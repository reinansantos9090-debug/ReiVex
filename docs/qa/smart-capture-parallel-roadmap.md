# ReiVex: evolução da captura e pendências da #47

Base do GitLab: `89421895`, depois do merge da janela do Nuvio. Esta frente
progride numa branch e MR únicos. Não compor 141 + 150 + 125 como 416 funcionalidades
distintas: as listas se sobrepõem e incluem validações, ampliações e entradas antigas.

## Primeiras entregas

- Players tocados/reproduzidos com interação recente têm evidência mais forte:
  duração abaixo de dois minutos e retrato deixam de ser exclusões absolutas.
  Players escondidos, anúncios conhecidos e autoplay silencioso em loop
  continuam fora. Duração desconhecida não é tratada como zero nem como
  download validado. A captura é somente uma sugestão; nunca enfileira sozinha.
- Descoberta sob Shadow DOM aberto, com limites de varredura e sem ler raízes
  fechadas. Interação é vinculada à origem efetiva do vídeo/elemento;
  a revisão da página continua sujeita às guardas de guia, perfil e sessão.
- O arquivo automático capturado ainda passa por verificação local de formato
  e duração, com tolerância menor para clipes curtos e tratamento de rotação.
  Para HLS o manifesto precisa corresponder à duração do player; não existe
  contorno de DRM nem gravação ao vivo nesta etapa.
- Pacote: extensão, domínio com subdomínios opcionais, faixa de tamanho,
  MIME e duração quando informados, ordem por tamanho/domínio e seleção
  dos itens visíveis que preserva a seleção oculta. Totais confirmados são
  apresentados separadamente de estimativas. Nenhum filtro dispara sondagens.
- A inspeção de arquivos locais usa idioma, FPS e transferência de cor reais
  quando o Android os informa. Não representa inspeção remota de um candidato.
- D20 em parte: backup cifrado de links diretos sem sessão, restaurados
  pausados. Não inclui credenciais, cookies, arquivos parciais, torrents ou
  filas especiais. Não declarar D20 integral.
- D08: o código anterior já enfileirava WebDAV. O trabalho remanescente é provar
  retomada e segurança em rede real, disponibilidade do servidor e restrições
  de gravação/autenticação antes de declarar suporte integral.

## Próximas prioridades e critérios para não simular completude

1. **Captura local por aplicações web**: `blob:`, `data:`, objetos Canvas e
   downloads iniciados por POST pedem uma transferência explícita, delimitada
   por origem, aba, gesto, tamanho e cancelamento. Não reenviar POST, obter
   cookies de outra sessão ou criar ponte genérica que aceite arquivos arbitrários.
2. **Mídia adaptativa**: consolidar grupo/qualidade DASH, áudio, legendas, codecs e
   duração desconhecida usando sinais reais. Manifestos e segmentos não são a
   mesma coisa. Mostrar bloqueio DRM sem tentar contorná-lo. Gravação ao vivo é
   uma operação nova, com limites e somente sobre conteúdo autorizado.
3. **Grabber e galerias**: primeiro capturas limitadas de guias/URLs selecionadas,
   depois expansão com autorização clara, domínio, limites, progresso,
   deduplicação, pausa e recuperação. Não navegar automaticamente para hosts
   fora do escopo; não promover anúncios, ícones e segmentos a download completo.
4. **Renovação**: validar identidade antes de reaproveitar bytes; distinguir
   acesso negado, servidor indisponível e expiração. Não reaplicar cookies ou
   autorização em outra origem. Lotes devem respeitar fila, retomada e limites.
5. **Privacidade e rede**: DNS seguro, proxy e WebRTC dependem do WebView e do
   isolamento de perfis. Se a API não permitir cumprir isso, documentar o
   impedimento específico; não apresentar um interruptor sem funcionamento.
   Manter descoberta LAN autenticada e controle remoto explicitamente autorizado.
6. **Arquivos/transferências antigas**: fechar recuperação/reciclagem sem perda,
   SMB/NAS com consentimento do servidor, mover torrents sem perder peças e
   integração real da lista de bloqueio de IP na sessão torrent compartilhada.
   FTP/SFTP e espelhos têm recortes parciais; nunca trocar fonte depois de
   receber bytes sem provas de identidade adequadas.
7. **Validação física**: comparar precisão, velocidade, memória e bateria em
   condições iguais no Galaxy A15 com ADM/1DM; fixture e APK debug não comprovam
   paridade. Nenhum teste em emulador é incluído.

## Salvamento explícito de arquivos `data:`

No perfil normal padrão, mantenha pressionado um link com URL `data:` em uma
página HTTPS carregada. Quando o WebView fornecer o destino ao menu de toque,
o ReiVex oferece uma revisão local com nome e tamanho reais e pede a escolha
do destino Android. Não varre a página, não usa rede, não inicia fila e não
abre o arquivo após salvá-lo. Aceita tipos declarados de imagem, áudio, vídeo,
PDF e texto simples da lista do codec, até 4 MiB decodificados. O tipo declarado
não comprova o conteúdo; tipos ativos e pacotes instaláveis não são oferecidos.
Troca de perfil/guia ou navegação invalida a escolha antes da gravação.
Não funciona no perfil privado nem com `blob:`, Canvas ou POST. Em particular,
a disponibilidade do destino via toque depende do provedor WebView; validar
no Galaxy A15 com um link `data:text/plain,ReiVex` de teste, confirmando que
cancelar, trocar de guia ou navegar não salva o conteúdo. Confirmar também
que um link HTTPS comum conserva o menu de ações existente.

## Planejamento das partes HTTP sob limite por servidor

No HTTP direto, se o ajuste adaptativo estiver ligado e o limite global por
servidor for menor que o número de conexões do download (mas pelo menos 2),
o planejador usa o menor valor para calcular as partes. A opção não muda o
limite de conexões efetivamente imposto, não afrouxa o orçamento de memória,
não inicia downloads e não altera validação de respostas ou retomada. Mantém
o planejamento anterior em seleção manual, reprodução progressiva, limites de
velocidade, WebDAV e Metalink. A verificação local mede pedidos e integridade
com os mesmos limites nas duas rodadas; não é um benchmark de velocidade.

## Origem dos links e recebimento no pacote

Em **Filtrar e ordenar**, use a origem do registro como informação de
organização, não como prova de conteúdo nem autorização para baixar. A página
pode relatar uma resposta sem que o ReiVex a tenha verificado de forma
independente. Link paginado e variante deduzida de playlist não ganham um
horário inventado. A ordenação por recebimento usa somente o relógio
monotônico local dos registros recebidos, põe itens sem horário por último
e não muda a seleção. Nenhum filtro consulta a rede ou muda a forma de
enfileirar. Um registro de outra página não empresta origem ou horário.

## Cobertura da busca offline por páginas duplicadas

A busca é manual e restrita às cópias locais do perfil ativo. Mostra quantas
páginas tinham texto comparável e quantas eram curtas ou não puderam ser
lidas. Em vez de ocultar resultados acima dos primeiros 12 grupos, a lista
permite visualizar todos os grupos encontrados. Mudanças na biblioteca
invalidam os resultados sem iniciar uma nova varredura. A comparação usa
texto normalizado, não identidade binária ou visual, e não remove arquivos.

## Ocultar links detectados sem afetar os downloads

A lista de arquivos detectados oferece **Ocultar**, **Desfazer** (só a
última ocultação) e **Mostrar ocultos**. A ocultação ajusta o contador, a
lista de exportação e a leitura de novos blocos de links do pacote.
É temporária para a página, guia e perfil ativos, não exclui arquivos nem
tarefas e não inicia sondagens. Desfazer não recupera um candidato que já
expirou. O limite de 128 ocultações informa quando não puder ocultar outro
link; não faz links ocultos reaparecerem silenciosamente. Mostrar ocultos
não recarrega a página nem refaz uma varredura de rede.

## Revisar links indisponíveis na fila

O menu de ações da fila mostra os erros HTTP 401, 403, 404 e 410 confirmados
no filtro atual. 403 significa acesso recusado, não expiração confirmada.
A lista usa somente os metadados que já aparecem na fila, sem consultar
URLs, descriptografar credenciais, alterar a fila nem tentar novamente.
A troca de endereço continua individual. Pausas sem causa registrada e
fontes WebDAV não aparecem como falhas de link HTTP comum.

## Limpar e reler links locais do pacote

A releitura lê o primeiro bloco dos links do documento principal HTTPS atual
e permite continuar em outros blocos. Não recarrega a página, não faz
requisições, não clica em controles e não inicia reprodução. Após uma leitura
válida, só o rascunho do pacote é substituído, com seleção vazia. Links ocultos
e os que exigem credenciais já observadas continuam excluídos. Falha na leitura
mantém a seleção e o rascunho anteriores; mudar de página invalida a operação.
A lista não reproduz capturas anteriores de rede nem links de outros quadros.

## Nomes de arquivo consistentes no pacote

A prévia, a busca por nome ou extensão e a entrada na fila usam a mesma
sugestão local. Cabeçalhos de nome aproveitados são da URL exata e da
observação da página atual; uma consulta diferente ou outra página não
empresta o nome. MIME genérico não inventa extensão. Sem nome confiável,
a lista mostra um rótulo genérico e a tarefa parte de `download`, até o
motor receber uma identificação melhor. A sugestão não consulta o servidor.

## Ordenação do pacote por duração

A ordem por maior ou menor duração considera a duração indicada pelo player,
quando disponível. Itens sem valor confiável ficam no fim nas duas ordens,
sem alterar a seleção. A opção não consulta links para preencher valores
ausentes e não trata valores desconhecidos como vídeos de duração zero.

## Imagens de fundo CSS na galeria

A busca manual inclui fundos CSS simples dos elementos visíveis da página
principal. A leitura é limitada e não percorre iframes nem faz requisições.
O fundo é identificado como tal, sem inventar MIME ou dimensões, e exige
seleção manual. Referências já presentes na galeria têm prioridade. URLs
de fontes complexas, elementos mínimos e fundos fora da área visível não
fazem parte deste recorte.

## Galeria: dimensões e proporção

Em **Dimensões**, informe mínimos e máximos inclusivos em pixels ou selecione
orientação/proporção. Os valores são medidas intrínsecas informadas pelo
WebView para a imagem carregada; não são medidas de tela. A proporção 16:9,
4:3 ou 9:16 é exata. Fundos CSS e variantes que ainda não têm medidas
reais aparecem normalmente e só são excluídos quando o filtro precisa
dessas medidas. O filtro não consulta servidores, mantém a seleção e
mostra quantos itens selecionados ficaram fora do filtro.

## Pacotes: banda de pico declarada no HLS

Quando a descoberta nativa já leu um manifesto HLS e encontrou uma
declaração válida de `BANDWIDTH`, o pacote permite ver, filtrar e ordenar
por essa taxa declarada. Não representa velocidade medida, média ou
bitrate observado e não faz consultas extras. A declaração pertence
à variante e à página exatas, expira antes de ser usada em novos
rascunhos e não é importada da mensagem JavaScript. Valores desconhecidos
ficam no fim e não atendem a um filtro numérico ativo.
