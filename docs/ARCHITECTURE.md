# Arquitetura do ReiVex

> Documento vigente (reescrito em 2026-12-20, auditoria 2.0 item C-20, a partir do código da `main` em `706bc04`). Se este documento divergir do código, o código vence — e corrija este documento na mesma PR que mudar navegação, módulos ou fluxos críticos. Registros antigos estão indexados como históricos em [README.md](README.md) desta pasta.

## Visão geral

ReiVex (`com.reivex.browser`) é um navegador Android com gerenciador de downloads avançado, biblioteca de mídia/player, arquivos, torrent e transferência local. Projeto Android único em `android/`, módulos Gradle `:app` e `:browser-filter` (filtro de anúncios nativo vendorizado; ver `android/browser-filter/UPSTREAM.md`). Kotlin + Jetpack Compose/Material3, `minSdk 24`, `compileSdk/targetSdk 36`, release somente `arm64-v8a` com R8/shrink.

## Entrada e navegação

- A shell atual é `ReiVexHomeActivity` (pacote `dashboard`), com 5 rotas primárias e dezenas de destinos-ferramenta. Não é mais o desenho antigo de "duas superfícies" (`DownloadBrowserActivity` + `DownloadsActivity`) que este documento descrevia antes.
- `DownloadBrowserActivity` (pacote `downloads`) continua sendo a tela central do navegador/download e o maior arquivo do projeto — mudanças nela têm raio de impacto grande; prefira extrações pequenas e testadas a reescritas.
- Rotas aposentadas (`PROJECTS`, `GITHUB`, `UPDATES`, `LEGACY*`, `SEARCH`, `CUSTOMIZE`) são redirecionadas para Downloads (`visibleDownloadRoute`, com teste de navegação). As telas correspondentes (`GithubScreen`, `ProjectsScreen`, `UpdatesScreen`, `BackupScreen`, busca global) seguem compiladas mas **inalcançáveis**; dados de projetos continuam no backup. Reativar ou remover esse resíduo é decisão do dono registrada na auditoria (C-19) — não "conserte" essas telas como se fossem produto vigente.

## Pacotes principais (`android/app/src/main`)

| Pacote | Papel |
|---|---|
| `downloads` | Núcleo: navegador, fila, engine HTTP/HLS/DASH, captura de mídia, stores, telas de download/transferência e configurações. É ~53% dos arquivos de `main` e o caminho quente do projeto. |
| `torrent` | Engine/fila torrent sobre jlibtorrent (libtorrent nativo), busca e seleção de arquivos. |
| `medialibrary` | Biblioteca de mídia local e player (Media3). |
| `filehub` | Arquivos locais e remotos (WebDAV/SFTP e afins). |
| `offline` | Páginas salvas para leitura offline. |
| `nearby` | Transferência de arquivos entre dispositivos na rede local. |
| `settings` / `profiles` | Configurações da plataforma e perfis de conexão/download. |
| `credentials` | Cofre de credenciais/cookies por link, criptografado com chave do Android Keystore. |
| `portability` | Backup/restauração e exportação de dados do app. |
| `feeds`, `subtitles`, `archives`, `editor`, `widgets`, `overlay`, `proxy`, `dashboard`, `ui` | Funcionalidades e infraestrutura de suporte (feeds, legendas, arquivos compactados, editor, widgets, overlay, proxy, shell e tema/componentes). |
| `github`, `projects`, `updates` | Resíduo do workspace aposentado (ver acima): sem rota ativa. |

## Fluxos críticos

- **Download HTTP/HLS/DASH**: captura no navegador → oferta inteligente (link, nome, tamanho, sessão) → fila persistente (pausa/retomada/retry) → engine com partes/conexões configuráveis → arquivo em `Download/ReiVex` ou pasta concedida via SAF. Cookies/autenticação por link ficam no cofre (`credentials`), nunca em texto puro.
- **Torrent**: magnet/arquivo `.torrent` → fila torrent → engine nativa jlibtorrent; o smoke nativo roda em toda execução da CI (ver [CI-E-RELEASE.md](CI-E-RELEASE.md)).
- **Mídia**: downloads e arquivos locais são indexados pela biblioteca e reproduzidos no player Media3; remux/media-info usam FFmpegKit.
- **Atualização do app**: APK assinado entregue por artefato do Actions (PR/main) ou GitHub Release (tag `vX.Y.Z`); a identidade de assinatura de produção é única e verificada por fingerprint na CI.

## Dados

- Banco SQLite próprio de downloads/fila e preferências privadas do app; não compartilha banco nem assinatura com o ReiAnix.
- Segredos de download (cookies/credenciais) são criptografados com chave do Android Keystore; a recuperação de chave invalidada é uma área sensível conhecida (auditoria C-04) — trate mudanças aí com testes específicos.

## Testes

- Suíte JVM extensa (JUnit 4 + Robolectric) em `android/app/src/test`, testes JS de captura em `src/test/js`, e testes de script (offline/smart-player/nearby) — todos rodam na CI canônica antes do APK.
- **Não há testes instrumentados/UI/E2E** (`androidTest` inexistente): um APK de PR verde prova compilação (Kotlin/Compose/R8), empacotamento arm64, identidade/launcher, assinatura do modo indicado e a suíte JVM/JS naquele commit. Não prova instalação sobre a versão de produção, abertura sem crash, WebView real, SAF/permissões, notificações/foreground service, WorkManager, reprodução Media3 nem libs nativas em runtime. Isso continua exigindo teste manual no aparelho.

## CI e release

GitHub Actions (`.github/workflows/build_apk.yml`) é a única CI canônica; GitLab/CircleCI são legado. Política completa, modos de assinatura, versionamento e configurações que só o dono pode fazer no GitHub: [CI-E-RELEASE.md](CI-E-RELEASE.md).
