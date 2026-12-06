# Retomada Metalink verificada

Em **Configurações avançadas → Transferência HTTP**, a opção de retomar por
espelhos HTTPS vem desligada. Ela vale para downloads novos no destino
padrão, com pelo menos dois espelhos HTTPS aprovados, hash completo
SHA-256/SHA-512 e hashes das partes de até 4 MiB. O modo antigo continua
para tarefas não compatíveis. Uma tarefa verificada já iniciada continua
no mesmo modo se a opção for desligada; cancele e importe de novo para
trocar as fontes.

O parcial recebe apenas bytes verificados, é sincronizado antes de
registrar a peça e não fica disponível no player até a verificação do
arquivo inteiro. Sem cookies, credenciais ou redirecionamentos. Em HTTP
429/503 a fila adia outra tentativa. Na retomada, o prefixo é verificado
novamente; bytes ou arquivos cuja propriedade não possa ser comprovada
não são reutilizados. A verificação confirma a correspondência com a
referência, não a identidade de quem publicou o manifesto.

Cada sessão possui cache privado próprio com trava e marcador. Na próxima
sessão, só são limpos temporários reconhecidos, inativos há pelo menos
24 horas e cujo diretório possa ser confirmado e travado. Não são
varridos arquivos de usuário, parciais de outros modos ou o cache geral.

Pendente no Galaxy A15: verificar encerramento do processo, cancelamento,
arquivo final idêntico entre dois espelhos de teste autorizados, pouco
espaço e manutenção da espera 429/503. Comparação de desempenho com
ADM/1DM exige medições no mesmo aparelho, arquivo e rede.
