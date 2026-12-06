# Modelo de fila

Em Central de Transferências → Filas de downloads → Modelo de fila, é
possível exportar a configuração da fila personalizada em um JSON de
até 4 KiB. O modelo inclui as regras de simultaneidade, prioridade,
velocidade e a janela semanal opcional. Não contém ID, nome da fila,
tarefas, progresso, nomes de arquivos, destinos, links, perfis ou segredos.
Não é um backup completo nem altera o backup existente.

A importação valida o arquivo, mostra as regras e pede um nome novo no
aparelho. Só a confirmação cria uma fila vazia com inícios suspensos.
Nenhuma fila é sobrescrita, nenhum download é consultado ou iniciado. A
janela usa o horário local do aparelho que importa.

Verificar exportação e importação pelo seletor, cancelamento na prévia,
limite de tamanho, nome já existente, limite de filas, janela noturna
e ausência de tarefas antes de liberar inícios manualmente.
