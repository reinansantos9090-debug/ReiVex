# Conexões HTTP por servidor

O limite opcional fica em Downloads → Rede e limites. Conta as requisições de arquivo HTTP direto em andamento, inclusive por partes e de arquivos diferentes, pelo host efetivamente solicitado. Não conta sockets ociosos mantidos pelo transporte nem sondagens, HLS/DASH ou torrents. Desativado por padrão; alterações entram em vigor depois que as transferências ativas terminarem.

A tentativa de cada host adquire uma vaga antes de abrir a requisição. Em redirecionamento, erro ou repetição de requisição, a resposta anterior é desconectada e a vaga liberada antes de abrir a seguinte. As políticas existentes de credenciais e redirecionamento não mudam. O limite por arquivo, a simultaneidade da fila e os limites de velocidade continuam independentes.

Verificar com dois arquivos do mesmo host, outro host independente, parte paralela, pausa/cancelamento enquanto espera e redirecionamento no mesmo host. Os testes usam um servidor de loopback; validações em rede e aparelho reais continuam pendentes.
