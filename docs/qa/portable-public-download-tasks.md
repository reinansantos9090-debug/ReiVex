# Backup protegido de tarefas sem sessão

Configurações → Armazenamento e Backup → Backup da transferência agora mantém o
preset de opções e oferece um arquivo separado de tarefas, protegido por senha
(AES-256-GCM, sal de 16 bytes, nonce de 12 bytes, PBKDF2-HMAC-SHA1 de 150.000
iterações para compatibilidade com Android 7). A senha de 12–256 caracteres só
fica em memória durante a operação e não é persistida pelo ReiVex. O usuário
escolhe o arquivo explicitamente pelo SAF.

O backup não é um despejo do banco: só links HTTP(S) diretos sem parâmetros,
credenciais URI, sessão de navegador, cabeçalhos ou dependências de mídia entram.
A ausência de credenciais visíveis não prova que um link é público. URLs e nomes
também são cifrados, pois um caminho de URL pode ser sensível. A
exportação informa quantos registros foram excluídos. Arquivos, progresso, URIs de
armazenamento, cookies, configurações por perfil, tarefas torrent e credenciais não
são exportados. Até 1.000 registros/4 MiB são lidos por operação para limitar
memória e custo de entrada malformada.

Importar descriptografa e valida tudo antes da prévia. A confirmação insere
registros novos em uma transação SQLite, pausados, com contagem de links repetidos.
Não muda tarefas existentes e não grava nem reutiliza arquivos parciais. A tarefa
restaurada usa a fila padrão e o destino padrão do Android; conexões, limite
individual, prioridade e hash de referência são preservados. Retomada precisa da
ação explícita do usuário.

Esta é a portabilidade de tarefas sem sessão, não D20 completo: recuperação de
transferências autenticadas, origens com query, grupos/horários próprios e bytes
parciais entre aparelhos continua pendente. Testes focam autenticação do arquivo,
redação de sessões, importação atômica/idempotente e estado parado. SAF e teclado
no Galaxy A15 precisam de verificação física. Nenhum teste de emulador adicionado.
