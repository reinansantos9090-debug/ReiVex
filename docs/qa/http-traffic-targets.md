# Metas de tráfego HTTP

Em **Configurações avançadas → Transferência HTTP**, é possível configurar
uma meta diária e/ou mensal em MiB. Ambas vêm desligadas. Ao atingir uma
meta, novas transferências cobertas aguardam o próximo dia ou mês em UTC.
Se as duas forem atingidas, vale a data mais distante. Fila retida,
janela semanal, espera individual e Retry-After continuam valendo.

As metas contam os bytes do corpo efetivamente lidos pelo motor HTTP/HTTPS
direto, incluindo WebDAV e Metalink, novas tentativas e bytes depois
descartados. Não medem cabeçalhos, sondagens, consumo geral do Android,
HLS/DASH identificados, torrents, SFTP ou FTPS. Links não classificados
não são sondados para contornar a espera. Downloads que já começaram
continuam e podem ultrapassar a meta; não é um teto rígido.

A contagem fica no aparelho. Se o período estiver parcial (por exemplo
após migração), a interface sinaliza isso e conserva os bytes conhecidos.
Encerramento abrupto pode perder bytes ainda não gravados; indisponibilidade
da contagem é informada e não bloqueia a fila indefinidamente.

O alvo por si só não altera parciais, novas tentativas nem os prazos do
servidor. Um despertar persistente reavalia a fila quando o calendário
permitir. O Android decide quando executar esse trabalho agendado.

Testar em aparelho com arquivos próprios: duas filas, dia e mês juntos,
fila retida, alteração de horário, adesão por Wi-Fi, desativação da meta
e manutenção de um download já em andamento.
