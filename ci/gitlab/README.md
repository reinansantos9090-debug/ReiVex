# CI/CD do ReiVex no GitLab

A pipeline compila o APK Android de teste arm64-v8a, sem publicação de releases, sem emulador e sem uso de chaves de produção. Preserva applicationId com.reivex.browser, dependências, FFmpeg, libtorrent, filtro do navegador e código nativo existentes.

- Toolchain do projeto: Java 17, Gradle 8.11.1, AGP 8.10.1, Android SDK 36, NDK 28.0.13004108 e CMake 3.22.1. Os arquivos baixados de Gradle e command-line tools são verificados com SHA-256 oficial.
- Cache separado de SDK, NDK e Gradle; o primeiro build pode demorar mais. O tempo e a eficácia do cache dependem do runner.
- Builds automáticos em MRs e na branch padrão; também disponíveis por Build > Pipelines > New pipeline. Evita pipelines de push duplicadas em branches de trabalho.
- APK com as opções compactas já usadas no workflow original. Sem mudança de versionamento do app; a identidade exata do commit fica em commit.txt.
- Os workflows GitHub originais e as suítes de testes permanecem intactos. Esta pipeline é exclusiva para gerar APK de teste e verificar o pacote, manifesto, assinatura, bibliotecas arm64 e integridade; não certifica a suíte JVM.
- Em Build > Pipelines, abra a execução bem-sucedida e o job android_debug; baixe os artefatos (14 dias), extraia ci-output/ReiVex-debug.apk e instale.
- A assinatura é debug, podendo mudar entre runners. Não desinstale uma versão existente sem preservar seus dados; um APK debug não substitui um release com outro certificado.
- Se não houver pipeline na branch padrão antes do merge, abra a MR que contém .gitlab-ci.yml ou inicie manualmente na branch de origem. A verificação de identidade e disponibilidade de runners GitLab são pré-requisitos externos.
