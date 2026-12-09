# Notificações de conclusão e falha

O ReiVex registra um resultado novo na mesma transação que conclui o
download ou grava uma falha definitiva. Uma tarefa de download já
concluída ou falha no histórico não gera outra notificação ao reiniciar
o app ou iniciar uma transferência diferente. Uma nova falha após
**Retomar** tem seu próprio resultado, mesmo quando a tarefa mantém o
mesmo identificador e os dados parciais.

As notificações de andamento e o grupo em primeiro plano continuam
independentes. A configuração opcional do canal de falhas é mantida;
o canal padrão continua sendo usado quando o canal separado não está
ativado ou a configuração anterior do Android impede a separação.
O ReiVex respeita a permissão e os canais do Android, não desvia para
outro canal quando o canal de destino foi desativado e não altera
o modo Não perturbe.

A prioridade é não tocar duas vezes. O resultado é consumido antes da
entrega ao Android. Se o processo encerrar nesse intervalo, o cartão
pode não aparecer; o resultado continua disponível no histórico.
Retomar, cancelar ou esconder um registro antes de consumir o resultado invalida
o aviso anterior. Repetições automáticas que ainda estão aguardando
não são falhas definitivas.

## Verificação no Galaxy A15

- Concluir um download próprio, dispensar o cartão, abrir o ReiVex
  novamente e começar outro download: somente o novo resultado alerta.
- Com o canal separado habilitado, provocar uma falha em um servidor
  local/autorizado, tocar em **Retomar** e repetir a falha: são dois
  resultados separados. Uma falha rápida também deve chegar ao canal
  correto, mesmo sem atualização visível do andamento.
- Repetir com notificações desativadas ou canal de falha desativado:
  depois de reativar a configuração, a próxima ação não deve emitir o
  aviso que foi suprimido. Conferir som, vibração e Não perturbe pelas
  próprias configurações do Android.
