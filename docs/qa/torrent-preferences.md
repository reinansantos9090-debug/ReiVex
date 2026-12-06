# Configurações avançadas de torrent

A tela segue os grupos de referência: Downloads, Semeadura, Armazenamento, Monitoramento, Limites de conexões, Descoberta e transporte, Criptografia e Portas. As preferências anteriores de DHT e os limites de download e envio são reaproveitados. Semeadura, pasta monitorada, exclusão de descritores e mapeamento no roteador permanecem desligados por padrão.

- **Transferências:** o interruptor de download não desativa semeaduras já verificadas; desligar o módulo todo também para a semeadura. Os rastreadores adicionados pelo usuário são opcionais e não são aplicados a torrents privados. Em magnet, só são anexados depois de confirmar os metadados, para não anunciar um torrent privado a um rastreador extra. Um magnet sem metadados pode precisar de um rastreador do próprio link ou DHT.
- **Semeadura:** usa a cópia local verificada. Limites de proporção e tempo valem por torrent e são acompanhados durante o envio. Os limites são verificados a cada segundo, e o Android pode pausar/reagendar o trabalho em segundo plano. A velocidade global é dividida pelos slots de semeadura configurados para não exceder o ajuste. O arquivo exportado não é apagado ao remover a tarefa. A cópia interna revertível é removida após exportação e fim da semeadura.
- **Armazenamento e pasta monitorada:** seleção pelo Storage Access Framework, sem permissão geral de arquivos. A raiz pública Downloads pode estar bloqueada no seletor a partir do Android 11; escolha uma subpasta. A importação verifica arquivos .torrent da pasta selecionada, usa deduplicação e só remove o original se a remoção foi confirmada, a importação foi agendada e o provedor ainda identifica a mesma versão do descritor. A varredura é periódica, não instantânea, e pode atrasar em segundo plano. Ela não entra em outras subpastas.
- **Rede:** há uma única sessão nativa, com limite global e limites e slots por torrent. IPv4/IPv6 utilizam porta aleatória ou a faixa escolhida, sem recorrer a uma porta fora da faixa. A aceitação de conexões de entrada é independente das opções de criptografia. O modo anônimo reduz identificadores, mas não esconde o endereço IP; LSD e mapeamentos de portas ficam inativos nesse modo. Novas configurações de rede são aplicadas ao abrir a próxima transferência ou semeadura. UPnP/NAT-PMP dependem da rede e do roteador.

## Validação física pendente (Galaxy A15)

1. Altere as opções e reabra o app para verificar a persistência.
2. Use um torrent local autorizado. Verifique a fila, pausa, reativação, limites de conexão e a conclusão da exportação manual ou na pasta escolhida.
3. Com dois torrents concluídos e um par local, compare o número de semeaduras com o limite, reduza o tempo/proporção e confirme que o envio para. Desligue o módulo e verifique que não há mais P2P.
4. Coloque arquivos válidos, duplicados e inválidos na subpasta monitorada. O app só deve remover descritores recém-importados com a opção explícita de remoção ativa. Verifique também o caso de permissão revogada.
5. Compare porta aleatória, faixa de portas, criptografia por direção e descoberta de pares em rede compatível. Não confunda criptografia de transporte com anonimato.
