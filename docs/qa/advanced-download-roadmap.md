# Downloads avançados: inventário e critérios de validação

Base da revisão: main `d13a2eb0d` (após a PR #46). Cada linha separa
o ponto de partida verificado de trabalho ainda não validado. A lista não
é um comparativo de desempenho medido contra o ADM ou 1DM.

| Frente | Evidência na base | Resta verificar ou implementar |
|---|---|---|
| HTTP e estabilidade | 32 conexões configuráveis, opções de transporte e janela de faixas, limite por host e por transferência, resposta a Retry-After, retomada por prefixo sincronizado. | Garantir retomada da sequência confirmada no meio de uma onda falha; preservar regiões não contíguas com identidade forte, testando queda do processo, mudança de rede e conteúdo. Medir conexões, buffers, ajuste de segmentos, divisão da cauda, limites do servidor, consumo de memória/bateria, HTTP/2 e HTTP/3 sem presumir ganhos. |
| Espelhos e integridade | Metalink e SHA-256, espelho alternativo antes do corpo, verificação de arquivos e SFV. | Depois do início, não usar URL, nome, comprimento ou ETag isolado para inferir equivalência entre espelhos. Validar hashes por peça autorizados antes de misturar fontes; simular peças inválidas, lacunas e troca de versão. |
| Download Inteligente | O pacote já não limita a cinco arquivos nem soma máxima; há seleção, tamanho conhecido, confirmação única e expansão da análise por blocos. Importação manual é uma superfície diferente. | Ampliar importação TXT/CSV. Cruzar com implementação antes de completar filtros, inversão, agrupamentos, faixas de mídia, prévia, cópia/QR, diagnóstico e regras de qualidade e domínio. Não contornar DRM. |
| Fila e automação | Fila persistida, grupos independentes, prioridade, escrita idempotente, agendamento e limites de simultaneidade. | Auditar teto de 25 grupos e comportamento da importação; recorrência, limites por grupo, cotas, condições de aparelho e dependências precisam de testes de concorrência, reinício e mudança de relógio. |
| Protocolos e armazenamento remoto | HTTP(S), Metalink, torrents e WebDAV de leitura em Ferramentas. WebDAV não usa fila nem retoma. | WebDAV com perfil/segredo protegido e validação de identidade; avaliar FTP/FTPS/SFTP, SMB, proxies e ZIP remoto como superfícies distintas. Não ampliar permissões ou aceitar certificado/chave inseguros. |
| Torrents | Preferências de transporte, disponibilidade de peças, rastreadores adicionais e cópia de estado compartilhado. | Confirmar prioridades e seleção depois de metadados, atualização individual de rastreadores, histórico, bloqueio IP, mover, reverificar e backup. Validar com pares autorizados. |
| Arquivos | Gerência local, destinos Android, duplicados e integridade já têm superfícies próprias. | Testar nomes, espaço, arquivos ausentes, arquivos externos e destino revogado. Verificar migração sem sobrescrita; compactados exigem limites de espaço, verificação de caminhos e ausência de arquivos parciais publicados. |
| Estatísticas | Na base, histórico de velocidade em memória por painel e diagnóstico de faixas. | Diferenciar amostras da tela de média total. Validar lacunas/zeros reais, tempo ativo, retransmissão, contagem de conexões, retenção, separação por rede e exportação sem segredos. |
| Integrações | Estado da fila e transferência em rede local já possuem documentação própria. | Verificar o que é só leitura e o que controla a fila. Autenticar dispositivos autorizados; não expor tokens, cookies, caminhos privados ou URLs assinadas em backup/API. Otimizar atalhos e ações pós-download sem ampliar a superfície pública sem necessidade. |

## Primeira rodada: reprodução dos fluxos

- **Importação**: TXT ou CSV UTF-8, até 500 registros de dados e 1 MiB
  pelo seletor Android. TXT mantém um endereço por linha. CSV usa vírgulas,
  aceita campos entre aspas na mesma linha e reconhece cabeçalho
  `url`, `link`, `address` ou `endereço`; sem cabeçalho usa a primeira
  coluna. Duplicatas só diferindo no fragmento são ignoradas, mas consultas
  diferentes continuam distintas. Arquivos acima dos limites ou com
  campos atravessando linhas não são enfileirados parcialmente. Colagem e
  geração numerada conservam seu limite próprio. Verificar o seletor em
  dispositivo real, contagem, exclusões individuais e confirmação única
  antes de criar qualquer item. Não há consultas HTTP na prévia.
- **HTTP**: comparar prefixo sincronizado, Retry-After e SHA-256 final
  com um servidor controlado de teste. Um intervalo posterior não deve
  ser anunciado salvo se houver um buraco anterior não confirmado. A
  primeira correção não persiste faixas esparsas nem habilita mistura de
  espelhos.
- **Velocidade**: o gráfico informa média aritmética das amostras
  presentes e pico da série visível. Pausas e valores desconhecidos não
  entram na conta; zero medido entra. Não é uma média ponderada da tarefa
  inteira; não existe histórico persistente nessa rodada.
- **Galaxy A15**: comparar o mesmo arquivo autorizado, aparelho e rede,
  alternando a ordem das execuções entre ReiVex, 1DM e ADM; medir
  início, duração, vazão, bytes refeitos após interrupção e integridade.
  Repetir tela desligada, retomada após matar o processo, rede limitada
  e pasta cheia. Registrar RAM e energia separadamente. Sem emulador.

Referências técnicas: [semântica de faixas e condicionais HTTP (RFC 9110)](https://www.rfc-editor.org/rfc/rfc9110.html#name-range-requests),
[aria2: integridade e limites de conexões](https://aria2.github.io/manual/en/html/aria2c.html),
[FAQ oficial do 1DM+](https://www.apps2sd.info/idmp/faq).

## Segunda rodada: pacotes, filas e a parte final do HTTP

- **Pacotes**: buscar pelo nome exibido (sem consultar o servidor),
  filtrar por vídeo, áudio, arquivo ou legenda e inverter somente os
  itens visíveis. A seleção original de itens ocultos não muda; a
  confirmação mostra o total e continua agindo sobre toda a seleção.
  Verificar seleção em uma página com vários blocos, rotação, teclado e
  destinos diferentes.
- **Filas**: até 100 grupos, contando a fila padrão e as criadas pelos
  pacotes. Nenhuma alteração de formato: nomes, IDs, retenções e membros
  existentes são preservados. Conferir abertura da lista, renovação de
  estado entre telas, excesso de filas e retenção de pacotes novos.
- **Equilibrar últimas partes HTTP**: opção desligada por padrão em
  Configurações avançadas → Transferência HTTP. Na última rodada
  incompleta, divide o restante em partes equilibradas de pelo menos
  512 KiB quando isso disponibiliza mais conexões dentro dos limites
  escolhidos. Não muda as rodadas cheias, o método antecipado, os
  downloads com limitação ativa no host negociado nem a reprodução
  progressiva. Continua dependente de faixas e validação do servidor.
  Validar igualdade byte a byte em servidor de teste; comparar cauda
  com e sem limitação por conexão antes de recomendar a opção como
  ganho de velocidade. Não é um controlador adaptativo de rede completo.

- **Reprodução progressiva**: requisições urgentes e sequenciais
  param no próximo trecho já sincronizado ou reservado; teste um salto
  para uma região já em download e confirme que a leitura não trava
  quando o intervalo anterior finalmente chega.

## Retomada de trechos fora de ordem

O motor pode conservar até 12 partes esparsas já sincronizadas na
reprodução progressiva HTTP. Na tentativa seguinte, exige resposta
`206`, mesma versão com ETag forte, mesmo tamanho, mesma origem efetiva
reconhecida e mesma geração. O aplicativo lê novamente as partes do
arquivo parcial e recalcula seus SHA-256 antes de liberar acesso ou
deixar de solicitá-las. Se uma parte foi modificada, ela volta para a
fila de intervalos. Tamanho de arquivo pré-alocado não é evidência de
dados corretos. O plano normal continua para incompatibilidades; este
recurso não mistura espelhos, não cobre transferências não progressivas
e não promete aproveitar todos os dados em qualquer servidor.

Teste local: uma parte esparsa válida é reaproveitada e uma parte
adulterada é baixada novamente; a saída inteira é conferida byte a
byte. Repetir no Galaxy A15 com armazenamento SAF/MediaStore e
encerramento do processo ou troca de rede.

## Referências SHA-512 do Metalink

O seletor aceita SHA-256 e SHA-512 completos. O algoritmo indicado
acompanha a tarefa até a verificação final; um hash incorreto impede
a publicação. O verificador calcula as referências aplicáveis em
uma leitura. Os espelhos ainda não são combinados por partes: cada
origem alternativa começa no byte zero quando a política de espelhos
permite, e a verificação se aplica ao arquivo completo.

## Mover downloads em lote

No Centro de fila, **Mover vários downloads** mostra os itens elegíveis
do filtro atual. Busque pelo nome, marque até 200 registros e selecione
o destino. Não move arquivos físicos. Mantém progresso, pausas,
agendamentos e esperas do servidor. A alteração é atômica: se um item
começar a baixar antes da confirmação ou uma fila deixar de existir,
nada é movido e a seleção precisa ser atualizada.

## Limite e prioridade por fila

Na fila selecionada, **Limite e prioridade da fila** permite herdar o
limite global ou usar um teto local de 1 a 4 transferências. A prioridade
alta afeta somente a ordem dos novos inícios; dentro da mesma prioridade
da fila continuam valendo a prioridade individual e a antiguidade.
Nenhuma alteração cancela um download. A fila suspensa, a espera do
servidor e as regras de rede continuam valendo. Se uma tarefa mudar de
fila antes da admissão, reavalie no próximo ciclo; não use a decisão
antiga para furar o limite da fila de destino.

No mesmo diálogo, a **Velocidade total da fila** compartilha um limite
entre todos os corpos HTTP da fila e as conexões de cada item, incluindo
HLS/DASH consumidos pelo gerenciador. O limite é adicional ao global e
ao individual; HTTP direto continua respeitando limites por domínio.
Alterações não reiniciam transferências. Não controla a velocidade da
navegação, das cópias diretas WebDAV ou do motor separado de torrents.

Uma tarefa ativa que começou numa fila removida mantém o limite dessa
fila até a tentativa atual terminar. As novas tentativas usam a fila
para onde o registro foi movido.

## Janela semanal de início por fila

Selecione uma fila no Centro de fila e abra **Janela semanal de início**.
Escolha os dias e horários no relógio local. Quando o fim é menor que
o início, a janela avança para o dia seguinte. A janela não pausa
transferências já iniciadas, não cancela esperas do servidor e não
substitui horários individuais ou requisitos de rede.

Quando uma janela adia tarefas que já estão na fila, o Android agenda
uma ativação agrupada por fila. O início é aproximado e depende de
permissões, bateria, rede e escalonamento do Android. Mudanças do relógio
ou do fuso programam uma nova conferência persistente, que recalcula a
espera das janelas sem cancelar transferências ativas nem alterar seus
horários individuais. Não se usa permissão de alarme exato. Uma
ativação atrasada fora da janela não inicia downloads até a próxima
janela elegível.

No avanço do relógio, a fila pode abrir na primeira hora local válida
dentro da janela; se a janela inteira for pulada, permanece fechada. No
recuo, uma hora repetida pode abrir a janela duas vezes, inclusive em
uma janela que começou no dia anterior.

No aparelho, teste uma fila com janela futura após adiantar e atrasar
o relógio manualmente (mesmo quando o horário programado não muda),
mudar de fuso e retomar o aplicativo. Confirme que uma transferência
ativa não é reiniciada, uma fila fora da janela não começa e uma espera
por rede ou pelo servidor não é antecipada.

### Espaço no meio da transferência

O motor HTTP verifica o espaço antes de gravar em volumes locais que
consegue identificar e repete a leitura em cadência limitada durante a
transferência. A verificação também vale quando o servidor não informa
o tamanho. Providers SAF e volumes indeterminados não recebem uma
estimativa de outro disco; suas falhas reais de escrita são tratadas
como falhas de armazenamento. Um problema de armazenamento não é
tratado como incompatibilidade de conexões HTTP, nem invalida faixas
já sincronizadas. Testar no aparelho destino removível e outro app
ocupando espaço durante uma transferência.

### Arquivos concluídos que mudaram fora do app

Em **Revisar downloads → Verificação**, consulte até 200 registros
recentes. A inspeção lê metadados do arquivo autorizado, sem ler o
conteúdo. A diferença de tamanho é um indício de alteração; o tamanho
igual não confirma integridade. A tela diferencia ausência local
confirmada, permissão negada e ausência de informação confiável
(e.g. provedor SAF indisponível). Nenhum registro é removido.
Teste edição externa, arquivo local removido e permissão SAF revogada.

### Exportar diagnóstico sem dados sensíveis

Em Downloads, o menu de uma tarefa que falhou, aguarda retentativa
ou apresentou problema de integridade oferece **Salvar diagnóstico
sem dados sensíveis**. O TXT só inclui categorias de estado/falha,
HTTP conhecido e contadores. Não lê o pedido protegido e não contém
URL, host, nome, ID, endereço local, cabeçalho, credenciais ou log bruto.
O destino é escolhido manualmente no seletor do Android.

### Redução adaptativa de conexões HTTP

A opção **Reduzir conexões quando o servidor limitar**, desativada por
padrão, reduz pela metade o teto de conexões de novas tentativas do
mesmo download após HTTP 429 ou 503, até uma conexão. A espera
do servidor (Retry-After) continua obrigatória. A quantidade escolhida
manualmente para um arquivo tem precedência. Desativar a opção ignora
o teto adaptativo, e trocar a origem limpa a recomendação anterior.
Não faz sondagens extras, não acelera automaticamente servidores e
não promete ganhos universais.

### Hashes opcionais por peça no Metalink v4

A leitura da tabela opcional aceita apenas SHA-256/SHA-512, com até 2.048
peças, no máximo 64 MiB por peça e contagem calculada pelo tamanho declarado.
O verificador exige exatamente os bytes do intervalo, inclusive na última
peça menor. Tabelas ambíguas ou inválidas são ignoradas sem eliminar a
verificação do arquivo inteiro. O importador mantém as tabelas somente
durante o plano de revisão; nenhuma delas muda as requisições ou autoriza
trocar de espelho durante um download.

### Histórico de tentativas de download

O menu do download exibe até 16 falhas registradas na geração atual.
São registrados horário, etapa, categoria, código HTTP confirmado e horário
da próxima tentativa quando o motor a programou. Cancelamento, espera por
outra conexão e pausa não contam como tentativas. O histórico é local,
não acumula endereços, credenciais ou texto de exceções e não estima os
bytes por tentativa com o contador global. Quando uma tentativa HTTP medida
falha depois de receber dados, o diálogo informa os bytes que o corpo devolveu
nessa tentativa na mesma geração. O valor pode incluir dados não gravados ou
descartados e não mede retransmissão; antes de receber dados ou em caminhos
sem medição o campo não é exibido.

Ferramentas → Integridade → Verificar arquivo com Metalink compara um documento
local com a entrada escolhida de um manifesto explícito. Não acessa nenhuma
URL nele, nem altera os arquivos. O resultado diferencia tamanho incorreto,
hash integral diferente e divergência na tabela de peças. Conferir significa
corresponder à referência escolhida, não comprovar sua origem.

### Filtros na revisão de lotes manuais

Antes de enviar um lote, é possível filtrar pelo domínio ou pela categoria
estimada da extensão do último segmento do caminho. Um tipo servido por
um link sem extensão continua em Outros. Não há consulta de rede, e
caminho, consultas e URLs assinadas não são usados na busca. Inverter a
seleção muda apenas as linhas visíveis; os links selecionados fora do
filtro continuam no envio e são contabilizados antes da confirmação.
O limite de importação, a validação, a ordem e o endereço original não
mudam. No aparelho, testar teclado, TalkBack e lote de 500 linhas.

### Confirmar nova tentativa em lote

No Centro de fila, **Retentar falhas** confirma somente as falhas
revisadas. Uma tarefa movida, alterada ou que falhou outra vez depois
da revisão não é recolocada na fila por aquela confirmação. A
confirmação não pula a espera indicada pelo servidor nem substitui a
revisão de um link expirado. Nenhum arquivo é removido e o Android só
é acionado se pelo menos uma tarefa foi de fato recolocada na fila.

### Evidência de respostas em pacotes do navegador

A seleção distingue links cuja resposta foi observada pelo navegador
na página atual daqueles sem confirmação. É uma observação anterior
do mesmo endereço, não uma consulta de disponibilidade atual, nem
garantia de acesso, autenticação ou integridade. Links adicionados pela
leitura da página não recebem confirmação automática. A revisão não
dispara requisições nem altera a seleção, a fila ou a transferência.

### Criar torrent de vários arquivos

A tela Torrents permite selecionar explicitamente de 2 a 128 documentos
de tamanho conhecido, confirmar os nomes e escolher o nome da pasta do
torrent. Cria metainfo BitTorrent v1 sem rastreador, sem iniciar download,
semeadura ou compartilhamento. Os arquivos são incluídos em uma única
pasta, sem varrer diretórios. A exportação e o compartilhamento só
acontecem por ação explícita, depois da geração.

O seletor do Android pode listar documentos guardados em nuvem; o
ReiVex não contata servidores diretamente nesse fluxo, mas o provedor
escolhido pode baixar um documento ao abri-lo. A geração confere o
tamanho anunciado contra o fluxo lido, mas não impede alterações de
mesmo tamanho no provedor nem consegue identificar todos os aliases
que um provedor de documentos pode esconder. A geração lê em partes
e é cancelável entre leituras; um provedor pode demorar a retornar
de uma operação bloqueada.

A opção separada **Escolher pasta de arquivos próprios** usa o seletor de
pastas do Android 10 ou posterior e a autorização temporária dessa escolha.
Em versões mais antigas use a seleção plana. Depois de listar
a pasta, mostra os caminhos e pede confirmação antes de abrir os arquivos.
O .torrent preserva subpastas com arquivos, não pastas vazias. A listagem
aceita até 128 arquivos não vazios, 512 itens visitados e 16 componentes
por caminho. Provedores que retornam listas parciais ou não confirmam a
filiação do arquivo são recusados. A confirmação não inicia semeadura,
conexões nem compartilhamento. A mesma verificação de destino protege os
documentos de origem identificáveis. A forma plana e o torrent de arquivo
único continuam disponíveis.

Validar no Android: uma pasta com pelo menos duas subpastas; uma pasta
com um único arquivo; cancelamento durante cálculo; falha por documento
indisponível; exportação com nome novo sem alterar as origens. Em um cliente
BitTorrent compatível com v1, conferir caminhos e revalidar as peças a partir
de uma cópia dos documentos autorizados. O teste JVM verifica a codificação
e hashes sem rede, além de colisões e caminhos inválidos.

Referências: [BEP 3](https://www.bittorrent.org/beps/bep_0003.html) e
[DocumentsContract](https://developer.android.com/reference/android/provider/DocumentsContract).
