# Consultar a fila entre dispositivos

No aparelho anfitrião, em **Entre dispositivos**, ative **Permitir totais e velocidade da fila** para uma sessão pareada. No outro ReiVex, toque em **Consultar status da fila**. O resultado mostra quantidades por estado (inclui totais do histórico), além da soma das velocidades medidas quando disponível. A consulta não mostra nomes, links, caminhos, identificadores dos arquivos ou credenciais e não controla a fila.

A autorização começa desativada, é mantida apenas nesta sessão e é revogável. A rota de leitura usa o pareamento TLS existente. Não renova a validade da sessão apenas por ler o status e aceita no máximo uma consulta por cinco segundos. Não há consultas automáticas. Depois de revogar, uma consulta já autorizada pode terminar; novas serão negadas, sem interromper outros envios e recebimentos. Um resultado já recebido continua identificável como resultado da última consulta, não como um painel ao vivo.

## Verificação física

Com dois aparelhos, confirme que a consulta é negada por padrão, que os totais aparecem após autorização daquele par e que a revogação bloqueia nova consulta sem interromper um arquivo em transferência. Pareie de novo e confirme que a autorização não é herdada. Teste também com um aplicativo anfitrião anterior que não possui a rota nova.
