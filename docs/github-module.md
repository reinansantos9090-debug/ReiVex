# GitHub no ReiVex

Sem configuração, o APK permite consulta pública a um repositório pelo nome
`dono/repo`. Para habilitar a conta, registre uma [GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app),
habilite Device Flow em **Identifying and authorizing users** e informe o **Client
ID público** em `reivex_github_app_client_id` (recurso Android) ou passe-o ao
componente `GithubScreen` no build de distribuição. Não insira segredos,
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
Não há cache offline do conteúdo de repositórios. Somente vínculos públicos escolhidos pelo usuário são persistidos, sem tokens; vínculos privados são temporários. O projeto pode encaminhar sua URL GitHub para consulta no próprio módulo. Não conceda a terceiros o código de autorização.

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
A organização de issues por projeto ainda não está disponível. Não há conta de
teste embutida nem verificação end-to-end sem uma App autorizada.

- [Device Flow](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)
- [Refresh do token de usuário](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens)
- [Paginação REST](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api)
