# Lista de bloqueio para pares BitTorrent

Em **Configurações → Downloads e Torrents → Configurações de torrent**,
escolha **Importar lista de IPs**. O seletor solicita um arquivo local
e lê até 512 KiB de texto UTF-8, um endereço IPv4/IPv6, intervalo
inclusivo ou prefixo CIDR por linha. Linhas em branco e comentários
`#` são aceitos. O app mostra a contagem de faixas após unir
sobreposições e só substitui a lista depois da confirmação. Um erro
ao ler, validar ou gravar não substitui a lista configurada. A ação
**Remover lista salva** não apaga o arquivo escolhido.

A configuração entra em vigor na próxima **nova sessão** BitTorrent.
A sessão pode continuar ativa enquanto houver download ou semeadura;
salvar uma lista não derruba conexões abertas. O filtro do motor
vale para conexões de pares. Não é um firewall para rastreadores,
DHT, o navegador ou outros aplicativos. Uma lista salva ilegível
impede iniciar a nova sessão até substituição ou remoção.

## Verificação

- Fixtures de endereços numéricos, faixas, limites e importação
  inválida sem substituição.
- Fixture do motor libtorrent fixado: instala o filtro antes da
  criação da sessão e rejeita um par de loopback sem aceitar conexão.
- No Galaxy A15, conferir importação pelo seletor Android, recusa de
  arquivo inválido, preservação após reinício e diferença entre
  sessões atuais e novas. Não usar endereços de terceiros para
  provocar conexões durante esse teste.
