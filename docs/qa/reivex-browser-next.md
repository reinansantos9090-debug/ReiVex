# ReiVex: continuidade do navegador

A base desta rodada inclui as PRs #43 (nove frentes) e #44 (layout de
downloads). A lista nova detalha e amplia itens de
[acompanhamento das nove frentes](reivex-nine-fronts.md). O que está abaixo
é triagem por evidência, não uma declaração de conclusão.

| Frente | Código que já existe | O que falta distinguir ou implementar |
| --- | --- | --- |
| Aparência | `BrowserChrome`, `BrowserAppearanceSettings`, visualização móvel/desktop e escala | Posição e botões configuráveis e preferências por site, sem trocar o estilo do app |
| Guias | `BrowserTabs`, `BrowserTabOrganization`, grupos, guias fixadas, pesquisa, recuperação da última guia fechada elegível | Árvores, reordenação, sessões nomeadas, fechamento em lote e UI para recuperar outras; não duplicar histórico interno. Hoje a guia ativa recebe o WebView; suspensão precisa separar salvar estado de manter mídia/transferências |
| Gestos | Barras e controles de navegação do navegador | Priorizar ações reversíveis e alternativas acessíveis; não capturar gestos do Android ou do site indiscriminadamente |
| Configurações por site | `BrowserSitePopupSettings`, `BrowserDetectionRules`, exceções de pop-ups, controle de descoberta por origem | Aplicar só ao perfil certo e à origem observada; não prometer configuração por subframe ou POST com APIs que não cobrem esses caminhos |
| Filtros | `BrowserAdBlock`, `BrowserFallbackBlocker`, `BrowserFilterLists` | Contadores e diagnóstico sem log de URLs com dados privados; distinguir bloqueio de rede de ocultação de elementos |
| Privacidade e segurança | `BrowserPrivateScreen`, `BrowserHttpsFirstPolicy`, perfil privado com limpeza, opção HTTPS normal, link limpo, cofre manual | Confirmar os sites reportados em WebView real; pop-up/OAuth, biometria, Autofill e suporte do provedor são casos distintos. Não desativar certificado, isolamento ou limpeza para obter compatibilidade |
| Vídeo e áudio | `BrowserFullscreen`, captura de candidatos, integrações com o player e fila | Separar mídia exibida, detectada e reproduzível: não prometer codec, tamanho, duração ou qualidade sem evidência |
| Download Inteligente | `BrowserImageCapture`, galeria, política de detecção por origem, renovação e deduplicação existentes | Prévia de vídeo, filtros qualificados e agrupamento. Não expor URLs com autorização nem fazer sondagem invasiva por padrão |
| Leitura e biblioteca | `BrowserReader`, voz local, impressão/PDF por Android, tradução local quando disponível, biblioteca offline, importação de favoritos | EPUB, busca unificada e diagnóstico de tradução por idioma/provedor. Sem transmissão silenciosa de texto ou leitura de guias privadas |
| Ferramentas | ZXing já é dependência do app e o pareamento existente tem geração/leitura QR | Não confundir QR de página com QR de pareamento. Gerar no aparelho somente por ação explícita, sem renderizar por serviço externo |

## Restrições verificáveis

