# Verificar peças locais de torrent (v1)

O comando aparece em torrents pausados ou com falha no Android 8.0+. É um
diagnóstico local cancelável, não uma recuperação. Não se conecta a pares nem
rastreadores, não altera a fila ou a disponibilidade do player, não grava dados
e não muda quais partes serão baixadas ao retomar.

- Usa somente os arquivos temporários na pasta privada do torrent, com índices
  e identidade conferidos contra o .torrent local ou os metadados já gravados
  do magnet. Um registro antigo sem identidade confiável não é elegível.
- Em uma seleção parcial, só examina peças que contêm dados de arquivos
  selecionados e não usam bytes de arquivos fora da seleção. Peças mistas e
  peças compostas apenas de preenchimento aparecem como **Fora da seleção
  (não verificadas)**, separadas das ausentes ou divergentes. O diagnóstico
  não lê os arquivos excluídos nem os dados parciais de apoio do motor.
- Magnet sem metadados locais e torrent v2 sem hashes v1 não são verificados.
  Para torrents híbridos, o resultado cobre apenas os hashes do conjunto v1.
- Cada peça é verificada de acordo com o BEP 3, inclusive peças que atravessam
  dois arquivos, peças finais menores e preenchimento virtual com zeros.
  Dados ausentes/truncados são contados separadamente dos dados que não batem.
  Bytes pré-alocados em uma peça ainda incompleta podem não bater com o hash.
- O diagnóstico é limitado a 16 GiB, 131.072 peças e três minutos. Fechar o
  diálogo cancela a leitura cooperativamente. O comando recusa leituras enquanto
  houver transferências/semeaduras que mantenham aberta a sessão nativa; num
  novo download de outro item, o bloqueio por tarefa continua protegendo os
  próprios temporários. A fila não fica bloqueada durante a leitura.
- Dados concluídos, exportados ou em semeadura não são examinados por esse
  comando. Nunca substitui uma verificação da cópia final via SAF.

Verificar em um dispositivo: pause um torrent v1 próprio após receber algumas
peças, abra o diagnóstico e compare contagens; cancele a leitura, confirme que
retomar funciona; repetir com torrent híbrido, sem metadados locais e após
negar a possibilidade de verificação com outra semeadura ativa. Em um torrent
com vários arquivos, selecionar apenas alguns e verificar se as peças que
cruzam a seleção aparecem separadas, sem alterar os dados que já chegaram.
