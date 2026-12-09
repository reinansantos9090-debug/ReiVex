# Proxy explícito de transferências

Configurações → Downloads e torrents → Rede e limites → Proxy dos
downloads. Escolha Geral ou um perfil, protocolo, endereço e porta,
ative e salve. Desativado por padrão. Precedência na fila: regra
explícita do site no perfil correspondente, configuração própria
do perfil, depois ajuste geral. Desligar regra de perfil volta à
herança geral. Configuração ilegível de rota exigida falha fechada.

- **HTTP:** encaminha arquivos HTTP(S) sem credenciais de proxy. Se
  configurado com Basic, só usa a senha após desafio real em CONNECT
  de HTTPS. A comunicação inicial com um proxy HTTP não usa TLS.
- **HTTPS:** conexão TLS até o proxy, com cadeia e nome verificados,
  seguida de CONNECT. Basic opcional após desafio real. A camada TLS
  da origem HTTPS continua separada e validada. Proxies HTTPS que
  não aceitam CONNECT ou requerem outro método de autenticação não
  são suportados.
- **SOCKS4/4a:** IPv4 ou nomes resolvidos pelo proxy. Identificador
  opcional, sem senha; não aceita IPv6 literal.
- **SOCKS5:** IPv4/IPv6 e nomes resolvidos pelo proxy; sem autenticação
  ou usuário/senha RFC 1929. SOCKS4/5 não cifram sua negociação e
  usuário/senha SOCKS5 só deve ser usado em rede e proxy confiáveis.

O teste em Configurações usa a rota salva, solicita um endereço HTTPS
sem credenciais, consulta HEAD uma vez, não lê corpo, não segue
redirecionamentos e não usa a sessão de navegação. Não é teste de
WebView ou P2P nem garantia de velocidade.

A rota da tentativa é fixa para conexão inicial, redirecionamentos e
faixas, inclusive manifestos, faixas, chaves compatíveis e segmentos
de HLS/DASH. O Metalink usa a mesma política por tentativa e ao
trocar de espelho. WebDAV usa a configuração geral para navegação,
cópia direta e fila, sem afrouxar a região autorizada e sem permitir
redirecionamentos. A inspeção opcional no editor aguarda o início da
transferência quando uma política de proxy for aplicável; não consulta
a origem diretamente sob uma regra escolhida.

A configuração não altera o WebView, sessão privada, SFTP/FTPS,
Checar link ou outros utilitários. O ProxyController do AndroidX
é global ao processo, não permite separar perfis. Não se aplica
um proxy global para simular isolamento. A exigência opcional de
proxy do P2P **bloqueia sessões diretas**, mas não é transporte
BitTorrent por proxy. O proxy não é VPN nem ferramenta de anonimato.

Senha e rota ficam cifradas no aparelho e não entram em relatórios,
Fila, backups portáveis ou logs. Senha omitida em edição só pode
ser preservada se protocolo, endereço, porta e usuário coincidirem.
Excluir um perfil também limpa sua configuração privada de proxy.

## Verificações

- JVM/loopback: SOCKS5 em transferência HTTP real com nome entregue
  ao proxy; HTTPS de origem em túnel TLS ao proxy com certificados
  distintos e verificação de nome; Basic HTTP somente no CONNECT,
  recusa de HTTP autenticado, autonomia das origens em redirecionamento
  e negociação SOCKS4a/SOCKS5. Não equivale a certificar o Conscrypt
  do dispositivo Android.
- No Android: repetir com destinos e proxy autorizados, conferir
  certificados/autenticação, HTTP com e sem faixas, HLS/DASH incluindo
  segmentos em outro host permitido, WebDAV PROPFIND e download,
  Metalink com espelhos, e a falha sem caminho direto se o proxy cair.
- Conferir que origens nunca recebem `Proxy-Authorization`. Mudar
  protocolo/usuário exige nova senha. Testar perfis distintos e
  sessão privada via configuração de rede própria do Android.
