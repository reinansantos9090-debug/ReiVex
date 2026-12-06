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

### Pacote de modelos

Em Centro de fila → Modelos de fila, exporte as configurações das filas
personalizadas em um único arquivo ou abra um pacote para revisão. O
arquivo não contém nomes, IDs, tarefas, links, pastas ou credenciais;
a fila padrão e os grupos temporários em registro não são exportados.
O pacote aceita até 99 modelos e 24 KiB, em formato distinto do modelo
individual (que continua compatível). A importação cria todas as filas
novas e vazias com inícios suspensos, em uma gravação, ou não altera
as filas se não houver espaço para o conjunto. Os nomes são gerados
localmente e os horários seguem o fuso do aparelho. Não restaura
transferências, arquivos ou progresso.

Validar no Android: importar dois modelos com janelas distintas, recusar
arquivo inválido, cancelar a prévia sem mudar filas e tentar importar um
pacote maior que o número de vagas. Confirmar que nenhum download inicia.
