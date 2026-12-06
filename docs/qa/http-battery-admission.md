# Bateria mínima para iniciar downloads HTTP

Em **Configurações → Downloads → Rede e limites**, a opção **Bateria mínima
para iniciar downloads HTTP** vem desativada. Quando ativada, somente impede
novas admissões HTTP(S) abaixo do percentual definido, inclusive HLS, DASH
e WebDAV. Trabalhos ativos continuam; FTPS, SFTP e torrents não usam essa
regra. A regra não toca nos arquivos, estados manuais, progresso, horários
ou esperas do servidor. A configuração anterior de pausa com bateria
baixa continua independente e, se ativada, ainda pode pausar transferências.

O Android deve informar valor válido abaixo do limite e o aparelho não pode
estar ligado à energia. A igualdade permite começar; a fila não fica
impedida se a leitura ou o estado de alimentação for desconhecido. Enquanto o motor estiver ativo, uma única escuta do
[sinal protegido de bateria do Android](https://developer.android.com/reference/android/content/Intent#ACTION_BATTERY_CHANGED)
atualiza a leitura sem sondagem. Se só restarem trabalhos adiados pela
bateria, o motor encerra usando a retentativa já existente do Android; a
fila é reavaliada na próxima tentativa, não necessariamente assim que
o nível muda. Nenhum novo serviço ou permissão é necessário.

Validar em aparelho: configure 40% e inicie um download em rede controlada
acima de 40%; confirme que ele continua quando a carga cai e que um segundo
HTTP aguarda. Na mesma fila, confirme que FTPS/SFTP ficam elegíveis e que
a espera do servidor continua valendo. Conecte à energia e confira a próxima
admissão; teste também desligar a opção enquanto há downloads em curso.
