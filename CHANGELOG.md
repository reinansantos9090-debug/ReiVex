# Changelog

Mudanças visíveis para quem usa o ReiVex, por versão entregue. Formato livre, baseado em [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/): cada release (`vX.Y.Z`, publicada pelo workflow de CI a partir da tag) ganha uma seção com data; o que ainda não foi entregue fica em **Não lançado**.

> Este arquivo foi criado em 2026-12-20 (auditoria 2.0, item C-20). As entradas anteriores a essa data são um resumo retroativo a partir das PRs mergeadas — não são um histórico completo de versões, porque antes disso a distribuição era só por artefato do Actions, sem tags/changelog.

## Não lançado

### Alterado
- CI: o smoke nativo de torrent agora roda em toda execução (antes podia ser pulado silenciosamente em PR com vários commits) e falha o job se for ignorado.
- CI/release: push na `main` ou tag sem os secrets de assinatura agora **falha** o workflow, em vez de produzir um APK debug com job verde. APK debug só sai de execução manual explícita (`allow_debug_preview`).
- CI/release: tag `vX.Y.Z` publica GitHub Release com APK assinado e `SHA256SUMS.txt`; artefatos incluem checksums, o nome do artefato indica o modo de assinatura e a versão do APK carrega a tag/commit.
- Documentação: README e `docs/ARCHITECTURE.md` reescritos para o produto atual; índice em `docs/README.md` separa documentação vigente de registros históricos.

## Histórico retroativo (antes do changelog)

### 2026-12-16 — PR #55
- Correções de identificação e metadados dos downloads (títulos, tamanhos e casos de HLS autenticado tratados nas rodadas #54/#55).

### 2026-12-15 — PR #54
- Ajustes na área de downloads/metadados com testes de regressão dos casos reais.

### 2026-12-13 — PR #53
- Correções pontuais na área de downloads.

### 2026-12-10 — PRs #49 e #50
- Restauração de funcionalidades de download (linha ADM/Seal) e ajustes correlatos.

### 2026-12-09 — PR #48
- Migração do projeto para o GitHub; o GitHub Actions passou a ser a CI do projeto. Histórico anterior é importado e não descreve decisões da linha atual.
