# FTPS explícito em Ferramentas

O ReiVex oferece navegação e cópia de um arquivo escolhido em servidor
FTP com TLS explícito (`AUTH TLS`), sem dependência de rede adicional.
Use um endereço `ftps://` com nome DNS ou IP reconhecido pelo certificado
do servidor, pasta inicial e credenciais fora do endereço.

O controle é autenticado por TLS antes de enviar usuário ou senha.
O canal de dados também usa TLS (`PBSZ 0`, `PROT P`) e a mesma
identidade do certificado validado no controle. O modo passivo EPSV
usa somente a porta indicada no mesmo endereço remoto. O app não
executa comandos de escrita, não aceita certificado inválido e não
tenta conectar em FTP sem proteção se FTPS não estiver disponível.

O servidor precisa aceitar EPSV, MLSD, PWD e o caminho inicial
selecionado. O app revalida a entrada do arquivo, confirma o tamanho
e o término da transferência antes de oferecer um novo documento no
seletor do Android. A credencial fica na sessão e não é persistida.
Não há fila, retomada, FTPS implícito, acesso anônimo automático,
upload ou gerenciamento de arquivos no servidor.

Em aparelho físico: validar com servidor próprio, TLS válido e
dois arquivos, abrir uma subpasta, salvar via seletor, cancelar uma
cópia e negar um certificado incompatível. Não tratar teste JVM
como teste de compatibilidade com todos os servidores Android.
