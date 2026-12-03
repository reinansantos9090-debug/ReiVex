# GitHub no ReiVex

Sem configuração, o APK permite consulta pública a um repositório pelo nome
`dono/repo`. Para habilitar a conta, registre uma [GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app),
habilite Device Flow em **Identifying and authorizing users** e informe o **Client
ID público** na variável de repositório `REIVEX_GITHUB_APP_CLIENT_ID`
em Settings → Secrets and variables → Actions → Variables. Em build local,
use a propriedade Gradle `-PreivexGithubAppClientId=…`. Existe um recurso
Android vazio como alternativa para builds personalizados. IDs públicos no
formato antigo `Iv1.…` são aceitos. Não insira segredos,
chaves privadas ou PATs no APK. Instale a App somente nos repositórios
necessários e autorize a conta no site do GitHub.

Comece com Metadata e Contents (leitura); acrescente Pull requests, Issues,
Checks e Actions (leitura) conforme necessário. Para criar/editar/fechar/reabrir issues, comentar, adicionar rótulos,
abrir/editar PRs ou solicitar revisores, habilite escrita de Issues e/ou Pull
requests conforme as operações permitidas pela instalação. Para solicitar
a execução manual de um workflow existente, habilite escrita de Actions.
O módulo não envia patches, não aprova nem mescla PRs e não altera workflows.

O código de autorização só vive em memória. A sessão fica cifrada por uma chave
do Android Keystore em armazenamento privado excluído do backup. Quando a
GitHub App emite tokens expirantes, a sessão usa refresh do Device Flow sem
segredo. Desconectar apaga a chave e o arquivo local; para revogação remota,
acesse Settings → Applications → Authorized GitHub Apps no próprio GitHub.
Os vínculos públicos escolhidos pelo usuário ficam salvos; vínculos privados
são temporários. O projeto pode encaminhar sua URL GitHub para consulta no
módulo. Não conceda a terceiros o código de autorização.

Para ler offline, consulte antes o repositório, a lista ou a comparação em
modo público. Mesmo com conta conectada, é possível trocar para esse modo sem
enviar o token. O ReiVex reaproveita até 30 respostas públicas recentes, de até
192 kB cada, em armazenamento excluído do backup, e revalida com ETag quando
oferecido pelo GitHub. Se não houver conexão, só exibe cópias com até 7 dias,
identificadas com a data da última verificação. O cache pode ser apagado no
módulo. Não aparecem offline páginas nunca consultadas, respostas grandes que
não couberam, dados de Actions, dados privados ou dados de sessão autenticada.
Se o GitHub informar que o repositório não está mais acessível publicamente,
o ReiVex descarta as cópias.

As listas paginadas mostram próximas páginas quando apresentadas pelo GitHub.
Compare aceita branches, tags e hashes e exibe o diff unificado quando disponível;
o GitHub pode omitir patches binários/grandes ou limitar arquivos. Dados omitidos
não são reconstruídos. Jobs do Actions exibem seus estados e horários. Contas
autorizadas podem solicitar a prévia textual de um job: até 48 KiB em memória,
com ocultação parcial de formatos conhecidos de credenciais. Não compartilhe
um log sem revisá-lo. Hosts não reconhecidos ou downloads indisponíveis
remetem ao link oficial. O token fica no pedido inicial ao GitHub e nunca vai
ao host temporário do log.

Execuções manuais exigem um workflow ativo, um gatilho workflow_dispatch
detectado na branch padrão, ref escolhida, inputs (se necessários) e confirmação.
Layouts YAML fora da pré-verificação conservadora ficam disponíveis no próprio
GitHub. O GitHub ainda valida permissões, ref e inputs e pode recusar a execução.
Na consulta pública online de uma issue, use **Vincular a projeto local** para
guardar o endereço em um projeto ativo. O vínculo aparece com os links do
projeto, inclusive offline. Ele não altera o GitHub, não armazena título,
descrição ou responsáveis e não é oferecido em leituras autenticadas. Remova
o vínculo nos links do projeto. Não há conta de teste embutida nem verificação
end-to-end das operações autenticadas sem uma App autorizada.

- [Device Flow](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)
- [Refresh do token de usuário](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)
- [Paginação REST](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api)
