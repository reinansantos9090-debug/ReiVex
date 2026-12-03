# ReiVex: foco em downloads

O ReiVex abre na Central de downloads. As abas são **Downloads, Navegador,
Fila, Arquivos e Mais**. Importação, Integridade e Checar link abrem telas
próprias em Ferramentas, não em Configurações.

Projetos, GitHub e atualização de repositórios não aparecem nem no painel,
nem em Configurações. As tabelas, preferências e o código anteriores não
foram apagados; a edição focada em downloads também não consulta antigos
monitores no segundo plano. A limpeza de atividades nesse fluxo afeta
somente downloads e navegador.

## Comparação de produto

- [ADM](https://play.google.com/store/apps/details?id=com.dv.adm): o próprio
  desenvolvedor descreve download com partes, Wi-Fi e agendamento. O ReiVex
  reaproveita as opções equivalentes que já tinha, sem rodar dois motores.
- [1DM](https://play.google.com/store/apps/details?id=idm.internet.download.manager):
  categorização, importação em lote, navegador e gerenciamento de falhas são
  os recursos úteis para orientar este recorte. Não se assume paridade em
  velocidade, captura de qualquer site ou protocolos não implementados.
- **Avanços deste recorte:** lote por colagem ou arquivo de texto com revisão
  antes de enfileirar; área de arquivos concluídos e seus controles; central
  de transferências com estado real. O aplicativo não lê a área de
  transferência em segundo plano e não inicia novos downloads sem ação.
- **Já existentes:** paralelismo e segmentação quando HTTP permite, retomada,
  somente Wi-Fi, prioridade, agendamento, retentativas e limites de taxa.
  Não se adicionou torrent, varredura de sites em massa nem importação
  em segundo plano para imitar concorrentes. Cada um exige escopo e testes próprios.

## Repositórios abertos consultados

- [AB Download Manager](https://github.com/amir1376/ab-download-manager):
  navegação estruturada em torno de transferências e filas.
- [aria2](https://aria2.github.io/manual/en/html/README.html): comparação
  explícita da soma de verificação. O ReiVex oferece uma tela local para
  conferir arquivos que já existem, sem instalar outro motor.
- [Download Navi](https://github.com/TachibanaGeneralLaboratories/download-navi):
  downloads divididos e regras orientadas ao dispositivo. Em vez de duplicar
  segmentação e Wi-Fi, o ReiVex expõe a checagem de suporte a intervalo no servidor.
- [Seal](https://github.com/JunkFood02/Seal): menus focados em operações de
  download e ferramentas do usuário. Não se reutilizam código, motores ou
  componentes visuais desses projetos.

Checar link só faz consulta quando tocado, sem cookie do navegador; resultado
parcial ou erro não equivale a suporte a retomada. Integridade lê apenas
o arquivo escolhido, localmente, sem modificar a saída.

## Validação de interface e de rede

O processo automático não executa testes em emulador.
As transições adotam zoom central e fade inspirados na [navegação do CloudStream](https://github.com/recloudstream/cloudstream/blob/e8331f5d067547868a2aa6af966ba39c0918b2f3/app/src/main/java/com/lagradost/cloudstream3/MainActivity.kt#L751-L806). A implementação do ReiVex mantém o fundo AMOLED, respeita a escala de animação do Android e não muda os fluxos das telas.

Os testes de **Checar link** usam HTTP local com respostas controladas para
verificar que a consulta não manda credenciais, não segue redirecionamentos e
não presume retomada quando o servidor ignora o intervalo. Isso não mede
desempenho em redes reais nem substitui a validação no Galaxy A15.

## Cartões, configurações e agendamentos

- [Cartão de fila do Download Navi](https://github.com/TachibanaGeneralLaboratories/download-navi/blob/master/app/src/main/res/layout/item_download_list_queue.xml)
  e [item do AB Download Manager para Android](https://github.com/amir1376/ab-download-manager/blob/master/android/app/src/main/kotlin/com/abdownloadmanager/android/pages/home/RenderDownloadItem.kt):
  o ReiVex usa cartões Compose próprios, com ícones por tipo, status, progresso
  quando aplicável, ação principal e menu. Não carrega miniaturas externas.
- [Categorias do Download Navi](https://github.com/TachibanaGeneralLaboratories/download-navi/blob/master/app/src/main/java/com/tachibana/downloader/ui/settings/SettingsFragment.java)
  e [preferências de rede do Seal](https://github.com/JunkFood02/Seal/blob/main/app/src/main/java/com/junkfood/seal/ui/page/settings/network/NetworkPreferences.kt):
  agrupamos opções existentes por tarefa em telas distintas, mantendo os
  mesmos valores, armazenamento e controles. Nenhum código ou asset foi copiado.
- **Agendados** tem tela própria e mostra, por horário, os downloads com
  início futuro definido pelo usuário. Não mistura retentativas automáticas
  com agendamentos e não muda as condições de rede ou a lógica de execução.
  O horário pode ser alterado no menu do item em Downloads.

### Download inteligente (links copiados)

Abra **Mais → Configurações → Download inteligente**. A detecção é opcional,
filtra arquivos conhecidos por padrão e permite incluir links sem extensão
ou ignorar extensões específicas. O filtro local preserva a assinatura da
URL e não envia requisições. O botão **Revisar download** usa o mesmo
editor e a mesma fila do gerenciador. A fila só muda após confirmar.

- **Android 7–9:** com **Notificações e atalho** habilitado, um serviço em
  primeiro plano com aviso visível detecta links copiados em outros apps e
  oferece a revisão. Não reinicia após ser encerrado até o próximo uso.
- **Android 10+:** conforme a [regra oficial da área de transferência](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data),
  não há leitura silenciosa fora de foco, nem com serviço em primeiro plano.
  Volte ao Início ou toque no atalho opcional da notificação para conferir a
  cópia. Também dá para usar **Compartilhar → ReiVex** direto de outro app.
- Com notificações permitidas há um aviso separado para um link detectado.
  Nenhum deles exibe a URL nem seu token na tela de bloqueio.

Dados sensíveis sinalizados pelo Android, itens não textuais, múltiplos itens,
texto misturado e URLs com campos de usuário/senha não geram sugestão.
O texto copiado não é registrado nem salvo nas preferências. Quando há
aviso para revisar, a URL fica somente no destino do aviso até a ação do
usuário, sem expor o conteúdo no título ou texto da notificação.

A [referência de comportamento do 1DM](https://www.apps2sd.info/idmp/faq?id=4)
distingue o Download Inteligente (área de transferência) da captura do
navegador e da segmentação da transferência. Nenhum código do 1DM está
nesta implementação, e a captura existente do navegador não é alterada.

Para validar no Android 16, copie um ZIP controlado em outro app; confirme
que não há detecção fora do ReiVex, depois toque no atalho e confirme que
o editor abre sem criar uma transferência sozinho. Teste recusar a
permissão de notificações, ignorar a sugestão e a rota de compartilhamento.
Em Android 7–9, valide uma cópia fora do app com o serviço ligado e desligado.


### Tempo de validação no GitHub Actions

Na PR do ReiVex, o job de APK arm64 ainda executa a suíte JVM, os testes
da captura do navegador e a verificação de identidade/assinatura do APK.
Não há job de emulador, automático ou manual.

O APK arm64 da PR é a variante release compacta com assinatura temporária.
A PR não compila mais um segundo APK arm64 de depuração. O APK de depuração
continua sendo produzido como alternativa em builds sem chave fora de PRs.
Tempo de parede e minutos somados dos jobs são métricas diferentes: para
comparar com um build anterior, use do início ao fim da execução completa,
sem confundir o efeito do cache com o tempo da fila do GitHub.

#### Detecção dentro do navegador

O botão de download do navegador reúne os arquivos identificados na página.
Além de vídeos e playlists já suportados, exibe downloads declarados pela
página, anexos de respostas HTTP e áudio reconhecido, mesmo se o endereço
não tiver extensão ou o vídeo não anunciar a resolução. Não inventa
resolução, não repete requisições POST, não oferece segmentos como mídias
independentes e não baixa nada sem confirmação. Para um link comum, mantenha
pressionado e escolha **Revisar download do link**.

Ao tocar **Encontrar arquivos na página**, o seletor também procura links
diretos sem o atributo HTML `download`, como ZIP, PDF, EPUB, legendas,
áudio e vídeo. Inclui links renderizados abaixo da dobra, preserva a
URL assinada e não visita nem baixa esses arquivos durante a listagem.
A extensão é uma pista, não uma confirmação do conteúdo enviado pelo
servidor. Links sem extensão ainda precisam de evidência (como uma resposta
de anexo) ou da ação manual pelo menu de contexto.

O [histórico oficial do 1DM](https://www.apps2sd.info/idm/changelog.html)
documenta a lista de mídias encontradas. Esta implementação não copia o
código do 1DM; também não equivale ao Grabber de múltiplas guias do
[1DM+](https://www.apps2sd.info/idmp/changelog.html). A descoberta é
testada aqui com páginas controladas; isso não compara os dois apps ao
vivo nem prova cobertura equivalente em todos os sites.

Anexos e arquivos de áudio/vídeo identificados em respostas HTTP permanecem
na lista da página por até dez minutos, mesmo se a página não fizer outra
requisição. O navegador dá prioridade a esses arquivos quando a lista
atinge 96 entradas. Ao trocar de documento ou fechar o navegador, a lista
em memória é limpa. A URL ainda pode expirar no servidor; a confirmação
antes de adicionar à fila continua obrigatória.

O navegador também lista fontes de players de áudio visíveis, mesmo antes
de reproduzir, se a página declarar o tipo ou usar uma extensão de áudio
reconhecida. Respostas parciais só informam o tamanho total quando o servidor
expõe um `Content-Range` coerente; se o dado não estiver visível, o tamanho
fica desconhecido. Fragmentos DASH/CMAF conhecidos não geram opções
automáticas; uma ação explícita da página, como um anexo, ainda é respeitada.
O reconhecimento de arquivos por resposta só considera respostas GET bem
sucedidas, inclusive quando o site reutiliza a mesma requisição XHR.

Para validar no Galaxy A15: abra uma página HTTPS de teste com
`<audio controls preload="none">` e uma fonte assinada, confira a opção em
**Downloads detectados** sem iniciar o player, revise e confirme a fila.
Repita com um MP4 entregue por intervalos HTTP e um player adaptativo:
verifique o tamanho reportado e que os fragmentos não ocupam a lista.

Links assinados são preservados. A disponibilidade depende da resposta do
servidor, do que o WebView consegue observar e das permissões existentes.
Páginas comuns, acesso negado, mídia protegida por DRM e conteúdo disponível
apenas em memória não são tratados como arquivos reproduzíveis pelo
gerenciador. Referência: [FAQ oficial do 1DM](https://www.apps2sd.info/idmp/faq?id=4).

#### Renovar um link pelo navegador

Quando um endereço expirar, abra o site no navegador do ReiVex e obtenha
um link novo. Na revisão do novo endereço, selecione **Usar link em um
download existente**, escolha a tarefa pausada ou com falha e confirme
**Retomar**. O ReiVex atualiza a mesma linha da fila, sem reutilizar
credenciais da antiga origem. Se a URL mudou, recomeça a transferência:
o app não presume que os bytes de duas URLs sejam do mesmo arquivo. O
hash e a pasta anteriores aparecem no editor para conferência. Android
7–9 ou Galaxy A15 físico exigem validação de dispositivo separada da CI.

Em **Configurações → Fila e transferências → Espera mínima entre tentativas**,
é possível escolher um intervalo para retentativas automáticas após falhas
temporárias. **Automática** mantém o intervalo anterior. Quando o servidor
pedir um prazo maior ou o atraso progressivo já for maior, esse prazo
continua valendo. Retomar manualmente e a velocidade de uma transferência
em andamento não mudam.

#### Revisão automática no navegador

Ao revisar um arquivo selecionado, o ReiVex consulta o tamanho automaticamente
e reaproveita o total que o navegador já conhece. Para arquivos diretos, usa
os cabeçalhos, sem baixar o corpo; conserva a consulta de um byte já suportada
para o caso restrito de links assinados do S3. Playlists podem usar metadados
do manifesto. Se o servidor não informar o tamanho, o botão **Iniciar**
continua disponível para confirmação. Nenhum download é incluído automaticamente.

Pop-ups bloqueados não mostram diálogo nem trocam a página. As exceções em
**Permissões de sites** continuam disponíveis; janelas sem interação e os
destinos já bloqueados pelo filtro continuam bloqueados.

Páginas de anúncio e intermediários HTML sem indício real de arquivo não
abrem a revisão de download e não são seguidos pelo seletor. Um endereço
sem extensão ainda pode ser oferecido quando a resposta original do
navegador comprova que é mídia ou anexo. O endereço da página atual
continua aberto para a captura do arquivo real.

### Estimativa automática de HLS no navegador

O editor dá até seis segundos à prévia HLS cancelável. Lê as playlists antes de consultar fragmentos, resolve caminhos relativos pelo endereço final após redirecionamentos e usa duração × taxa declarada ou metadados de até três fragmentos, sem ler seus corpos. A medida é aproximada, não é um limite para baixar e não altera a qualidade escolhida. Se não houver dados suficientes, se o link for recusado ou se for uma transmissão ao vivo, o editor distingue essas situações sem enfileirar nada automaticamente. O download confirmado também resolve caminhos relativos pela resposta final da playlist.
