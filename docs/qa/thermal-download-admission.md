# Adiar downloads quando o aparelho aquecer

Em **Configurações avançadas → Energia** (Android 10+), a opção
**Adiar downloads quando o aparelho aquecer** vem desligada. Quando ligada, o
motor deixa de iniciar novas transferências da fila HTTP (inclusive HLS, DASH
e WebDAV) enquanto o Android indicar THERMAL_STATUS_SEVERE ou mais grave.
Não lemos sensores nem inferimos uma temperatura. Se o sistema não fornecer
um estado reconhecido, o comportamento normal é mantido.

A regra não interrompe downloads já em andamento (inclusive publicação e
remultiplexação), não muda as regras de fila, nem se aplica à navegação ou ao
motor de torrents. Não modifica bytes parciais, estado de pausa manual,
agendamentos, contador de retentativas ou prazos enviados pelo servidor.

Quando não houver transferência em andamento, a tentativa sai do motor e usa
o agendamento com espera progressiva que o Android já emprega. Não há novo
temporizador, serviço, listener nem worker de monitoramento térmico. Voltar
abaixo de SEVERE libera admissões na próxima tentativa permitida pelo
agendador, não necessariamente no instante em que o aparelho esfria.

[API oficial PowerManager do Android](https://developer.android.com/reference/android/os/PowerManager#getCurrentThermalStatus()).

Verificação: teste unitário do limite/decisão (desligada, Android anterior a 10,
sem candidato, sinal indisponível, moderado e grave com e sem tarefas ativas);
teste JVM Robolectric com status térmico controlado, uma fila real e um
servidor HTTP local. Validar separadamente em aparelho físico a apresentação
da opção e o comportamento no ciclo de aquecimento e resfriamento do Android.
