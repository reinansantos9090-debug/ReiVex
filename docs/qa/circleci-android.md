# APK Android: retorno ao GitLab CI

O GitLab CI é o único serviço de compilação do ReiVex. Na MR !5, um push
na branch `feat/approved-interface-redesign` inicia o pipeline de merge request.
Não dispare um pipeline manual para o mesmo commit. O workflow do CircleCI
fica desativado na configuração mesmo se chegar um evento atrasado; desative
também o gatilho correspondente no CircleCI e o webhook no GitLab.

Na MR, abra o pipeline do commit e o job **android_debug**. Em **Artifacts**,
baixe `ci-output/ReiVex-debug.apk`. O diretório inclui `commit.txt`,
`SHA256SUMS.txt`, metadados e dados do certificado. O APK ARM64 de teste
só é publicado depois de passar pelos testes e pelas verificações de manifesto,
assinatura e bibliotecas nativas. Não é assinado com a chave de produção.
Se o Android recusar a atualização por certificado incompatível, não desinstale
o aplicativo nem limpe os dados sem antes fazer backup.

A etapa reutiliza caches de SDK, NDK, Gradle e ferramentas de teste verificadas.
Caches não contêm APKs nem chaves. O runner Ubuntu 24.04 fornece a glibc
necessária ao jlibtorrent Linux, usado nos testes JVM de torrent. O job
continua executando os testes JVM, JavaScript, TLS e libtorrent em loopback.
Os resultados JVM aparecem no GitLab quando o relatório é produzido.
