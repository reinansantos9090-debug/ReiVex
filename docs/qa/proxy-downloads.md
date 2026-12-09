# Proxy explícito de downloads HTTP(S)

Em Configurações → Downloads e torrents → Rede e limites → Proxy dos
downloads, informe servidor/IP e porta. Ative e salve. A opção está
desativada por padrão. Aceita proxy HTTP, sem autenticação para
arquivos HTTP(S) ou com usuário/senha **Basic** somente para o túnel
`CONNECT` de um arquivo HTTPS. O trânsito entre o app e o servidor
proxy HTTP não é TLS durante o estabelecimento do túnel: use somente
um proxy confiável. Não se trata de VPN ou anonimato.

| Abrangência | Comportamento |
|---|---|
| Arquivo direto HTTP(S), sem vínculo com perfil de navegação | Usa o proxy explícito; todas as faixas e todos os redirecionamentos aceitos usam a mesma rota durante a tentativa. |
| Proxy autenticado + URL HTTP ou redirecionamento para HTTP | Falha antes de enviar a requisição desse destino; não envia credenciais de proxy num GET e não abre uma conexão direta. |
| HLS/DASH, Metalink, WebDAV, torrent, tarefas vinculadas ao perfil, navegador, Checar link | Conservam o fluxo e a rota próprios; não recebem os dados do proxy. |
| Link que era oferecido como arquivo direto, mas devolve um manifesto | Faz a primeira requisição pela rota escolhida e para com explicação ao identificar o manifesto; não segue os segmentos direto. |
| Sondagem opcional no editor de arquivo compatível | Fica adiada até o início da transferência, sem tentar obter metadados fora da rota selecionada. Dados já informados podem aparecer. |

A rota é imutável por tentativa. Novas configurações só valem na
próxima tentativa, incluindo retomadas; editar durante uma transferência
não redireciona as conexões dela. Recusa de autenticação é registrada
diferentemente de erro DNS do proxy e não aciona saída direta. A mesma
validação TLS do motor continua obrigatória. A origem nunca recebe
`Proxy-Authorization`: o cliente só o acrescenta no CONNECT após uma
resposta real do proxy configurado. Não instala um autenticador global
nem altera a configuração de rede de outros aplicativos.

Configuração e credenciais são cifradas no armazenamento privado com o
Keystore. Não entram em arquivos portáteis, fila, relatórios ou segredos
da origem. Salvar um novo servidor ou usuário autenticado exige a senha
dele; campo vazio só conserva a senha do mesmo servidor/porta/usuário.
Limpar dados desliga a rota e apaga sua configuração no ReiVex. Não há
SOCKS, autenticação Digest/NTLM nem conexão TLS *até o proxy* nesta
implementação.

## Verificação física pendente

1. Em rede de teste, configure seu proxy HTTP autorizado sem login.
   Baixe arquivo próprio, inclusive um que aceite faixas e outro com
   redirecionamento aprovado. Confirme bytes/hash e observe o proxy.
2. Em proxy autorizado que exige Basic para HTTPS, teste senha correta,
   recusa, URL HTTP e redirecionamento HTTPS→HTTP. Compare os cabeçalhos
   de CONNECT e da requisição de origem. Confirme que não há conexão
   direta após erro e que os bytes parciais permanecem.
3. Teste DNS do proxy indisponível e retomada após restabelecer, trocar
   configuração no meio de uma tarefa e limpar a configuração.
4. Abra um perfil isolado do navegador, WebDAV, torrent e manifesto
   conhecido: a configuração dos arquivos diretos não deve ser reutilizada.
