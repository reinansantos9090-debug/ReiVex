# ReiVex: evolução modular

Esta branch é a única linha de implementação aprovada para P0, P1 e P2. Não altera o identificador `com.reivex.browser` nem as chaves da fila existente. Sem merge automático e sem assistente de IA.

## P0: primeira validação

- Início adaptativo com dados locais reais, cartões configuráveis e rotas para os módulos entregues. Intents de navegador e Downloads continuam nas Activities existentes.
- Projetos, tarefas, notas, documentos e links usam banco SQLite separado e não recriam o banco de Downloads.
- Downloads: pasta via SAF com concessão persistente, hash opcional no diálogo, velocidade/tempo estimado quando medidos, ações em arquivos concluídos e histórico sem exclusão implícita do arquivo.
- Navegador: buscas configuráveis, abas/reabertura, favoritos e histórico, sem substituir o motor de transferência.
- As cores da plataforma seguem o fundo escuro e o roxo da referência; no celular não se comprimem painéis de desktop.
- O Node fixture do HLS agora fornece as APIs de DOM necessárias. As etapas do APK e testes focados validam o commit do candidato; não equivalem a instalação no Galaxy A15.
- A PR #21 continua sendo uma linha anterior independente. Não foi mesclada, duplicada em bloco ou considerada parte da main.

## Próximas integrações na mesma PR

- Concluir isolamento de sessão WebView, controles de permissões e preservar associação de credenciais de downloads.
- GitHub via APIs oficiais e GitHub App configurado, atividades e atualização por fonte; sem ação remota automática de escrita.
- Organização avançada, backup/restauração com confirmação, busca e exportação. Sincronização remota permanece condicionada a uma infraestrutura explicitamente escolhida.

As verificações no A15, assinatura estável e GitHub App real devem constar separadamente no relatório final.
