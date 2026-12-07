# APK Android no CircleCI

A MR !5 usa a branch `feat/approved-interface-redesign`. Configure o projeto
`reinan-group1/reivex` com `.circleci/config.yml` como fonte da configuração.
Use um único gatilho de **push** no GitLab, não um segundo gatilho de merge
request. No primeiro teste, antes de disparar manualmente, confira se já existe
uma execução para o mesmo commit.

Em **Pipelines → Trigger Pipeline**, selecione `feat/approved-interface-redesign`
como branch da configuração e do checkout, se o painel pedir as duas.
Abra **build-reivex → android-debug → Artifacts → ReiVex → ReiVex-debug.apk**.
O diretório inclui SHA-256, commit exato, identidade do pacote e certificado.

## Validação do gatilho automático

Um HTTP 200 no teste do webhook confirma a resposta do endpoint, não a
execução de um build. Valide com um novo commit na branch da MR e confira
se o CircleCI cria exatamente uma execução para o SHA, sem acionar o
pipeline manualmente. O job `android-debug` precisa terminar com sucesso.
Na aba Artifacts, confira que `commit.txt` contém o SHA esperado e que
`SHA256SUMS.txt` corresponde ao APK publicado. Só use o GitLab como
alternativa depois de confirmar que o CircleCI não está executando o build.

O APK compacto é arm64, adequado ao Galaxy A15. O job usa JDK 17, SDK 36,
Gradle 8.11.1, NDK 28 e CMake 3.22.1 em Ubuntu 24.04; testa JS, Python/TLS, Android JVM e
libtorrent em loopback. Verifica assinatura, manifesto e bibliotecas nativas
antes de publicar. Os caches não contêm APKs ou chaves de assinatura. O cache
do SDK/NDK é separado das dependências Gradle/Robolectric, que usam a
impressão digital dos arquivos de build.

É um APK de teste sem chave de produção. A assinatura de teste pode diferir
entre jobs e serviços. Não desinstale nem limpe os dados se o Android recusar
uma atualização por certificado incompatível.

O GitLab não inicia automaticamente seu build para a MR !5. Se for preciso
usar o GitLab como alternativa, execute manualmente em **Build → Pipelines →
New pipeline**, na mesma branch, somente se não houver execução equivalente
no CircleCI. Outras MRs e a branch padrão preservam as regras existentes.

## Relatórios da MR !5

A integração nativa publica o status do workflow externo no GitLab, com
referência ao commit. Ela não transfere os logs nem os artefatos ao GitLab.
O acompanhamento atualiza uma nota na própria MR com o SHA e o link do
workflow. A nota inclui apenas o diagnóstico relevante em caso de erro
ou o link do APK verificado quando disponível; os logs completos e os
arquivos continuam protegidos pelo CircleCI. Esse acompanhamento não
executa builds nem exige segredos novos no projeto.
