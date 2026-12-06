# Limites de semeadura por torrent

Na lista de Torrents, **Limites de semeadura deste torrent** permite reduzir a
proporção de compartilhamento e a duração. Deixe um campo em branco para
herdar. Se houver dois limites para a mesma medida, vale o menor. Um teto
individual não reativa a semeadura nem relaxa a política geral de semeadura,
vagas ou velocidade.

A edição é guardada na própria tarefa. Uma semeadura na fila lê os limites
antes de iniciar, inclusive após recuperação do processo. Uma atividade em
execução avalia a tarefa atual no próximo ciclo de progresso (normalmente
cerca de um segundo enquanto o motor estiver semeando). A proporção é estimada
a partir dos contadores do motor e não é uma garantia exata, byte a byte.
Salvar não agenda, reinicia ou recupera uma semeadura encerrada. Quando o
motor já decidiu encerrar no ciclo atual, esse encerramento termina antes de
uma eventual nova edição de limites.

A ação não altera nem remove um arquivo baixado ou exportado. Em uma tarefa
já exportada, a cópia temporária privada se mantém até o encerramento normal
da semeadura, como antes.

## Como verificar

- Na mesma fila, defina limites diferentes para dois torrents autorizados;
  confira que o menor teto geral/individual encerra somente o item afetado.
- Durante semeadura, reduza o teto abaixo da proporção ou do tempo atuais.
  Confira que o encerramento ocorre no próximo ciclo de progresso, sem criar
  nova tarefa. Remova o teto e verifique que não inicia de novo sozinho.
- Feche e reabra o aplicativo para conferir a persistência. Uma tarefa de
  versão anterior, sem teto individual, conserva os limites gerais.
- Confira que o arquivo exportado permanece intacto e que desligar a
  semeadura geral não é contornado por uma opção individual.
