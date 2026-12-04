# Downloads avançados do ReiVex

Partir da main publicada. Não reintroduzir a PR #26, não alterar o ReiAnix,
não adicionar técnicas para baixar do YouTube e não copiar código externo.

1. **Compatibilidade:** preservar o fluxo existente na revisão do navegador e
   de links compartilhados, mantendo confirmação e campos avançados acessíveis.
   Na transferência direta, revisar o reuso do último prefixo verificado ao
   sair de múltiplas conexões, exigindo identidade HTTP forte antes de anexar.
2. **Lotes e configurações:** selecionar as linhas na revisão, definir pasta,
   prioridade e horário para novos itens. Gravar as preferências do lote junto
   com a inserção, antes de o agendador ver os itens. Nunca modificar itens já
   existentes. Organizar ajustes em subpáginas sem trocar as abas principais.
3. **Validação:** cobrir seleção, identidade e integridade com entradas
   controladas, executar testes Kotlin/JVM, captura Node e build Android. Não
   usar emulador. Tratar resultados de desempenho como hipóteses até medir
   cenários representativos e testar em dispositivo real.

Referências de produto (sem reutilizar o código):

- [Seal](https://github.com/JunkFood02/Seal/releases/tag/v1.12.0):
  separa tamanho exato de estimativa e busca falhas mais acionáveis.
- [YTDLnis](https://github.com/deniscerri/ytdlnis/blob/main/README-pt.md):
  revisão rápida e edição/agendamento para vários arquivos.
- [Aria2App](https://github.com/devgianlu/Aria2App/blob/master/CHANGELOG.md)
  e [manual do aria2](https://aria2.github.io/manual/en/html/aria2c.html):
  distinguem tarefas simultâneas de conexões por arquivo e limites por servidor.
- [AB Download Manager](https://github.com/amir1376/ab-download-manager/blob/master/CHANGELOG.md):
  controles de fila e tamanho de parte ajustável. Não equivale ao mesmo motor no ReiVex.
- [Gopeed](https://github.com/GopeedLab/gopeed#-introduction):
  recuperação após interrupção e metadados separados da criação da tarefa.

## Medição local e tamanho das partes HTTP

O experimento manual `python3 scripts/benchmark_http_range_wave.py` compara
quatro conexões, 32 MiB em memória, arquivos conferidos por SHA-256 e três
amostras por cenário. Com 80 ms de espera artificial antes de cada resposta,
1/2/4 MiB usaram respectivamente 32/16/8 requisições; medianas locais:
0,691/0,367/0,206 s. Sem espera, as medianas foram 0,065/0,081/0,047 s;
não houve ganho consistente em todos os tamanhos. Não é uma medição no
Android: não inclui rádio, escrita em armazenamento, TLS, servidor real
ou concorrência com outros apps.

Mantivemos 1 MiB como padrão e oferecemos até 2/4 MiB apenas em **Downloads
→ Fila e transferências → Conexões avançadas**. A opção preserva o limite
anterior de 16 MiB de payload por onda de **uma** transferência e usa 1 MiB
com limite de velocidade ativo. A validação de faixa, o registro de dados
confirmados e a política de retentativa continuam valendo.

A descoberta do navegador usa a mesma consulta cancelável mesmo quando a
playlist não tem extensão. A confirmação do cabeçalho HLS acontece antes
de a prévia ler o manifesto. Quando o servidor devolve apenas o primeiro
intervalo, a última linha incompleta nunca é oferecida como link.

Na continuação da revisão de compatibilidade, links HTTP com extensão de
arquivo e rótulo explícito de download, visíveis na página principal,
aparecem na lista sem exigir a varredura manual. A procura é limitada e
inclui uma última passagem quando um controle chega após o carregamento
inicial. Nada é clicado, consultado na rede ou enfileirado automaticamente.
A varredura manual continua necessária para links sem rótulo ou que
ainda não ficaram visíveis.

O editor informa quando um servidor rejeita a consulta de tamanho por
cabeçalhos, em vez de emitir automaticamente uma segunda solicitação que
pode consumir um link de uso único. A proteção de links assinados reconhece
nomes de parâmetros codificados e evita consultas extras quando a lista de
parâmetros excede o limite de inspeção. O endereço original não é alterado.

Quando a página mistura vídeos, áudios e arquivos, a lista de detecção
oferece filtros locais com contagem e mantém a opção de ver todos. A
seleção não muda a descoberta, o endereço do arquivo ou a confirmação.

Na fila, falhas HTTP confirmadas de autenticação, acesso recusado ou
arquivo indisponível (401/403/404/410) destacam **Atualizar link** em
Downloads, usando o editor existente. Outros erros conservam as ações
anteriores. Esperas solicitadas pelo servidor permanecem na tarefa mesmo
ao retomar, tentar de novo, compartilhar o mesmo endereço ou preparar um
link substituto; isso não muda as regras de rede nem é um limite global
entre downloads independentes.

## Segunda rodada: compatibilidade, condições e filas grandes

- [Download Navi](https://github.com/TachibanaGeneralLaboratories/download-navi/blob/10c7f9e5b306f66b122782e4878446d0ff2ac9b9/app/src/main/java/com/tachibana/downloader/ui/settings/sections/BehaviorSettingsFragment.java#L88-L137)
  separa condições de energia e rede. O ReiVex usa o sinal de rede sem
  medição do Android tanto no agendador quanto no motor. A opção **Somente
  ao carregar** é desligada por padrão. Nenhum privilégio novo é exigido.
- O menu de um arquivo HTTP pausado ou aguardando edição permite herdar
  as conexões gerais ou escolher 1/2/4/8/16. O padrão global, verificação
  de faixas, teto de memória e retorno seguro para uma conexão continuam
  valendo. Uma escolha para um arquivo não muda os demais.
- A fila ganha índice do hash do endereço já armazenado e elimina uma
  segunda leitura integral a cada ciclo de progresso do motor. A
  migração SQLite mantém o JSON original e não lê credenciais. Execute
  `python3 scripts/benchmark_queue_signature.py` para comparar as
  consultas com 10 mil itens sintéticos, não a velocidade de rede.
- O navegador lista PDF/ZIP quando observa resposta HTTP bem-sucedida
  a um GET já executado pela página e com tipo de documento explícito,
  mesmo sem extensão e sem cabeçalho de anexo. Não abre nova requisição
  nem oferece POST, falhas do servidor ou binários sem tipo específico.

- **Tamanho mínimo para dividir** permite deixar arquivos pequenos em
  conexão única, reduzindo pedidos extras quando cada requisição tem
  custo alto. O padrão continua 4 MiB; é possível escolher 16, 32 ou
  64 MiB. O ajuste não força segmentação se o servidor não demonstrar
  suporte, nem substitui uma política de velocidade.

- A seleção explícita de **1 conexão** por arquivo começa com um GET
  simples. O comportamento geral permanece igual, e a opção não muda a
  validação da faixa em uma retomada. Os testes HTTP em loopback
  conferem os cabeçalhos nos dois caminhos: início e retomada.

## Navegação desktop, busca na página e sessão privada

- **Visualização de sites** oferece versão para computador nas novas guias
  normais e texto a 100/115/130/150%. A escolha individual prevalece e é
  restaurada junto da guia normal quando permitido. Nenhum endereço com
  query, fragmento ou cabeçalhos externos passa a ser salvo por isso.
- **Encontrar na página** usa a busca local do WebView com anterior/próximo.
  O termo não vai para um buscador nem é guardado ao sair da página.
- A sessão privada exige [perfil separado do WebView](https://developer.android.com/reference/androidx/webkit/ProfileStore).
  Somente depois de validar o perfil pode usar JavaScript e armazenamento
  do próprio site. Mantém cookies, permissões sensíveis, downloads e
  acesso a arquivos bloqueados. No encerramento, solicita limpeza apenas
  ao armazenamento privado e não reutiliza o perfil. O provedor pode
  adiar a remoção física. Sem suporte a perfis, a sessão não abre o
  navegador normal como substituto.

### Torrents

- **Downloads → ⋮ → Torrents**: abra um arquivo .torrent, cole um magnet ou toque em um link magnet no navegador normal. A confirmação vem antes da conexão P2P.
- **Configurações → Downloads → Torrents**: limites de download e envio, DHT. As regras de rede e carregamento vêm dos Downloads. O motor nativo funciona a partir do Android 8; a exigência de Android do restante do aplicativo não mudou.
- Fila P2P separada da HTTP, com progresso, pausa e retomada. Dados parciais ficam no espaço privado do app. Após a verificação nativa, use **Salvar arquivos em uma pasta**; mantenha espaço disponível para a cópia. Pode haver upload durante o download, e o motor encerra a sessão ao concluir. Sem web seeds, encaminhamento de portas ou qualquer mudança nas opções do YouTube.
- Motor: [FrostWire jlibtorrent 2.1.3.0](https://github.com/frostwire/frostwire-jlibtorrent/releases/tag/release%2F2.1.3.0), versão fixa com repositório Maven limitado a esse módulo. A dependência nativa aumenta o tamanho do APK. Participantes e rastreadores podem ver o IP da conexão.
- Validação nativa opcional em Linux x86_64, sem emulador: extraia `lib/x86_64/libjlibtorrent.so` do artefato oficial `jlibtorrent-linux-x86_64` **2.1.3.0**, configure `LD_LIBRARY_PATH` para a pasta e execute `REIVEX_TORRENT_SMOKE=1 gradle -p android :app:testDebugUnitTest --tests '*TorrentNativeSmokeTest'`. A amostra gerada localmente verifica dados retomados e rejeita corrupção; não é um benchmark de rede nem teste no Galaxy.
- Rastreadores HTTPS mantêm a verificação TLS. No Android, o motor tenta carregar apenas as autoridades de certificação de sistema antes de iniciar a sessão nativa.
- Para verificar transferência real em rede local, execute também `REIVEX_TORRENT_LOOPBACK=1 gradle -p android :app:testDebugUnitTest --tests '*TorrentLoopbackSmokeTest'` com a mesma biblioteca Linux. O teste gera seu próprio arquivo, usa apenas um rastreador e um par em 127.0.0.1 e compara todos os bytes. Pode precisar da enumeração de interfaces via netlink, que sandboxes restritos bloqueiam. Alterações no P2P habilitam os dois testes no job JVM já existente, sem emulador ou segunda compilação.

### Rodada de integração: guias, identidade BitTorrent e faixas HTTP

- **Guias normais:** Reabrir guia fechada preserva a preferência móvel/computador, guarda até cinco endereços validados somente enquanto a atividade existe e não salva sessão privada, cabeçalhos externos, query, fragmento ou página de download. No limite de guias, não consome a entrada.
- **Torrents:** a fila compara o info-hash v1/v2, em vez do arquivo .torrent inteiro. Um alias híbrido só é aceito quando declarado ou confirmado pelos metadados; registros antigos são lidos sem rede e não são apagados automaticamente.
- **Faixas HTTP:** o app mantém ondas, tamanho de parte e paralelismo existentes. A janela contínua é somente um experimento JVM, não selecionável no app. No cenário sintético de 16 MiB/512 KiB/quatro conexões, a mediana com latência uniforme e 2 MiB foi de 162,9 ms em ondas contra 167,3 ms em janela; com faixas lentas agrupadas, 776,7 ms contra 746,9 ms. A variante de 4 MiB não é o padrão: mais memória permitiu melhor resultado em alguns casos, sem provar ganho no Android. Execute o estudo opcional com `bash scripts/benchmark_http_range_window.sh`.
