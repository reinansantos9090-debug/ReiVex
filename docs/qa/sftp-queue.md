# Download por SFTP pela fila

A ferramenta continua podendo copiar imediatamente um arquivo autorizado,
sem guardar credenciais. Para colocar um arquivo revisado na fila, escolha
uma pasta pelo Android, informe novamente a senha da mesma conta e aceite
guardá-la de forma criptografada para aquela tarefa. Fechar a confirmação
não cria uma transferência. A etapa na fila só está disponível para
arquivos regulares com tamanho de 1 a 256 MiB e data de alteração conhecida.
Não há login com chave privada, descoberta ou upload.

A chave SSH deve corresponder à impressão digital aprovada antes da
autenticação. O segredo não sai por HTTP, não usa cookies do navegador e
não é copiado para outras tarefas. Cada tentativa revalida o caminho
canônico, o tipo, o tamanho e a modificação do arquivo na pasta revisada.
Em caso de interrupção, baixa do começo: tamanho e data iguais não provam
que um trecho guardado pertence à versão atual. Para um servidor com
escritores concorrentes, use uma conta somente leitura e confinada pelo
servidor; SFTP v3 não tem abertura portátil sem seguir links atômica. A
contagem exata e o fim do arquivo verificam completude, não provam um hash
de origem que o servidor não fornece.

O conteúdo chega primeiro a um arquivo privado. Só depois de validar e
sincronizar os dados é criada uma saída temporária própria na pasta
autorizada. Ao publicar, um arquivo anterior com o mesmo nome é preservado.
A pasta precisa manter as duas permissões do Android (leitura e escrita).
Pausar ou cancelar não expõe a etapa privada no player ou no provedor
de downloads. Se não for possível confirmar a propriedade de uma saída
antiga, o app não a sobrescreve nem tenta apagá-la às cegas.

## Verificação

- Use um servidor SSH de teste e próprios arquivos. Confira acesso com o
  pin correto e recusa se o servidor mudar a chave. O erro de pin deve
  ocorrer antes de uma tentativa de enviar credenciais.
- Valide tamanho conhecido, seleção da pasta, recusa de permissão, senha
  incorreta, cancelamento da confirmação, interrupção e nova tentativa do
  byte zero. Compare o SHA-256 com o arquivo de teste e confira ausência de
  nome temporário após publicação válida.
- Teste revogação da pasta entre fila e início, arquivo remoto alterado,
  destino com nome repetido, limite de velocidade e cancelamento durante
  recepção e publicação. Nenhum arquivo anterior pode ser truncado.
- Confirme no aparelho o Keystore, o seletor do Android, o comportamento
  ao retornar de segundo plano e o acesso ao arquivo concluído. Os testes de
  software não verificam o provedor do Galaxy A15.
