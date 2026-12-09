# Agendamento avançado por fila

Em **Downloads → filas → escolha uma fila → Agendamento da fila**, configure
início, fim e dias. **Executar uma vez** agenda o próximo início escolhido e
fixa o início e o fim daquela execução. Uma janela semanal e suas regras
continuam usando a hora local. As opções avançadas vêm desativadas; janelas
semanais anteriores mantêm seu comportamento.

- **Pausar transferências ao fim** interrompe o consumo de rede e usa o mesmo
  checkpoint que o motor HTTP/HLS/DASH usa quando perde condições de
  transferência. O próximo início depende das regras do servidor e da rede.
  Verificação e gravação final que já começaram são protegidas.
- **Desativar quando a fila terminar** desativa a agenda e retém a fila após
  uma conclusão bem-sucedida da agenda corrente e sem outras tarefas por
  concluir. Não libera itens futuros nem apaga os dados baixados.
- **Silenciar avisos da fila** suprime notificações opcionais da agenda;
  mantém a notificação de sistema obrigatória de transferência ativa.
- O despertar inexato do Android (AlarmManager) complementa o WorkManager
  existente. Não solicita permissão de alarme exato, não contorna Doze e não
  garante horários pontuais. Se o Android adiar até depois do fim, a janela
  fechada não inicia a transferência. O motor P2P tem uma fila independente.

## Roteiro em aparelho

1. Agende um HTTP local com suporte a retomada e janela curta; verifique que
   o início nunca ocorre antes, nem o download inicia se perder toda a janela.
2. Continue uma transferência através do fim da janela com strict end
   ativo; confira que a próxima janela preserva o arquivo parcial e se o
   servidor confirma a identidade. Teste também com a validação/gravação já
   iniciada no momento do fim.
3. Confirme a execução única atravessando meia-noite. Reinicie e troque o
   fuso para confirmar persistência e a semântica dos horários.
4. Conclua uma fila silenciosa com o app fechado. Não deve surgir aviso
   opcional, mas a notificação exigida pelo serviço permanece durante a
   transferência. Não afeta avisos de filas diferentes.
5. Valide desativação só depois de uma conclusão real e que próximos itens
   não comecem inesperadamente. Abra a fila retida manualmente para voltar
   ao fluxo normal.
