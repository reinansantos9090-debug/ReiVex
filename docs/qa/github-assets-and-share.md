# Download de APK e destinos de compartilhamento no Android

## Caso público medido

A [release v0.49.0 do Candy Browser](https://github.com/sk2andy/candy-browser/releases/tag/v0.49.0)
oferece `CandyBrowser-v0.49.0-arm64-v8a-release.apk` (181.793.419 bytes).
O endereço público redirecionou (HTTP 302) para o host de assets do GitHub.
O GET respondeu 200; amostras Range próximas do início e de 3,51 MiB
responderam 206, com o mesmo ETag forte e tamanho total. A resposta anunciou
`application/vnd.android.package-archive` e o nome completo no
`Content-Disposition`.

Em duas amostras de 64 KiB por caminho, o link público repetido levou 10,33 s;
o endereço assinado já obtido para o mesmo asset levou 2,42 e 2,47 s. As
amostras foram feitas na nuvem e incluem latência de rede. Não representam o
tempo integral do ReiVex ou o desempenho no Galaxy A15. Nenhum APK foi
instalado ou executado. Não cole endereços assinados em logs ou relatórios.

Antes da correção, cada faixa buscava novamente o link público e um erro
após redirecionamento impedia usar as partes já gravadas. Agora o endereço
assinado de release do GitHub reconhecido é mantido apenas em memória
durante o download. Um endereço recusado volta ao link público; 429/503
continuam sujeitos à retentativa normal. A retomada só preserva o prefixo
confirmado com identidade do recurso, tamanho e ETag forte correspondentes.
Não se presume que todo redirecionamento tenha a mesma semântica. A espera
de conexão não é tratada como uma confirmação de que Range é incompatível.

A heurística antiga também descartava alguns nomes de pacotes versionados
longos, como a variante systemwebview desta release, como se fossem IDs
mistos de armazenamento. A extensão conhecida e a versão no nome agora
preservam o arquivo identificado. O cabeçalho final tem preferência quando
útil; se faltar nome válido no CDN, o app usa o nome conhecido da origem ou
uma extensão provisória baseada no tipo verdadeiro. Um arquivo direto
reconhecido pode ser confirmado enquanto a consulta de tamanho continua;
não é preciso aguardar o tamanho para colocá-lo na fila.

## Ensaio no Galaxy A15

1. Abra a release no ReiVex Browser e escolha aquele APK. Anote nome, tipo
   e bytes exibidos na revisão antes e depois de o tamanho chegar. Confirme
   que o nome não é trocado por `download.bin` e que um nome editado permanece.
2. Use o mesmo aparelho, a mesma rede Wi-Fi, a mesma pasta de destino,
   sem VPN e um download ativo por vez. Use exatamente o mesmo link
   público no ReiVex, 1DM e ADM. Primeiro compare com uma conexão por
   download; depois repita com o mesmo número de partes (por exemplo, quatro),
   sem limite de velocidade. Rode ao menos duas rodadas e alterne a ordem
   para reduzir efeito de cache. Registre confirmar → primeiro byte,
   travamentos acima de cinco segundos, tempo total e SHA-256 do arquivo.
3. Em uma rodada separada, desligue e religue a rede após alguns MB.
   Registre espera/retry e quanto do prefixo já confirmado foi reaproveitado.
   Uma mudança de arquivo (ETag/tamanho/recurso) deve impedir anexar bytes antigos.
4. Em outro app, compartilhe o link público. Devem aparecer **ReiVex**
   (revisão de download sem iniciar automaticamente) e **ReiVex Browser**
   (navegação). Repita com “Revisar links compartilhados no gerenciador”
   ligada e desligada. A escolha explícita de navegador vence a preferência.
   Confira também abertura `ACTION_VIEW`, links magnet e arquivos .torrent.
   O sistema pode exibir o nome do app como texto adicional no seletor.

A comparação entre aplicativos e a pausa exata relatada ainda dependem deste
ensaio físico. Não confundir testes de transporte com medições no A15.
