# Disponibilidade das peças de torrent

Em um torrent ativo, abra o painel **Disponibilidade das peças**. Ele resume em até 48 faixas as peças anunciadas por pelo menos um par conectado. Não confunda esse indicador com **Peças verificadas**: o primeiro mostra parte do que os pares conectados anunciam, o segundo o que o aparelho já tem. O gráfico não representa os demais participantes do torrent e não descobre pares novos.

A leitura usa o [vetor de disponibilidade do libtorrent](https://libtorrent.org/reference-Torrent_Handle.html#post-piece-availability-piece-availability) e o [contador de pares conectados do estado atual](https://libtorrent.org/reference-Torrent_Status.html). A janela consulta somente em primeiro plano, com intervalo mínimo de três segundos, sem alterar fila ou prioridades. Dados inconsistentes, ausência de pares, semeadura e torrents acima de 65.536 peças não são exibidos como zero medido.

## Verificação física

Com um torrent próprio de teste e pares controlados, compare o gráfico durante o download com **Peças verificadas**. Desconecte o par, observe que a próxima amostra pode ficar indisponível e reabra após voltar ao app. Em semeadura, confirme a indicação de indisponibilidade e confira que o gerente de pares continua acessível. Nenhum endereço de par é exibido no gráfico.
