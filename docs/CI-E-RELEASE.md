# CI e release do ReiVex

> Documento vigente (2026-12-20, auditoria 2.0 itens C-21/C-22/C-31/C-32). Descreve a política; a implementação é `.github/workflows/build_apk.yml`.

## CI canônica

**GitHub Actions é a única CI canônica**, via `.github/workflows/build_apk.yml` ("Build ReiVex Android APK"): pull requests, push na `main`, tags `vX.Y.Z` e execução manual (`workflow_dispatch`).

As outras configurações são **legado da migração GitLab → GitHub** (PR #48) e não validam nada:

| Configuração | Estado | Tratamento |
|---|---|---|
| `.gitlab-ci.yml` + `ci/gitlab/` | Configuração ativa no formato, mas o projeto não vive mais no GitLab; os testes que só rodavam lá (offline/smart-player/nearby) foram trazidos para o workflow do GitHub. | Legado. Não remover sem prova de que nenhum espelho/pipeline externo depende dela; remoção é PR própria com decisão do dono. |
| `.circleci/config.yml` | **Desativada no próprio arquivo** (`when: false`, com comentário de que o GitLab era o único builder) e apontando para branch antiga. | Morta comprovada pelo conteúdo. Candidata a remoção em PR própria; mantida por ora apenas como registro. |
| `.github/workflows/kotlin_jvm_tests.yml` | Manual, duplica um subconjunto da suíte JVM do workflow principal (sem JS/scripts/torrent/resumo) e usa runner não fixado. | Redundante. Recomendado aposentar (remover ou deixar de usar) para não haver dúvida sobre qual resultado vale; o workflow principal já roda a suíte completa. |
| `.github/workflows/cleanup_old_runs.yml` | Manual; mantém 50 runs mas apaga **todos** os artefatos, inclusive APKs recentes ainda em teste. | Usar com extrema cautela (artefatos já expiram por retenção). Endurecimento recomendado: apagar só artefatos antigos/dos runs removidos e exigir confirmação digitada. |

Actions de terceiros são fixadas por **SHA completo de commit** (com a versão em comentário) no workflow principal; atualizações devem vir por PR revisada (Dependabot, quando habilitado pelo agente de dependências, propõe os bumps). Não volte a usar tags móveis (`@v4`) — uma tag pode ser reapontada para código não revisado justamente no job que detém a chave de release.

## O que a CI roda (antes do APK)

1. Testes JS de captura (`node --test android/app/src/test/js/*.test.cjs`).
2. Testes de script: offline, smart-player e nearby (`scripts/test-*.mjs`, `scripts/test_reivex_nearby.py`) — antes só no GitLab legado.
3. **Smoke nativo de torrent em toda execução**, com todas as classes nativas (`*Native*` + loopback), baixando o jlibtorrent Linux com verificação SHA-256. Se o smoke for pulado/vazio, o job **falha** — nunca passa silenciosamente. (Antes ele dependia de `git diff HEAD^1 HEAD` e sumia em PR com vários commits.)
4. Suíte JVM completa (`:app:testDebugUnitTest`) com gate de resumo; relatórios de teste são enviados como artefato mesmo em falha.
5. Build do APK do modo de assinatura selecionado, verificação de pacote/launcher/assinatura e `SHA256SUMS.txt`.

Limite conhecido: não há testes instrumentados/UI/E2E. Verde na CI ≠ app funcionando no aparelho; teste o APK da PR no dispositivo (ver [ARCHITECTURE.md](ARCHITECTURE.md#testes)).

## Modos de assinatura

| Modo | Quando | APK |
|---|---|---|
| `pr_preview` | Pull request | Variante release com chave debug temporária. Só para teste; não instala sobre a produção. |
| `release` | Push na `main`, tag `vX.Y.Z` ou manual, **com os 5 valores de assinatura configurados** | Assinado com a chave de produção; fingerprint SHA-256 conferido antes e depois do build. |
| `debug_preview` | **Somente** execução manual com `allow_debug_preview=true` e nenhum valor de assinatura | Debug, rotulado como tal no nome do artefato e no resumo. |

Regras que não mudam:

- **Sem secrets, push na `main`/tag falha o workflow.** Não existe mais fallback debug verde silencioso.
- Assinatura parcial (alguns valores presentes, outros não) é erro.
- Fingerprint divergente é erro.
- Senhas de assinatura nunca vão para `$GITHUB_ENV`; são passadas só ao passo de build que as usa. A chave temporária é removida ao final (`always()`).
- O nome do artefato carrega o modo (`ReiVex-<modo>-APK-<run>`): preview nunca se disfarça de release.

## Versionamento e release

- `versionCode` é monotônico e sobrevive a re-runs: `run_number * 10 + run_attempt`.
- `versionName`: na tag, `<versão da tag>+<commit curto>.<run>.<attempt>`; fora da tag, `0.2.1+<commit curto>.<run>.<attempt>` (debug: `0.2.1-debug+...`). Dá para responder "qual build está no celular" pelo nome da versão.
- **Release é por tag `vX.Y.Z`**: o workflow valida o formato, exige assinatura de produção, publica GitHub Release com o APK e `SHA256SUMS.txt`. Artefato do Actions é distribuição temporária (retenção: 90 dias release/preview, 14 dias debug e relatórios de teste); a Release é o registro durável.
- Antes de taguear: atualize o [CHANGELOG.md](../CHANGELOG.md) (mova "Não lançado" para a versão com data).

## Configurações que só o dono pode fazer no GitHub (C-10/C-13/C-14)

Estas não são corrigíveis por arquivo no repositório; ficam registradas aqui para não se perderem. Nada disso foi tentado pela automação.

1. **Branch protection / required checks (C-10)** — em Settings → Branches/Rulesets da `main`: exigir PR, exigir o check do job `build` de `build_apk.yml` verde para merge, bloquear push direto e force-push. Hoje o workflow roda em PR e push, mas **não é comprovável** (pela API de leitura disponível) que um merge vermelho seja bloqueado; push direto só é detectado depois do fato.
2. **PR #21 (C-13)** — aberta desde 2026-11-18, conflitante (+3.833/−108.104 linhas, 443 arquivos). A revisão de 2026-12-15 concluiu que as melhorias dela já existem na `main` e recomendou fechar sem merge. Fechar é decisão do dono; não tentar rebase/salvamento em bloco.
3. **Tamanho/ritmo de PR (C-14)** — recomendação de processo, sem gate automático: teto prático de ~400 linhas de `main` por PR (migrações/restores explicitamente rotulados são exceção), separar restore de ajuste, e comentário-resumo ao fechar PR relevante sem merge. O autor é único; required checks (item 1) são a rede que substitui o segundo revisor.
4. **Secrets de assinatura** — confirmar que os 5 valores (`REIVEX_ANDROID_KEYSTORE_B64`, senhas, alias e a variável de fingerprint) estão configurados e que existe backup offline da keystore. Sem isso, a `main` agora falha (por desenho) em vez de gerar debug.
