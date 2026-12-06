# Prévia de ZIP remoto

Em **Ferramentas → Prévia de ZIP remoto** (Android 8 ou superior), cole um link HTTPS direto e selecione **Consultar conteúdo**. A lista mostra nomes, tamanhos declarados no índice, pastas e indicação de criptografia. Não abre, salva, extrai, verifica o conteúdo dos arquivos internos ou cria uma tarefa na fila. Para links de páginas, redirecionamentos ou servidores que exigem autenticação, continue usando o navegador e o fluxo normal de download.

## Contrato da consulta

- Não consulta automaticamente, segue redirecionamentos, aceita credenciais na autoridade da URL, reutiliza cookies, envia autenticação ou utiliza servidor intermediário. Não persiste nem registra a URL digitada.
- Solicita os últimos 65.557 bytes por HTTP Range com `Accept-Encoding: identity`. Arquivos menores cabem inteiramente nessa faixa. Não usa HEAD nem aceita fallback para uma resposta integral HTTP 200.
- Aceita somente HTTP 206 com uma faixa exata, total conhecido, corpo com comprimento esperado, uma ETag forte e resposta sem compressão. Se faltar parte do diretório central, solicita apenas os bytes faltantes com `If-Match` e confere novamente a ETag e o total. Uma alteração ou resposta incompatível cancela a prévia sem reaproveitar metadados de versões diferentes.
- No máximo duas consultas e 65.557 bytes mais até 2 MiB de dados aceitos. O analisador ZIP existente limita a lista a 1.500 entradas e rejeita ZIP64, arquivos de múltiplos volumes e índices inválidos. Não descomprime dados nem lê entradas individualmente. Voltar ou cancelar interrompe a solicitação em andamento. A validação TLS padrão permanece ativa.

## Validação

Os testes JVM usam ZIPs reais gerados no teste e simulam respostas HTTP, incluindo faixas parciais, alteração de ETag/total, cancelamento, corpo truncado ou excedente, codificação incompatível e recusa de respostas inteiras/redirects. Para verificar em aparelho: testar um ZIP pequeno, um com índice maior que 65.557 bytes, um link que redireciona, um servidor que ignora a faixa e o cancelamento em conexão lenta.

Referências: [HTTP Range](https://www.rfc-editor.org/rfc/rfc9110.html#name-range-requests), [condição If-Match](https://www.rfc-editor.org/rfc/rfc9110.html#name-if-match), [estrutura ZIP](https://pkware.cachefly.net/webdocs/casestudies/APPNOTE.TXT).
