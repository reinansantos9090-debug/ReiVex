# Documentação do ReiVex — índice

Este índice separa o que é **vigente** (descreve o produto/CI atuais e deve ser mantido junto com o código) do que é **histórico** (registro de rodadas passadas; útil como arqueologia, nunca como prova do comportamento atual).

## Vigente

- [ARCHITECTURE.md](ARCHITECTURE.md) — arquitetura atual: shell/navegação, pacotes, fluxos críticos, dados, testes e o resíduo do workspace aposentado.
- [CI-E-RELEASE.md](CI-E-RELEASE.md) — CI canônica (GitHub Actions), modos de assinatura, versionamento/release por tag e configurações do GitHub que só o dono pode fazer.
- [../README.md](../README.md) — visão do produto, build e assinatura.
- [../CHANGELOG.md](../CHANGELOG.md) — histórico de versões entregues.
- `../AGENTS.md` — regras de trabalho no repositório (preservação, áreas críticas, fluxo de PR).

Regra: mudou navegação, módulo, fluxo crítico ou CI? Atualize o documento vigente correspondente **na mesma PR**.

## Histórico (não usar como referência atual)

- `docs/qa/` — registros de rodadas de QA, roadmaps, auditorias e handoffs (inclui material da era GitLab). São retratos do momento em que foram escritos; parte descreve telas/fluxos que já foram aposentados.
- `docs/superpowers/plans/` — planos de rodadas passadas.
- `PLATFORM_IMPLEMENTATION.md` — documento da branch de implementação da época da migração: fala na voz da branch, descreve Projetos/GitHub/Atualizações como entregues (rotas hoje aposentadas) e cita a PR #21 como linha anterior. **Superado** por [ARCHITECTURE.md](ARCHITECTURE.md); mantido apenas como registro.
- `A15_TEST_PLAN.md`, `ACCEPTANCE_MATRIX.md` e demais documentos de rodada nesta pasta — verificar a data/contexto antes de usar; em caso de divergência com os documentos vigentes acima, valem os vigentes e o código.

Nada aqui foi apagado de propósito: histórico se rotula, não se destrói. Se um documento histórico passar a confundir mais do que ajudar, a remoção é decisão do dono, registrada em PR própria.
