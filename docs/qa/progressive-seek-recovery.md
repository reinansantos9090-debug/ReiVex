# Avançar durante um download

A reprodução parcial usa somente intervalos já gravados e confirmados
pelo motor. Um salto para a lacuna aguarda os bytes por uma janela
limitada; quando o protocolo permite, o motor já pode priorizar a faixa.
Uma leitura local interrompida ou que encontrou um descritor antigo
não desativa a reprodução na pasta nem altera a fila. Somente um erro
que comprove falta de leitura posicionada usa a mensagem da pasta.

Ao reabrir o arquivo, confirme que o início já gravado toca mesmo que a
faixa distante ainda não esteja disponível. Continue transferindo em
segundo plano, sem ação de pausa, reinício ou cancelamento pelo player.
Testar fechamento do player, reabertura do app e espera real por rede,
separando PAUSADO de fila/retentativa. Usar conteúdo autorizado,
comparar SHA-256 com o arquivo de teste quando completar, e repetir em
MediaStore local, no provedor de pasta escolhido e em torrent.

As descrições públicas de ADM e 1DM+ anunciam transferência em segundo
plano e retomada. Não descrevem o que ocorre ao avançar para bytes não
baixados. Uma comparação que afirme isso exige o mesmo arquivo,
servidor, pasta, aparelho e sequência de ações, com registro do estado
da fila antes/depois. Referências oficiais:
[ADM](https://play.google.com/store/apps/details?id=com.dv.adm&hl=en_US) e
[1DM+](https://play.google.com/store/apps/details?id=idm.internet.download.manager.plus&hl=en_US).

O [SDK do 1DM](https://www.apps2sd.info/idm/sdk_help.html#files) expõe
arquivos concluídos ou em semeadura para outros aplicativos. Isso não
descreve o comportamento interno do player ao ler um arquivo parcial.
