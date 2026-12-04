# Assinatura permanente dos APKs ReiAnix

## Por que isso existe

O APK instalável precisa ter a **mesma identidade de assinatura** em todos os lançamentos oficiais. Anteriormente, quando os segredos de release estavam vazios, o Gradle assinava `assembleRelease` com a chave **Android Debug** do runner temporário do GitHub. Isso impede atualizações confiáveis entre builds e não cria identidade permanente.

A correção **não desativa o Google Play Protect** nem garante ausência de avisos. Identidade de assinatura e análise do Play Protect são verificações diferentes.

## Configuração obrigatória — uma vez, antes de publicar um release oficial

1. Em um terminal **confiável** com JDK (inclui `keytool`), `openssl`, `base64` e [GitHub CLI](https://cli.github.com/), autentique-se no GitHub com permissão de administrar os segredos e as variáveis de Actions deste repositório (`gh auth login`).
2. A partir de um clone confiável do repositório atualizado na `main`, execute: `bash scripts/setup_release_signing.sh` (ou informe o caminho do keystore original como argumento).
3. Escolha e **guarde com segurança** a senha da nova chave. O script cria `$HOME/ReiAnix-release-key.jks` (ou reaproveita o arquivo se já existir), grava **quatro segredos criptografados** e uma variável pública do certificado no repositório.
4. **Faça uma cópia de segurança privada da chave .jks, em local diferente do terminal usado, e guarde a senha em um gerenciador seguro.** Se gerar a chave em ambiente temporário (incluindo Codespaces), baixe uma cópia privada antes de encerrar o ambiente. Jamais coloque o arquivo, senha ou base64 em um commit, issue, PR, print ou chat.
5. Confirme em **Settings → Secrets and variables → Actions** que aparecem os seguintes nomes (GitHub não mostra os valores dos segredos):
   - Segredos: `REIANIX_ANDROID_KEYSTORE_B64`, `REIANIX_ANDROID_KEYSTORE_PASSWORD`, `REIANIX_ANDROID_KEY_PASSWORD`, `REIANIX_ANDROID_KEY_ALIAS`.
   - Variável pública: `REIANIX_ANDROID_EXPECTED_CERT_SHA256`.
6. Depois de configurar os segredos, abra **Actions → Build ReiAnix Android APK → Run workflow** e selecione a branch `main`. Esse disparo manual (`workflow_dispatch`) gera e publica o release oficial, exige a chave estável e confere o certificado SHA-256 fixado. Verifique `signing_mode=stable` e `certificate_sha256=...` no resultado do Actions.

É possível passar um caminho explícito para a chave: `bash scripts/setup_release_signing.sh /local/privado/ReiAnix-release-key.jks`. O script não sobrescreve um keystore existente. A variável pública SHA-256 impede a substituição silenciosa por outra chave.

## Builds de prévia e lançamentos oficiais

- Eventos `pull_request` produzem APKs de **prévia** assinados com **Android Debug** (`signing_mode=pr-debug-preview`).
- `push` na `main` também produz um APK de prévia assinado com **Android Debug** (`signing_mode=ci-debug-preview`), sem precisar dos segredos privados. Esse artefato serve para validar a compilação e **não atualiza** uma instalação assinada pela chave oficial.
- Somente `workflow_dispatch` na `main` usa a assinatura **estável** e publica o release oficial. O disparo manual em outra branch é recusado para não expor a chave privada a código não revisado.
- Gradle não aplica mais debug signing silenciosamente à variante release. Em builds locais sem configuração e fora dos dois contextos explícitos de prévia, um `assembleRelease` produz artefato sem assinatura, não um APK oficial instalável.
- Não houve alteração de `applicationId`, configurações do player, biblioteca, SQLite, SAF, artwork ou permissões.

## Migração da instalação atual

Se o celular estiver com um APK assinado em debug, uma nova versão assinada com a chave oficial normalmente **não pode ser instalada como atualização** sobre esse APK. Antes de qualquer desinstalação, exporte um backup pela funcionalidade de backup do ReiAnix e confirme que ele pode ser restaurado. A primeira instalação com a nova chave pode exigir desinstalar a versão anterior; depois, os lançamentos oficiais futuros deverão compartilhar o mesmo certificado.

Não gire a chave por conveniência. Se a chave privada for perdida e não houver backup, você não poderá distribuir atualizações diretas compatíveis com instalações já assinadas por essa chave. **Guarde a chave com mais cuidado que o APK.**

## Como verificar

- No job oficial `Build ReiAnix Android APK`, confirme as etapas `Configure stable Android release signing` e `Verify APK signing certificate and identity`.
- Examine o artefato `reianix-release-metadata.txt`: modo `stable` e o mesmo `certificate_sha256` fixado em `REIANIX_ANDROID_EXPECTED_CERT_SHA256`.
- A opção de release contínuo (`reianix-ci-latest`) só pode ser executada manualmente na `main` e depois de passar pela verificação do certificado.
- Os testes Android Instrumented e os testes Kotlin/JVM **continuam manuais**; este ajuste não instala emuladores nem muda esses workflows.
