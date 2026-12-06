# Limites de conexões HTTP por domínio

Em Configurações → Downloads → Rede e limites, cada regra limita requisições em andamento para um domínio exato, considerando todos os downloads do ReiVex. O menor valor entre a regra e o limite padrão prevalece. Sem um limite padrão, só os domínios configurados têm um teto adicional. A opção não conta sockets TCP, conexões reaproveitadas nem filas aguardando.

O motor lê as alterações quando não há mais downloads ativos, sem reiniciar os que estão em andamento. Em redirecionamentos, cada requisição usa o limite do destino efetivo. O limite de velocidade por domínio é uma regra separada, com seu comportamento anterior. Não muda sondagens, HLS, DASH, torrents nem o prazo `Retry-After`.

Os testes verificam domínios equivalentes, que subdomínios não herdam regra, que regras não elevam o limite padrão e que cancelar uma espera libera a referência de host. No aparelho, use duas origens autorizadas e arquivos grandes com várias partes: uma delas deve respeitar a regra enquanto a outra continua no limite padrão.
