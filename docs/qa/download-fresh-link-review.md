# Links a atualizar

O filtro na lista existente é local e separa tarefas HTTP com falha
401, 403, 404 ou 410. Esses códigos nem sempre significam expiração.
A lista não abre, sonda ou descriptografa os links das tarefas.

Tocar em atualizar abre uma revisão individual apenas se a tarefa
continua válida e o perfil do navegador é o que iniciou o download.
O campo de link começa vazio e não copia senhas, cabeçalhos ou cookies
armazenados. Digitar não consulta nem segue o endereço. Na confirmação,
as checagens são repetidas e o motor recebe o link novo com o perfil
original, sem aproveitar o parcial do endereço anterior. O prazo de
espera do servidor continua valendo. A abertura normal de downloads
e as consultas de tamanho fora desse fluxo não mudam.

Testar dois perfis, troca de perfil entre revisão e confirmação, mudança
da tentativa na fila, link repetido, espera do servidor e ausência de
requisições antes da confirmação. O filtro não garante que um servidor
aceite o novo link ou que um arquivo indicado por outro endereço seja
o mesmo; mantenha o hash de referência quando informado.
