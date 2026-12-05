# Tempos limite individuais em Downloads

No menu de um arquivo HTTP/HTTPS direto na fila, em espera ou pausado,
**Tempos limite deste download** ajusta a espera para conectar e a espera
sem receber dados, separadamente. Cada valor aceita de 1 a 30 segundos.
Deixar em branco devolve o padrão de 20 s para conectar ou 25 s para leitura.
A mudança vale na próxima tentativa, incluindo pedidos de faixas e retomada.
Uma cópia de tarefa elegível preserva esses ajustes, mas não os bytes baixados.
A edição não muda a posição do arquivo, o agendamento ou o `Retry-After`.

A espera de leitura mede intervalos sem dados. Ela não é um prazo para concluir
o arquivo inteiro, para entrar na fila ou para liberar uma conexão do servidor.
Os ajustes não são usados por sondas, verificações de link, Metalink, WebDAV,
HLS/DASH conhecidos ou outros protocolos. Um manifesto sem identificação prévia
pode usar o ajuste apenas na primeira solicitação HTTP que identifica seu tipo;
as leituras do motor de streaming continuam usando seus próprios limites.

Os testes cobrem as preferências persistidas, a rejeição de seleções obsoletas,
a preservação da espera do servidor, os padrões de outra tarefa e um servidor
local de testes que para de responder durante a leitura direta e por faixa.
Eles não medem a latência da conexão real no aparelho.
