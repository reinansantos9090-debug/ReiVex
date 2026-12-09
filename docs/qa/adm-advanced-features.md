# Comparação de recursos avançados com o ADM

Referências: [site do desenvolvedor](https://advancedapp.kz/) e
[listagem do ADM no Google Play](https://play.google.com/store/apps/details?id=com.dv.adm&hl=en).
Os números anunciados variam entre as duas páginas; isso não substitui medição.

- O ReiVex já oferecia downloads em segundo plano com retomada, agendamento e
  filas independentes, limites por arquivo e domínio, restrições de Wi-Fi e
  bateria, notificações, importação em lote e captura de links.
- A fila HTTP oferece agora de um a cinco arquivos simultâneos, tanto na
  configuração global como no teto opcional de cada fila. O padrão global
  permanece em dois; um teto por fila não excede o teto global, e a quantidade
  de conexões por arquivo continua separada.
- Em **Configurações → Downloads e torrents → Rede e limites**, Wi-Fi e dados
  móveis têm limites compartilhados de velocidade independentes. O menor
  limite ativo vale junto com os limites total e de segundo plano, sem
  desativar limites por arquivo, fila ou domínio. Sem limite adicional por
  padrão. Uma VPN que não informe o transporte subjacente, ou uma leitura de
  rede temporariamente indisponível, usa o menor dos limites de rede
  configurados. Aplica-se à vazão do motor HTTP do ReiVex, não ao navegador
  nem a torrents. Não muda a rede usada pelo Android nem cria transferências.
  Os dois limites de rede são preferências locais e não modificam o preset
  portátil de desempenho v1.
- O nível mínimo de bateria das transferências HTTP ficou ajustável entre
  10% e 50%. As instalações existentes mantêm 20% como padrão. A regra
  continua opcional e não bloqueia por bateria baixa enquanto o aparelho
  está carregando.
- O navegador normal permite configurar um User-Agent próprio por perfil
  em **Visualização de sites**. Vale na próxima navegação ou recarga,
  inclusive para recursos que o WebView carregar para as páginas daquele
  perfil. Não substitui o User-Agent do motor de transferências, não
  altera a sessão privada e pode ser restaurado ao padrão.

## Verificações no aparelho

1. Global em cinco, seis links HTTP lentos da mesma ou de várias filas,
   preferencialmente de um servidor de teste autorizado: cinco ativos e
   o sexto aguardando. Reduza o teto de uma fila; as transferências em
   andamento não se reiniciam, e novas admissões respeitam o teto.
2. Defina limites distintos para Wi-Fi e rede móvel. Troque de rede durante
   um download, depois vá para segundo plano. Confira que o limite menor
   passa a valer quando a fila reavalia o estado e que a retomada, quando
   necessária, não corrompe o arquivo. Repita com VPN e ambos os limites
   desligados como controle.
3. Defina um nível mínimo acima da carga atual, com o aparelho desconectado.
   Confira se os downloads HTTP aguardam. Conecte o carregador, ou reduza
   o limiar ao valor atual, e confira a retomada.
4. Não interprete mais transferências simultâneas como ganho garantido.
   Compare sob mesma rede e servidor e registre memória e erros de E/S.
