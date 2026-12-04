# Download HTTP: comparação com Aria2App/aria2c

## Fontes e escopo

- [Aria2App: opções globais e por download](https://github.com/devgianlu/Aria2App/blob/dd6cbc9e7b17559e59d9bc41a3fd8c0468e088d7/app/src/main/java/com/gianlu/aria2app/options/OptionsDialog.java). A interface consulta/salva preferências do aria2 por RPC; ela não implementa a divisão em si.
- [aria2: limites e padrões das opções](https://github.com/aria2/aria2/blob/9e7273583f83e881e3ec067b523ba88724088d2f/src/OptionHandlerFactory.cc) e [manual oficial](https://aria2.github.io/manual/en/html/aria2c.html). O aria2 distingue simultaneidade da fila, conexões por arquivo (`--split`), conexões para o mesmo servidor por arquivo (`-x`, até 16 nessa versão) e granularidade (`--min-split-size`, padrão 20 MiB). Ter mais partes não torna uma origem mais rápida por si só.
- [aria2: seleção de blocos e cache](https://github.com/aria2/aria2/blob/9e7273583f83e881e3ec067b523ba88724088d2f/src/RequestGroupMan.cc). O aria2 também pode selecionar espelhos, variar a simultaneidade da fila com base na taxa global e manter cache de escritas.

O ReiVex tem um motor próprio e usa o prefixo contínuo gravado para retomar transferências e permitir a leitura durante o download. O foco é HTTP/HTTPS. Torrent, HLS, DASH, RPC, FTP e recursos específicos de YouTube não fazem parte desta mudança. Não foi copiado código de terceiros.

## O que já existia e foi preservado

- Downloads simultâneos na fila, partes HTTP, opção de tamanho mínimo para segmentar, limite de velocidade, agendamento, pausa e retomada.
- Janela contínua opcional, caminho OkHttp opcional, pré-alocação opcional e gravação direta no armazenamento compatível do Android.
- Validação de ETag/Content-Range, checagem da resposta de cada faixa, gravação do prefixo em ordem, limites de retomada e respeito a HTTP 429/503 com `Retry-After`.
- Evitar usar 32 como padrão: mais requisições podem piorar o desempenho, consumo de CPU/bateria e throttling quando não há ganho por conexão.

## Mudanças no ReiVex

- **Até 32 conexões HTTP por arquivo** nas configurações gerais de transferência e no seletor de cada download. O padrão continua em 4. A quantidade é um teto, não uma promessa de 32 partes ou sockets em qualquer origem.
- O orçamento existente de **16 MiB de conteúdo por janela, por transferência** foi mantido. No perfil 32, cada parte tem até 512 KiB; arquivos menores, partes finais e servidores incompatíveis podem usar menos conexões. Esse orçamento não inclui buffers de rede, nem é o teto de memória de todo o aplicativo.
- Uma resposta inicial HTTP 206 coerente permite segmentar mesmo sem o cabeçalho opcional `Accept-Ranges`. A prova de versão por ETag forte, a validação de cada faixa e o caminho de uma conexão permanecem.
- As conexões compartilham a leitura periódica do estado de pausa em vez de consultar SQLite a cada fragmento. Início de janela e gravação continuam checando o estado atual.
- O teste funcional retoma um arquivo de 17 MiB de um prefixo existente, valida 35 intervalos HTTP reais, verifica a integridade SHA-256 e passa tanto em ondas quanto na janela contínua. Na main sem o ajuste, o mesmo teste falha porque as partes ainda têm 1 MiB.

## O que não foi importado

- Espelhamento de arquivos vindos de outra origem sem uma identidade comum verificada. O ganho só existe em um download com vários espelhos e não vale relaxar a checagem de conteúdo ou expor credenciais.
- Alocação obrigatória de disco, novo cache de escrita e seleção aleatória de blocos. O prefixo contínuo deve permanecer consistente para retomada e leitura; o Android nem sempre tem um destino que suporte esses recursos.
- Ajustes de SOCKS/FTP, desabilitar certificados/IPv6, pipelining e RPC não acelerariam de forma geral os downloads HTTPS atuais.

## Validação em aparelho (Galaxy A15)

Em Wi-Fi estável, comparar o mesmo arquivo lícito com suporte a Range, sem mudar a origem, alternando 8, 16 e 32 partes. Medir tempo total e taxa média para pelo menos três execuções por configuração. Antes de concluir que 32 é melhor, verificar indicador de velocidade, bateria, pausa/retomada e integridade. Se 32 aumentar as retentativas, manter o perfil menor para aquele servidor. Sem emulador.

## Microbenchmark controlado

Execute `python3 scripts/benchmark_http_connection_count.py`. Modelo HTTP local de 64 MiB, cinco rodadas alternadas por cenário, 16 MiB de payload simultâneo e SHA-256 verificado em cada rodada. O teto por conexão do terceiro cenário é **simulado no servidor de teste**; as medições não são do Android nem de um site real.

| Cenário sintético | 16 partes, 64 requisições | 32 partes, 128 requisições |
| --- | ---: | ---: |
| Sem atraso injetado, sem teto | 0,075 s | 0,117 s |
| 80 ms injetados, sem teto | 0,387 s | 0,428 s |
| 80 ms + teto modelado de 2 MiB/s por conexão | 2,386 s | 1,406 s |

Resultado: a configuração de 32 pode ajudar quando a limitação é por conexão. Nas duas condições sem teto, fez mais requisições e ficou mais lenta. A decisão sobre velocidade real depende da rede e do servidor.
