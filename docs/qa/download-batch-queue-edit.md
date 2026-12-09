# Edição em lote e ordem manual da fila

Em **Downloads → Fila → Gerenciar filas → Editar downloads em lote**,
selecione até 200 registros que não estejam transferindo. Escolha o que
mudar: pasta, prioridade, velocidade individual, conexões HTTP,
data/hora de início e fila. Os campos em **Não alterar** são mantidos.
Remover agendamento não remove uma espera automática da rede/servidor.
Os downloads pausados continuam pausados após a edição.

A alteração de pasta só vale antes de haver arquivo com bytes, URI
associada, limpeza em curso, checkpoint esparso ou arquivo temporário.
O aplicativo rejeita a alteração inteira daquele item se ele mudou de
estado/identidade ou não pode usar a pasta escolhida; os demais itens
elegíveis continuam. A mensagem distingue atualizados, sem mudança e
não elegíveis. Nenhuma edição move, apaga ou reinicia um arquivo.

Em uma fila específica, abra **Ordem na fila** no cartão de um item
inativo: Subir um, Descer um, Mover para o topo ou Mover para o final.
A organização vale dentro da mesma fila e nível de prioridade.
Horários, retentativas, esperas de rede, cotas, limites de simultaneidade
e a preferência pontual de iniciar um download continuam prevalecendo.

No Galaxy A15: revisar uma mistura de novos, pausados e em andamento;
escolher uma pasta diferente em um lote com parte existente, buscar o
arquivo salvo e comparar bytes; verificar aviso de itens rejeitados,
editar horário sem remover Retry-After e mover um item abaixo/acima de
outros da mesma prioridade, depois reiniciar o app.
