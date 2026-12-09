# Pausar downloads por servidor

Na Central da fila, escolha uma fila específica e abra **Ações em lote →
Pausar por servidor**. O seletor lista apenas servidores dos downloads
elegíveis exibidos quando ele foi aberto, considerando o filtro de estado.
Escolher um servidor não altera a fila até tocar em **Pausar**.

A escolha usa o domínio exato e normalizado do endereço HTTP(S) original.
Portas diferentes e HTTP/HTTPS do mesmo domínio ficam juntos; subdomínios são
separados. Não tenta descobrir a origem final de redirecionamentos, partes
de vídeo ou espelhos. Não inclui sessões vinculadas ao navegador, tarefas
legadas sem origem demonstrável, cabeçalhos próprios, WebDAV, transmissões
já identificadas, Metalink ou endereços IPv6. A tela não mostra URL, query,
caminho, credenciais ou cookies. Nenhum dado é enviado.

Somente as tarefas exibidas na confirmação são consideradas. O controle
normal de pausa revalida, dentro da transação de cada download, o estado, a
fila, a geração e a identidade da solicitação. Ignora registros novos ou
que mudaram de fila/origem, arquivos em finalização e transferências já
pausadas. Não apaga arquivos, não zera esperas/horários e não retoma
download algum. Cada transferência é processada individualmente: a interface
separa pausas confirmadas, itens sem mudança e falhas.

## Validação

- Testes de política: domínio exato, esquema e credenciais, lista limitada,
  mudanças de tarefa e o resultado do lote.
- Teste SQLite: mantém o arquivo parcial e os horários; ignora itens de outra
  fila, recém-chegados, finalizando ou cuja solicitação foi trocada antes
  da confirmação.
- Em aparelho físico: testar a seleção na fila Padrão e em outra fila,
  com filtro de estado ativo, e conferir a interrupção de uma transferência
  real e a posterior retomada manual.