- O [WebViewClient do Android](https://developer.android.com/reference/android/webkit/WebViewClient)
  não chama `shouldOverrideUrlLoading` para todas as navegações (por exemplo,
  POST e iniciação pelo app). Uma proteção por origem deve documentar
  precisamente quais caminhos realmente cobre.
- `CookieManager.setAcceptCookie` vale para o contexto do gerenciador;
  [o ajuste de terceiros](https://developer.android.com/reference/android/webkit/CookieManager)
  recebe o WebView. Não simular cookie por domínio alternando a política de
  todo o perfil. Não compartilhar sessões normais, nomeadas e privadas.
- Extensões completas não entram por trocar o motor nesta rodada. Não
  confundir scripts locais isolados com suporte a WebExtensions. DNS,
  proxy e WebRTC só devem ganhar controles se houver API que os aplique
  efetivamente no escopo anunciado.
- A tradução local já existe, mas a disponibilidade depende dos idiomas e
  do serviço instalado. A correção dos cookies privados já passou no build
  #258 da PR #43; não equivale a teste no Galaxy A15.

## Validação inicial

Na base verificada, os 34 testes JS do navegador passaram. Cada recurso
novo precisa também de testes de política e integração para o ponto em
que é usado. Fluxos de WebView, tradução e permissões sem teste no aparelho
precisam ser identificados separadamente.

### Primeiro recorte das configurações

A PR #45 reorganizou Configurações na main. A PR de navegador mantém
essa estrutura aprovada, incluindo as seções do navegador e as outras
categorias. Dentro de Configurações → Navegador, a busca própria localiza
somente as opções desse grupo. A busca geral e os outros grupos continuam
disponíveis. O teste visual e de navegação Android continua separado do
teste da lista de rotas.

### QR da página atual

Menu do navegador → **QR code da página**. A ação só vale para uma
página HTTPS já carregada no perfil normal. Conferir o endereço completo
na tela antes de tocar em **Mostrar QR**: ele pode conter parâmetros
privados, e nada é copiado ou enviado automaticamente. O QR é gerado
localmente, sem rede ou cache, e é descartado ao sair do diálogo, trocar
de guia/perfil ou mudar de página. Links com credenciais explícitas não
são aceitos. O teste JVM confere o texto decodificado; a leitura pela
câmera de outro aparelho e a aparência no Galaxy A15 ainda precisam
de teste físico.

### Ler endereço de QR code

No menu de uma guia normal, **Ler endereço de QR code** abre a prévia do
aplicativo de câmera disponível, sem permissão própria de câmera. A leitura é
local, limitada e não registra o bitmap ou o texto. Só URLs HTTP(S) válidas
sem credenciais são aceitas. A origem é mostrada e **Abrir** exige um toque
explícito; cancelar ou trocar guia/perfil descarta o resultado. Códigos de
pareamento e outros protocolos não são tratados como endereços. A abertura
passa pelo fluxo normal de nova guia e pelas políticas HTTPS do perfil.

No Galaxy A15, ler QR com HTTP, HTTPS e endereço com porta; conferir a origem,
cancelar e confirmar separadamente; testar QR inválido, texto excessivo,
pareamento ReiVex, câmera sem app e troca de guia/perfil durante a câmera.

### Histórico da guia por toque longo

Na barra inferior, toque e segure Voltar ou Avançar para ver até 30 entradas
da direção escolhida na pilha da WebView daquela guia. Cada linha mostra só
título e origem, sem caminho ou consulta. Toque numa entrada para saltar pela
própria pilha da WebView; a lista não faz pedidos ao ser aberta e não grava
histórico. O menu oferece as mesmas ações se os botões estiverem ocultos ou
se o usuário precisar de uma alternativa acessível. Antes do salto, guia,
perfil, WebView, época, índice atual e URL/título da entrada são revalidados.
Uma navegação interna da WebView pode não passar pelo caminho de carregamento
explícito que aplica HTTPS prioritário; escolher a entrada não força uma nova
verificação nem reescreve sua URL.

No Galaxy A15, pressionar e segurar Voltar/Avançar, selecionar entradas no
início/meio/fim da pilha, usar os itens do menu, trocar de guia durante a
lista e conferir que toque curto e sessão privada continuam iguais.

### Busca unificada neste navegador

**Menu → Buscar neste navegador** reúne as guias normais abertas, os
favoritos, o histórico recente do navegador (até 40 itens) e títulos
e domínios das cópias offline deste perfil. Busca por título e endereço
sem parâmetros ou fragmentos nos resultados. Para pesquisar o texto
completo de um artigo salvo, use a busca própria da biblioteca offline.
Ao selecionar um item salvo, o app abre a cópia local pelo identificador,
sem reabrir o site. A busca não lê guias privadas nem arquivos de outros
perfis. Testar no Galaxy A15 o toque em cada origem e voltar da cópia
offline para a lista.

### Posição da barra de endereço

No menu do navegador normal, **Preferências → Posição da barra de
endereço** permite escolher parte superior ou inferior. A escolha é
salva por perfil; ausência de configuração mantém a barra no topo.
O WebView permanece no mesmo ponto da composição. Os campos do navegador
e o indicador de carregamento mudam de posição juntos; a barra de
navegação continua na parte inferior. Conferir no Galaxy A15 o teclado,
o campo de busca na página, o menu, a rotação e a manutenção da página
e do foco ao alternar posições. A sessão privada não usa essa opção.

### Guias fechadas recentemente

No navegador normal, o menu mantém **Reabrir guia fechada** para a
última e acrescenta **Guias fechadas recentemente** para escolher até
cinco páginas elegíveis. A lista fica na memória do perfil atual; não
é gravada nem acessível na sessão privada. Uma guia só sai da lista
quando a nova guia abre. O modo de visualização explícito desta guia
é preservado. Testar no A15 a escolha fora de ordem, o limite de guias
e a troca de perfil.

### Fechamento de guias em lote

No menu de uma guia normal, **Fechar outras guias** considera todas
as outras guias, mesmo ocultas por um filtro. **Fechar guias à direita**
só aparece quando a grade mostra a ordem completa, sem grupos
ou busca ativa, e considera a ordem exibida com as fixadas primeiro.
Guias fixadas e a guia de referência são preservadas. Fechar várias
ou atingir a guia ativa pede confirmação; uma mudança na seleção
invalida a confirmação. Não se aplica à sessão privada.

Em **Guias → Opções → Selecionar guias**, toque nos cartões ou caixas para
selecionar e desmarcar guias; **Selecionar todas** atua apenas sobre os itens
elegíveis visíveis no layout atual (grade, lista compacta ou árvore). Guias
fixadas aparecem desabilitadas. Busca e filtro removem da seleção itens que
saíram da tela. Fechar selecionadas sempre pede confirmação, revalida perfil,
contexto, IDs e fixação, e usa o histórico existente de guias fechadas.
Enquanto o modo está ativo, tocar no cartão seleciona; swipe, reordenação,
menu por guia e abertura de novas guias ficam desativados. Cancelar, sair da
tela ou trocar perfil limpa a seleção. O modo não existe na sessão privada.

No Galaxy A15, validar seleção/desmarcação individual e todas visíveis em
grade, lista e árvore; busca/filtro e seleção oculta; guia fixada; cancelar;
alterar o perfil ou fechar a tela; fechar conjunto incluindo a guia ativa,
confirmar reabertura/desfazer e testar a sessão privada.

### Contagem do filtro de rede

Na guia normal, **Pedidos bloqueados nesta página** mostra o total
observado no carregamento atual ao abrir o diagnóstico. O número conta
somente pedidos de recursos rejeitados pelo filtro no WebView principal:
não conta navegações, janelas auxiliares, elementos ocultados nem pedidos
que o Android não repassa a esse ponto. A contagem usa só um identificador
volátil e não arquiva URLs. O teste JVM verifica o descarte de eventos de
um carregamento cujo identificador já mudou. Conferir num aparelho com
uma página controlada, trocando de guia, recarregando e abrindo o privado.

### Exportar links detectados

Em **Downloads detectados → Exportar links**, selecione os endereços
e confirme TXT ou CSV no seletor do Android. A exportação considera
o filtro atual da lista, não baixa arquivos e não inclui cabeçalhos,
cookies ou credenciais. São excluídos links não HTTPS, com parâmetros,
fragmentos, autenticação observada ou segmentos de caminho conhecidos
por representar credenciais. Isso não certifica que um endereço seja
público: alguns serviços escondem identificadores no caminho. A prévia
mostra exatamente o que foi selecionado; se a guia, página ou perfil
mudar, a ação pendente não é reaproveitada. Verificar seletor e abertura
do resultado no Galaxy A15.

### Abrir links em segundo plano

No navegador normal, mantenha um link pressionado e escolha **Abrir
em segundo plano**. A guia atual fica selecionada, e a nova só cria
um WebView e carrega a página quando for selecionada. Cabeçalhos da
guia de origem não são copiados. O limite de guias do navegador
continua valendo. **Duplicar guia** permanece pendente: o app ainda
não identifica com confiança navegações públicas que podem ser
refeitas sem repetir formulários ou depender de login.

### Compatibilidade do WebView

**Compatibilidade do WebView** está no menu normal e no privado.
O diagnóstico local é somente leitura: mostra a versão do WebView,
a API do Android e o suporte ao isolamento e à limpeza de dados,
além de explicar as diferenças de cookies e HTTPS. Não lê sites,
endereços, histórico, permissões individuais ou sessões. Não é
um teste de que uma página específica funcionará. Conferir o
resultado no Galaxy A15 e em um WebView que não suporte perfis.

### Sessões nomeadas de guias normais

Abra Guias → três pontos → Sessões de guias. Salve um conjunto com um
nome, substitua após confirmação ou exclua sem fechar guias já abertas.
Há até oito conjuntos por perfil. O armazenamento usa as preferências
do perfil atual e segue sua exclusão; o modo privado não tem acesso.

Só são copiadas URLs HTTPS de páginas já carregadas que passam pelas
regras de restauração. Cabeçalhos externos ou de autenticação observados,
consultas, fragmentos, caminhos com marcadores conhecidos de sessão e
links de arquivo não são salvos. Não há cópia de cookies, estado do
WebView, formulários ou histórico. Um endereço aparentemente comum ainda
pode conter dados sensíveis no caminho; a tela avisa para não salvar
endereços confidenciais.

Restaurar é explícito e adiciona todo o conjunto como guias em segundo
plano sem recarregar as guias atuais. Se o conjunto completo ultrapassar o
limite de guias, a operação não adiciona nada. Restam no aparelho:
verificar menu, reinicialização, perfil alternativo e guias sem pedidos
de rede antes de serem selecionadas.

### Atualização manual e versões offline

Nas novas cópias locais compatíveis, abra a Biblioteca offline pelo
navegador normal, selecione **Atualizar página salva** e confirme a
abertura do endereço. O ReiVex abre uma guia normal no mesmo perfil.
Quando a página original carregar, use **Salvar nova versão offline**.
Se a cópia anterior for um artigo, entre em **Modo de leitura** e use
**Salvar nova versão do artigo**.

A ação de abrir não salva nem substitui nada. Uma atualização só é
associada à cópia original após carregar o mesmo endereço no perfil
esperado e salvar no mesmo formato. Se houver redirecionamento para
outro endereço ou erro de captura, não há substituição. **Ver versões
salvas** reabre as cópias sem internet. Todas contam no limite de espaço,
e as anteriores e suas anotações são mantidas.

Cópias antigas, importadas ou de URLs que não podem ser armazenadas
continuam disponíveis, mas não ganham uma origem de atualização a
partir do conteúdo do arquivo. Não há atualização automática em
segundo plano. No aparelho, validar atualização com e sem rede,
armazenamento cheio, perfil alternativo, versão de artigo e retorno
pelo menu de versões.

### Reordenar guias no navegador normal

Na grade completa, sem filtro, grupos ou guias fixadas, segure a alça
e solte sobre outra guia visível para mover a primeira à nova posição.
Em guias fora da área visível, use **Mover para cima** ou **Mover para
baixo** no menu. Essas ações também oferecem uma alternativa ao gesto.
O arraste não rola a grade sozinho e soltar em espaços vazios não confirma
a mudança. O gesto de fechar fica na prévia, separado da alça.

A ordem é salva no perfil normal. A guia ativa continua selecionada;
a mudança não cria instâncias novas de guias nem navega em outra página.
No Galaxy A15, conferir duas colunas, rolagem, cancelar o arraste,
fechar pela prévia, as ações do menu e restaurar a ordem ao reabrir.

### Atalho de site na tela inicial

No perfil padrão normal, páginas HTTPS elegíveis oferecem **Adicionar à
tela inicial**. O diálogo exibe o endereço completo antes de encaminhar
o pedido ao Android. O launcher decide se adiciona o atalho; aceitar o
pedido não prova que o ícone foi fixado. Requer Android 8.0 ou superior
e uma tela inicial que aceite atalhos.

O ícone usa a marca do ReiVex e o rótulo usa o host, sem copiar o título,
credenciais, formulários ou cookies. O endereço é validado de novo ao abrir.
Se o usuário estiver em um perfil nomeado ou modo privado, o ReiVex não
abre o endereço nem troca de perfil. Atalhos de links locais, de arquivo,
com consultas ou fragmentos, ou de rotas de credenciais conhecidas não
são oferecidos. Validar no Galaxy A15 com o launcher instalado, app aberto
e fechado, mudança de perfil e cancelamento do pedido.

### Criar um torrent v1 e um magnet localmente

Abra **Torrents → Criar → Escolher arquivo próprio**. Escolha um arquivo
com nome e tamanho conhecidos, confira a confirmação e deixe o ReiVex
ler o arquivo. Depois, escolha onde salvar o `.torrent` ou abra o menu
do Android para compartilhar o magnet. Nada é enviado automaticamente.

A criação usa um comprimento fixo de peça e memória limitada; muda de
estado somente depois de conferir o comprimento real da entrada. Não
altera o arquivo original nem usa rastreadores ou semeadura. Um cliente
BitTorrent que possua o arquivo ainda precisa disponibilizá-lo para
outras pessoas. A versão atual só cria torrents de arquivo único;
pastas, múltiplos arquivos e opção manual de trackers não estão nesta
entrega. Testes físicos: provedores com tamanho indisponível, cancelar
durante leitura longa, gerar e reimportar o metainfo, exportar via SAF e
compartilhar o magnet sem iniciar transferência.

### Exportar downloads selecionados em CSV

Abra **Downloads → três pontos → Exportar downloads em CSV**. A seleção
começa vazia e usa a lista exibida, respeitando os filtros correntes.
Confirme os registros e depois escolha o destino no seletor do Android.
O CSV inclui nome, estado e tamanho conhecido, limitado a 1.000 linhas
e 1 MiB. Se necessário, refine a busca antes de selecionar.

Não usa os segredos da fila nem inclui links nos registros atuais:
a origem e a autorização desses links não estão registradas com
precisão suficiente para exportá-los. Não grava diretórios do aparelho
e neutraliza valores que poderiam ser interpretados como fórmulas pela
planilha. Testar no Galaxy A15 a seleção com filtros, cancelar o
seletor, importar o CSV em uma planilha e escolher o destino.

### Pesquisar texto selecionado em outra guia

No navegador normal, a barra flutuante de seleção de texto oferece
**Pesquisar em outra guia**. A prévia mostra o trecho e o provedor
antes do envio. Cancelar, sair da página ou mudar de perfil não pesquisa.
O texto é enviado como consulta, mesmo quando se parece com uma URL.

A extração limita o tamanho e não busca valores de formulários,
conteúdo editável/oculto ou documentos em quadros. O texto selecionado
fica na memória até confirmação ou descarte, e não fica disponível no
modo privado. A consulta confirmada abre uma guia sem copiar cabeçalhos.
No Galaxy A15, conferir o menu flutuante do WebView em seleção real,
a disponibilidade junto de Copiar e o cancelamento.

### Rolagem automática com velocidade ajustável

Nas páginas que podem rolar no perfil normal padrão, abra o menu do
navegador, escolha **Rolagem automática**, ajuste a velocidade e inicie.
Use **Parar rolagem** ou toque na própria página para voltar ao controle
manual. A rolagem termina ao chegar ao fim, navegar, trocar de guia,
entrar em tela cheia ou sair do navegador. Não começa novamente sozinha.

O movimento usa a rolagem da própria tela do WebView, sem script nem
tarefa de fundo. Áreas internas do site com rolagem própria não são alvos.
No Galaxy A15, conferir velocidade lenta/rápida, toque durante o movimento
e parada ao alternar app, guia ou vídeo em tela cheia.

### Escurecer conteúdo de sites compatíveis

Em **Visualização de sites → Escurecer sites compatíveis**, o perfil
normal pode permitir o escurecimento algorítmico da página. O padrão
mantém o comportamento original. A opção depende do provedor WebView
e do tema nativo escuro; não muda os menus. Sites com tema próprio
ou que recusam essa opção podem continuar como estão. Se a página
aberta não mudar, atualize-a.

Não usa CSS/JavaScript injetado, não oferece intensidade e não aplica a
opção à sessão privada. No Galaxy A15, comparar uma página clara sem
tema próprio, outra com tema próprio, a sessão privada e a troca de
perfil. A referência oficial está em [AndroidX WebSettingsCompat](https://developer.android.com/reference/androidx/webkit/WebSettingsCompat).

### Personalizar a barra inferior

No navegador normal, abra o menu e escolha **Personalizar barra inferior**.
Você pode ocultar e reorganizar as ações opcionais e restaurar o padrão.
**Voltar** permanece na barra; ações ocultas ficam no menu, incluindo
Guias e a ação que alterna entre Atualizar, Parar e Downloads.
A ordem fica no perfil atual. A barra privada permanece com a organização
original. No Galaxy A15, verificar a ordem e a acessibilidade em janela
estreita e após reabrir ou trocar de perfil.

### Ajustar o nome de um novo download com uma regra literal

Ao preparar um download novo, abra **Opções do download → Ajustar
nome com uma regra**. Escolha prefixo, sufixo antes da extensão ou
troca de texto e confira a prévia. **Usar este nome** preenche o
campo; não inicia o download. O destino ainda passa pela verificação
de nomes e colisões do gerenciador.

A regra vale para a criação em revisão, não muda downloads antigos,
não oferece expressão regular e não fica rodando em segundo plano.
A extensão permanece, incluindo extensões compostas como `.tar.gz`.
Testar no A15 aplicar/cancelar, conflito de nomes e atualização do nome
enquanto o servidor responde.

### Visualização em árvore das guias

Em **Guias → Opções → Visualização em árvore**, links abertos
explicitamente pelo menu de uma página aparecem abaixo da guia de origem,
inclusive quando abertos em segundo plano. A árvore normal não usa o
histórico, não lê referrers e não sobrevive ao encerramento do navegador.
Quando a origem é fechada, a guia derivada continua aberta. A grade ainda
é o padrão; buscas, filtros, guias fixadas, grupos e o modo privado mantêm
sua apresentação anterior. A árvore não altera a ordem de fundo.

No Galaxy A15, abrir dois links pelo menu, conferir as duas relações,
fechar a origem e testar seleção, busca, fixação e retorno à grade.

### Lista compacta de guias

Em **Guias → Opções → Visualização compacta**, a visão normal passa a uma
lista de linhas com título, domínio, favicon quando disponível e as mesmas
ações de seleção, fechar, fixar e agrupar. A lista não cria novas prévias; a
grade original continua sendo o padrão. A escolha é salva no perfil normal
ativo. A árvore continua independente e mantém seus controles; busca, filtros,
fixadas e grupos conservam os comportamentos já existentes. A visão privada
continua com um único cartão neutro e não lê nem grava essa preferência.

No Galaxy A15, alternar grade/lista, reiniciar e trocar perfis, procurar e
filtrar guias, fechar por botão e deslize, fixar/desafixar, mover entre grupos,
reordenar quando disponível e confirmar que as prévias e dados privados não
aparecem na lista compacta.

### Pastas locais favoritas

Em **Arquivos → Pastas e arquivos**, toque na estrela e salve a pasta
selecionada pelo Android. O atalho só abre pastas locais já autorizadas,
sem pedir uma nova permissão nem alterar a pasta padrão de downloads.
Uma pasta indisponível permanece na lista até ser removida pelo usuário.
Salvar subpastas visitadas apenas pela navegação interna ou pastas
remotas não faz parte desta versão.

No Galaxy A15, conferir reabertura, cancelamento, mudança do nome mostrado
pelo provedor e revogação da permissão antes de abrir.

### Informações técnicas de áudio e vídeo

Em **Ferramentas → Informações da mídia**, escolha um arquivo local no
seletor do Android. A consulta mostra o tipo e duração quando detectados,
e os dados disponíveis de cada faixa de áudio/vídeo, como resolução,
canais, taxa de amostragem e bitrate. Não edita o arquivo, não salva a
seleção e não usa rede. Provedores remotos, contêineres que o Android
não consegue interpretar e campos ausentes não são simulados.

No Galaxy A15, conferir MP4 com áudio, um arquivo somente áudio, um
formato não suportado, permissão negada e cancelamento. O diálogo do
player continua independente.

### Duplicar guia normal

Em **Menu do navegador → Duplicar guia**, confirme a abertura em
uma nova guia do mesmo perfil. Isso abre apenas um endereço HTTPS
aceito ou a tela inicial vazia. A guia original fica aberta, e o
modo de visualização é mantido. Não copia histórico da guia,
formulários ou cabeçalhos. A nova guia usa somente a sessão já
existente no próprio perfil; não recebe autorização extra.

Podem ser recusados endereços com parâmetros, fragmentos, sinais de
credenciais ou com carregamento ainda em curso. No Galaxy A15,
conferir a confirmação, o cancelamento, a guia original e o modo privado.

### Destacar texto de um artigo salvo

Ao abrir um artigo salvo pela biblioteca offline, escolha **Destaques**.
Toque e segure no texto, selecione o trecho e use **Destacar seleção**.
Para remover, selecione exatamente o trecho destacado. A seleção vale
apenas para o texto extraído apresentado nessa tela; a cópia HTML
original não é alterada. O limite é 24 destaques de até 400 caracteres.
Artigos longos mostram apenas o início na tela de destaque.

Os destaques ficam no perfil e na versão do artigo que os recebeu.
Não são copiados automaticamente para revisões. Para exportá-los no ZIP,
marque **Incluir destaques de artigos** ao confirmar a exportação.
Na importação, só reaparecem se corresponderem à cópia salva. Uma seleção
sobreposta ou incompatível não desloca destaques já salvos.
No Galaxy A15, testar toque longo, seleção com os marcadores, remoção,
rotação e leitura depois de reabrir a biblioteca.

### Revisar downloads grandes e antigos

Em **Arquivos → Downloads grandes e antigos**, escolha um limite de
tamanho ou de idade. A lista classifica registros concluídos do ReiVex e
verifica a leitura de até 200 resultados por consulta. Não percorre
pastas nem apaga arquivos. Use **Atualizar** para consultar os dados
novamente. A idade usa a data gravada na conclusão do download, sem
estimar a data dos registros anteriores à mudança. O tamanho mostrado
é o salvo pelo ReiVex quando disponível.

No Galaxy A15, conferir as duas categorias, arquivos ausentes e
permissão revogada. Uma instalação existente não perde registros.

### Prioridade por arquivo de torrent

Na revisão de um arquivo `.torrent`, deixe selecionados os arquivos
que deseja obter e alterne **Prioridade: normal** para **Prioridade:
alta** nos arquivos desejados. Desmarcar volta a excluir esse item da
lista de saída; partes compartilhadas ainda podem ser necessárias.
A prioridade é gravada com a seleção e aplicada pelo motor antes de
retomar a transferência, sem mudar a preferência de download sequencial.

O ajuste é feito antes de iniciar um `.torrent` com lista conhecida,
não durante um torrent ativo nem na entrada de magnet sem lista.
No Galaxy A15, conferir seleção, reinício e arquivos exportados.

### Alternar guias deslizando

No menu do navegador normal, escolha **Ativar deslize entre guias**.
Com duas ou mais guias, uma faixa acima dos botões inferiores permite
deslizar para a guia vizinha, sem circular entre as pontas ou alterar a
ordem. A faixa fica separada da página, da barra de endereço e dos
botões. Não aparece no modo privado ou durante edição do endereço.
Os leitores de tela têm ações para avançar ou voltar uma guia.

O padrão continua desligado. No Galaxy A15, testar movimentos verticais
ou curtos, toque no endereço, teclado, ordem reordenada e navegação pelo
leitor de tela.

### Pares conectados de um torrent

Em um torrent ativo, abra **Pares conectados**. O painel mostra,
quando disponíveis, cliente, progresso e taxas de envio/recebimento.
Consulta somente o motor em execução, no máximo uma vez a cada três
segundos enquanto o painel está aberto em primeiro plano. Exibe até
100 linhas e indica quantas ficaram de fora. Não registra endereços,
identificadores de pares nem dados dessa tela, e não procura novos pares.

No Galaxy A15, conferir abertura sem pares, atualização durante um
download/semeadura e descarte ao fechar ou sair do aplicativo.

### Subpastas da biblioteca offline

Em uma página salva, escolha **Editar coleção, pasta, tags e nota**.
Use `Estudos / Android` no campo Pasta para organizar a página nesses
níveis, ou deixe vazio para usar a raiz da coleção. Selecione uma
coleção para navegar por suas pastas; a busca inclui os nomes delas.
Nomes antigos de coleções, mesmo quando contêm barras, continuam
sendo um único nome. Uma pasta aparece quando tem páginas nela.

A exportação preserva subpastas em ZIP versão 2. A exportação sem
subpastas mantém versão 1. O ReiVex aceita as duas; versões antigas
do app não abrem um ZIP versão 2. Testar navegação, mover à raiz e
exportar/importar no Galaxy A15.

### Ir ao início ou fim da página

No menu de uma página carregada do navegador normal, use **Ir ao
início da página** ou **Ir ao fim da página**. O comando para a
rolagem automática e atua na página principal, sem JavaScript ou
novas requisições próprias. Em páginas de rolagem infinita, o fim
é o do conteúdo disponível naquele momento. Áreas internas do site
com rolagem própria não são alteradas.

No Galaxy A15, testar zoom, páginas longas, páginas sem rolagem e
a transição entre rolagem automática e esses atalhos.

### Detalhes das partes e conexões

No menu de um download em andamento, pausado ou na fila, abra
**Partes e conexões**. O limite configurado não é a contagem de
conexões TCP. A tela mostra respostas HTTP de faixa validadas que
passaram a ser observadas após sua abertura. Sem uma amostra, aparece
“sem medição”. O mapa gravado só é mostrado para checkpoints
progressivos associados à geração atual da tarefa; filas antigas ou
outros tipos de download podem não ter um mapa.

A tela não abre novas conexões nem relê arquivos. Ao sair, a observação
ao vivo é descartada. No Galaxy A15, verificar um download segmentado,
um direto, pausar/retomar e recomeçar a tarefa.

### Regras de pasta para novos downloads

Em **Configurações → Pasta padrão → Regras de pasta**, monte uma lista
de regras com domínio exato, extensão e/ou tamanho confirmado. A
primeira regra cujos critérios combinarem sugere uma pasta local
já autorizada no formulário. Mostra o destino antes de enviar.
Uma pasta escolhida manualmente, inclusive o destino padrão do
aplicativo, prevalece. Downloads existentes não são movidos.

Tamanho estimado não é usado; a regra se baseia no nome e link no
momento de enviar pelo formulário. Não se aplica a fluxos que não
usam esse formulário. Se a autorização da pasta sugerida acabar
antes do envio, confira o novo destino e confirme novamente.
No Galaxy A15, testar autorização revogada, precedência e mudança
de nome após o servidor responder.

### Som e vibração por resultado de download

Em **Configurações → Notificações**, abra os ajustes do Android para
downloads concluídos. Para configurar falhas separadamente, ative
**Separar notificações de falha**; esse canal começa sem som nem
vibração e só é usado para novas falhas registradas durante uma
transferência. Falhas imediatas não dependem de a notificação de
progresso aparecer primeiro. Cada ocorrência é tratada uma vez pela
sessão que a registrou: abrir o aplicativo ou liberar avisos depois
não recria alertas de falhas antigas. O padrão de conclusão não muda.
Avisos silenciados na configuração existente, permissões e Não
Perturbe continuam valendo. Em versões em que não for possível saber
se o silêncio foi escolhido pelo usuário, vale a configuração mais
restritiva. A tela explica quando o canal separado não pode ser usado
devido ao silenciamento de avisos, à permissão do aplicativo ou à
restrição do canal Downloads. No Android 8 e 9, o nível baixo do canal
Downloads restringe a separação por padrão. A tela não altera a
importância do canal nem envia notificação de teste.

Ajustes de som e vibração são feitos pelo usuário no
[canal do Android](https://developer.android.com/develop/ui/compose/notifications/channels).
No Galaxy A15, verificar som/vibração diferentes por resultado,
falhas antigas, silêncio do canal anterior, Não Perturbe e acesso
ao menu de permissões.

### PDF e EPUB no Download Inteligente

Os links diretos com extensão mantêm o comportamento anterior. Um link visível
sem extensão pode entrar na revisão se o site declarar o tipo PDF ou EPUB no
atributo `type`, dentro das regras já aplicadas à detecção automática ou à
varredura manual. Essa declaração não comprova o conteúdo: não tem a mesma
precedência de uma resposta HTTP observada e não supera o bloqueio de páginas
intermediárias. EPUB observado numa resposta elegível usa o fluxo existente de
arquivos, junto com PDF e ZIP. A captura não faz requisições extras, não muda a
sessão privada e não confirma downloads automaticamente.

### Salvar guias offline em lote

Em **Guias → Salvar guias offline**, o modo normal permite revisar e selecionar
até três guias do perfil atual que já carregaram endereços HTTPS compatíveis.
Após confirmação, o ReiVex reabre os endereços visivelmente, um por vez, numa
WebView temporária; não captura o estado das guias inativas nem salva as guias
temporárias na sessão. As guias originais permanecem na lista. Os cookies do
perfil podem ser usados no carregamento; não é uma navegação anônima.

A captura não executa JavaScript, aceita apenas a página confirmada e não
inclui endereços com parâmetros, fragmentos, credenciais ou cabeçalhos
privados conhecidos. A página precisa iniciar, confirmar e terminar no mesmo
endereço. Redirecionamento, troca de perfil, saída da tela ou cancelamento
interrompem o lote. A cota offline existente vale para cada cópia; o resultado
separa páginas salvas, ignoradas, com falha e limitadas pela cota. Uma cópia
confirmada antes do cancelamento é preservada. Páginas dinâmicas podem ficar
incompletas; validar seleção, captura e cancelamento no Galaxy A15.

### Pacotes no Download Inteligente

Em **downloads detectados → Adicionar pacote**, a lista inclui todos os
candidatos elegíveis que a detecção manteve para a página do perfil normal.
O usuário pode selecionar todos ou desmarcar itens individualmente; não há
limite artificial de quantidade ou soma de bytes do pacote. A tela informa a
soma dos tamanhos conhecidos sem overflow e quantos continuam desconhecidos,
sem fazer HEAD/probe. O shelf da detecção ainda mantém no máximo 96 opções;
ao atingir esse número, a tela avisa que outros candidatos podem não estar
visíveis. Não aumenta a captura/extrator DOM para contornar esse limite. A
carga manual de páginas adicionais ainda não está implementada; a descoberta
ampla permanece limitada a essa fronteira e exige próxima iteração de UI e
varredura DOM paginada sob gesto, sem nova requisição de rede nem ponte exposta.

O grupo é criado retido enquanto os itens são inseridos. **Adicionar à fila**
mantém a fila retida; **Baixar agora** libera somente o grupo do pacote e
chama a agenda uma vez. A fila global ainda decide simultaneidade, prioridades,
requisitos de rede e horários configurados; início imediato não é garantido.
Não há consultas de rede para estimar tamanhos.

A confirmação revalida página, guia, perfil e contexto; links indisponíveis e
com credenciais observadas são ignorados. O pacote não copia cabeçalhos de
autenticação ou Referer; as transferências usam o isolamento de cookies por
perfil e endereço já aplicado pelo motor. Duplicados são preservados e
contados à parte. Se a operação for interrompida, os itens já gravados
continuam retidos; só a fila vazia criada pela própria operação é removida.
Validar seleção de centenas de candidatos, selecionar/desmarcar todos,
bytes desconhecidos e soma sem overflow, URLs duplicadas versus query tokens
distintos, retenção em **Adicionar à fila**, liberação e uma chamada de agenda
somente em **Baixar agora**, integridade/duplicados SQLite, limites e filtros
globais da fila. Confirmar cancelamento/troca de perfil com resultado parcial
honesto e que somente fila vazia própria seja removida. Validar o diálogo e a
liberação da fila no Galaxy A15.

### Peças verificadas de um torrent

Em um torrent ativo, **Peças verificadas** apresenta a contagem local do
motor e até 48 barras por faixa. O painel não mede disponibilidade nos pares
nem estima peças a partir dos bytes. Zero medido é diferente de indisponível.
O gráfico não lê acima de 65.536 peças: nesse caso mostra um aviso.

A amostra usa o status do handle existente, no máximo a cada três segundos
com o diálogo em primeiro plano. A contagem de uma cópia da bitfield ocorre
fora da rotina de transferência; objetos nativos temporários são liberados.
Não abre conexões novas nem inicia verificação de arquivos. O estado nativo
em modo seed que pode marcar peças antes da verificação é excluído. A
legibilidade e o ciclo do painel no Galaxy A15 ainda precisam ser verificados.

### Encontrar cópias nos downloads registrados

Em **Arquivos → Revisar downloads → Duplicados → Buscar duplicados**, o
ReiVex compara downloads concluídos já registrados. Não percorre pastas,
não abre provedores remotos e não remove ou altera arquivos. Por tentativa,
examina até 120 registros e 512 MiB; verifica tempo e cancelamento entre
leituras e solicita ao Android o cancelamento de acessos após 15 segundos.

Arquivos de tamanho igual são comparados por SHA-256, com verificação dos
metadados do arquivo aberto antes e depois e nova checagem dos resultados.
A leitura depende das permissões do Android e da disponibilidade dos
arquivos; registros do mesmo arquivo não contam como cópias. O resultado
distingue alterações/indisponibilidade, registros do mesmo arquivo e
limites atingidos. Não é uma afirmação sobre arquivos fora da amostra.
Validar com arquivos locais e cancelamento no Galaxy A15.

### Refinamento da busca local do navegador

O menu **Buscar neste navegador** já pesquisava dados locais. Agora separa
resultados por guias abertas, favoritos, histórico recente e páginas offline,
remove duplicados dentro da mesma categoria e apresenta até 40 resultados.
Os dados de armazenamento são lidos por consulta aberta, não a cada tecla.
A busca offline usa títulos e endereços armazenados, não o corpo das páginas.

A ação revalida a sessão e o resultado antes de abrir: guia existente,
navegação no próprio navegador ou cópia offline pelo ID. Nenhuma consulta
é enviada à internet; abrir um link normal ainda pode carregar o site.
A sessão privada continua fora da busca. Conferir teclado, troca de perfil
e abertura das quatro categorias no Galaxy A15.

### Foco na página

No menu do navegador normal, **Foco na página** oculta a barra do endereço
e a navegação do ReiVex em páginas HTTPS já carregadas, sem remontar a WebView.
Em HTTP, a barra permanece visível para não esconder o aviso de conexão. As barras do Android
permanecem visíveis. **Sair do foco** ou Voltar restaura os controles;
uma navegação, erro, troca de guia/perfil ou vídeo em tela cheia também
encerra o foco. Não grava preferência nem muda permissões, segurança
ou navegação privada. Validar rolagem, teclado e acessibilidade no A15.

### Regras salvas de nome

Em **Downloads → Pasta padrão → Regras de nome**, é possível ordenar regras
de prefixo, sufixo ou substituição literal. A primeira correspondente ao domínio
exato, à extensão ou a ambos sugere um nome na revisão individual de um novo
download HTTP(S). A sugestão precisa ser aceita; manter o nome atual ou
editá-lo manualmente tem prioridade. Não muda nome de arquivos existentes
nem baixa algo adicional. O motor ainda resolve colisões de nomes.

A regra não se aplica a importações em lote, edição de tarefas e manifestos
conhecidos. Ela guarda apenas os critérios de domínio/extensão e a operação,
não URLs completas nem credenciais. A regra avulsa continua disponível.

### Exportar legenda de um MKV local

Em **Ferramentas → Informações da mídia → Exportar legenda de MKV**, escolha
um documento local e uma faixa `S_TEXT/UTF8`. O ReiVex prepara um SRT novo
com os tempos explícitos dos blocos, sem estimar o fim de uma fala. Escolha o
destino no Android. O vídeo original não é alterado, não há acesso remoto e
nenhum arquivo existente com conteúdo é sobrescrito.

A exportação não abrange ASS, faixas de imagem, MP4 ou blocos de texto com
duração ausente, camadas de codificação ou marcação incompatível. O vídeo
pode ter até 2 GiB e a saída até 4 MiB; também há limites de tempo e blocos.
O Android pode recusar documentos indisponíveis ou que não sejam arquivos
locais regulares. Validar o seletor e a abertura do SRT no Galaxy A15.

Referências: [Matroska: mapeamentos de codecs](https://www.matroska.org/technical/codec_specs.html),
[RFC 9559](https://www.rfc-editor.org/rfc/rfc9559.html) e
[Android Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files).

### Cookies de terceiros por perfil normal

No menu do navegador normal, **Bloquear cookies de terceiros** controla a
política do perfil atual. A opção se aplica à guia e às WebViews seguintes,
inclusive pop-ups e reaberturas para captura offline. O padrão preserva o
comportamento anterior. A opção não apaga cookies já guardados, não
desativa cookies próprios dos sites e não muda a sessão privada.

A API do [CookieManager do Android](https://developer.android.com/reference/android/webkit/CookieManager)
define a política por WebView. Validar no Galaxy A15 com dois perfis
normais, login incorporado e sessão privada.

O seletor não oferece entradas HTTP diretas quando HTTPS prioritário estiver ativo.
O histórico continua sob controle do WebView; redirecionamentos da navegação
histórica não equivalem a uma nova navegação pela barra de endereço.


### Salvar página inteira em PNG

No menu de uma guia normal visível, selecione **Salvar página inteira em
PNG** e escolha um arquivo novo pelo seletor do Android. Requer Android 8.0+
e um provedor que permita confirmar que o documento está vazio. A ação
não captura o modo privado, janela protegida, teclado, barras e menus. Não
usa rede própria nem altera a impressão/PDF. A posição original é restaurada
quando a mesma página permanece ativa.

O app une fatias verticais e compara uma faixa de sobreposição. Se a página,
a geometria, a posição ou uma emenda mudar, cancela em vez de publicar uma
imagem cortada. A verificação não detecta toda animação ou carregamento
tardio. Páginas que excederem o limite de memória, fatias ou tempo também
são recusadas. Se o provedor impedir remover uma gravação incompleta, o
aplicativo informa que pode ter ficado um arquivo incompleto.

No Galaxy A15, usar uma página própria com bandas de cores e rodapé.
Verificar início, fim, última fatia parcial e restauração da rolagem.
Testar cancelamento no seletor, troca de guia/perfil, rotação, saída do app,
página que cresce, modo privado, destino que não permita escrita e o PDF
existente. Estes passos ainda não foram testados no aparelho.

### Tela dividida de páginas HTTPS

Pelo menu do navegador normal, abra **Tela dividida** e confirme um
endereço HTTPS. A guia principal continua no lugar. O painel secundário
tem endereço, rolagem, Voltar, Avançar e atualizar próprios. A disposição
é empilhada em telas mais estreitas e lado a lado a partir de 700 dp.
Fechar o painel preserva a guia principal. O painel não é salvo como guia
ao mudar de sessão e não tem acesso à sessão privada.

O painel secundário só abre páginas HTTPS com navegação principal GET.
Pop-ups, downloads, permissões, preenchimento de senhas, tela cheia e
envio de arquivos continuam na guia principal. Perfis nomeados exigem
isolamento que o WebView consiga verificar. Os controles por site aptos
a restringir o WebView também são aplicados ao painel secundário.

### Senha do cofre em formulários compatíveis

No navegador normal, abra um endereço HTTPS pelo navegador ou
recarregue a página e use **Preencher senha do cofre**. Confirme a origem
exibida e autentique-se pelo Android. Requer Android 11 ou posterior,
bloqueio de tela seguro e um WebView com suporte ao recurso de
[execução em mundo isolado](https://developer.android.com/reference/androidx/webkit/JavaScriptReplyProxy#executeJavaScript(java.lang.String,androidx.webkit.WebViewOutcomeReceiver)).
Não há fallback em JavaScript da página, nem preenchimento no modo
privado ou no segundo painel.

Só são preenchidos dois campos visíveis e vazios, pertencentes ao mesmo
formulário POST no documento principal e com destino HTTPS para a
mesma origem, incluindo a porta. Troca de guia, perfil, página, formulário
ou ação cancela. Não usa a área de transferência, não dispara eventos
de digitação e não envia o formulário. Formulários gerenciados por
frameworks que exijam eventos de input ou login por iframe podem não
funcionar; o cofre manual continua disponível.

### Controles deste site

O menu de uma página HTTPS normal oferece **Controles deste site**,
juntando preferências de visualização com JavaScript, carregamento
automático de imagens e cookies de terceiros. As regras se limitam à
origem exata e ao perfil atual; um bloqueio de cookies por perfil tem
precedência. Não existe bloqueio de todos os cookies de primeira parte
por domínio neste recurso.

Os bloqueios são avaliados antes de carregamentos iniciados pelo app.
Uma restrição aplicada a uma WebView não é relaxada nela durante
navegação, redirecionamento ou recarga: depois de limpar uma regra,
use **Abrir em nova guia** para recuperar o padrão. A API do WebView
não intercepta antecipadamente todo POST, subframe ou navegação interna;
os callbacks tardios não são garantia retroativa. Recursos já desenhados
podem permanecer visíveis. Nenhuma regra é aplicada ao modo privado.

### Verificação física das três frentes restante

No Galaxy A15, confira os dois painéis e seu histórico, rotação e retomar;
troque de guia e perfil durante navegação. Em páginas de teste próprias,
confira autenticação Android, reprodução das duas rotas de formulário
compatível/não compatível, troca de origem durante autenticação, e
recarregamento com JavaScript ou imagens desativados. Teste um provedor
de WebView sem a API de mundo isolado para confirmar a ausência da ação.
Não use credenciais reais nesse ensaio. Nenhum resultado físico é
inferido da compilação ou dos testes de política.
