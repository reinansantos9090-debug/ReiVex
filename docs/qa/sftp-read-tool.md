# SFTP: acesso somente leitura

## Contrato

- Entrada explícita: servidor, porta, tipo da chave, impressão digital SHA-256 confirmada com o administrador e pasta absoluta. Não há descoberta de servidores nem confiança no primeiro uso.
- O ReiVex valida a assinatura da troca de chaves SSH e o pin para o host e a porta **antes** de habilitar os campos de login. O teste do pin termina antes da autenticação. Na conexão autenticada, o pin é verificado novamente antes de enviar a senha.
- Em produção, use uma conta somente leitura e confinada pelo servidor. O app só abre o subsistema SFTP, não executa comandos e não oferece upload, renomeação, exclusão, proxy, encaminhamento de porta ou autenticação por chave privada.
- A senha fica em memória, não integra o backup, não é registrada em logs e não é retida para novas sessões. A rotação ou a saída da tela encerra a sessão. A cópia imediata não permanece em segundo plano. A ação separada [Adicionar à fila](sftp-queue.md) exige nova autorização para aquela tarefa.
- Dentro da pasta autorizada, somente subpastas literais e arquivos regulares confirmados via `LSTAT` e `REALPATH` são aceitos. Links simbólicos e nomes ambíguos são excluídos. São exibidas as primeiras 500 entradas válidas, com no máximo 4.000 entradas examinadas. Uma lista truncada é informada.
- Um arquivo revisado abre o seletor de criação de documento do Android. A cópia é feita em blocos, sem cópia temporária e sem substituir um documento anterior pelo fluxo padrão do Android. Arquivos sem tamanho confirmável e arquivos que mudaram entre a listagem e a abertura são rejeitados. Ao salvar, a quantidade recebida deve corresponder ao tamanho remoto e os atributos são revalidados. Isso não é uma verificação criptográfica do conteúdo.
- Se falhar, o ReiVex tenta remover o documento recém-criado quando o provedor oferece essa operação. No cancelamento, timeout ou falha da limpeza, pode sobrar um documento incompleto e o usuário é avisado. O cancelamento fecha o soquete; o watchdog interrompe transferências sem progresso. A cópia imediata não usa a fila nem retoma arquivos parciais.
- SFTP v3 não possui um equivalente portátil de `O_NOFOLLOW` para a abertura atômica; a validação de caminhos antes/depois da operação não elimina corridas com um escritor remoto. A segurança do confinamento contra concorrência hostil depende das permissões e da raiz impostas pelo servidor.

## Transporte e dependência

- [JSch 2.28.9, mantido pelo projeto mwiede](https://github.com/mwiede/jsch/releases/tag/jsch-2.28.9), via Maven Central. O artefato publica os textos de licença em `META-INF/LICENSE.txt`, `META-INF/LICENSE.JZlib.txt` e `META-INF/LICENSE.jBCrypt.txt`; o empacotamento preserva os textos compartilhados.
- A implementação utiliza as classes Java 8 nativas do JSch e os algoritmos do provedor JCE do Android: chave ECDSA P-256 ou RSA com assinaturas SHA-2, AES-GCM, ECDH P-256 ou DH grupo 14 com SHA-256. Não há retorno para RSA/SHA-1, chave desconhecida ou transporte não criptografado. Ed25519 não é oferecido porque esta configuração não incorpora um provedor Bouncy Castle. O servidor precisa oferecer senha e pelo menos uma combinação compatível.
- Referências: [código da sessão JSch](https://github.com/mwiede/jsch/blob/jsch-2.28.9/src/main/java/com/jcraft/jsch/Session.java), [canal SFTP JSch](https://github.com/mwiede/jsch/blob/jsch-2.28.9/src/main/java/com/jcraft/jsch/ChannelSftp.java), [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files#create-file) e [restrições de armazenamento do Android](https://developer.android.com/training/data-storage/shared/documents-files).

## Validação

1. Com uma conta e um servidor de teste próprios, informe deliberadamente o pin errado. A senha deve continuar invisível e o servidor não deve registrar tentativa de login.
2. Repita com o pin autenticado para a chave que o servidor apresenta. Ao obter acesso, confira subpastas, uma pasta vazia, negação de permissão e links simbólicos. Nenhum link simbólico deve ser listável ou abrível.
3. Selecione um arquivo, cancele o seletor e verifique que nenhum dado foi transferido. Escolha um destino diferente, confirme que o conteúdo corresponde ao arquivo de origem e que o nome foi preservado conforme as regras do seletor.
4. Durante uma cópia grande, cancele ou interrompa a rede. A cópia não pode ser registrada como concluída e o app deve orientar sobre um possível arquivo parcial no destino. Confira também a limpeza quando o provedor recusa a escrita.
5. No build minificado e nos aparelhos suportados, repita com ECDSA e RSA, usando chaves e senhas de teste próprias. A validação em aparelho físico não é substituída pela compilação ou pelos testes JVM.
