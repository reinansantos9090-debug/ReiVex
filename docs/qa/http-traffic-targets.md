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
não são sondados para contornar a espera. Por padrão, downloads que já
começaram continuam e podem ultrapassar a meta; não é um teto rígido.

A contagem fica no aparelho. Se o período estiver parcial (por exemplo
após migração), a interface sinaliza isso e conserva os bytes conhecidos.
Encerramento abrupto pode perder bytes ainda não gravados; indisponibilidade
da contagem é informada e não bloqueia a fila indefinidamente.

Sem a opção de adiamento em andamento, a meta não altera parciais.
Novas tentativas e os prazos do servidor permanecem protegidos. Um despertar persistente reavalia a fila quando o calendário
permitir. O Android decide quando executar esse trabalho agendado.

Testar em aparelho com arquivos próprios: duas filas, dia e mês juntos,
fila retida, alteração de horário, adesão por Wi-Fi, desativação da meta
e manutenção de um download já em andamento.

## Adiamento opcional de HTTP em andamento

Desativada por padrão, a opção vale somente para um fluxo HTTP direto em
armazenamento local, com resposta 206 até o fim conhecido e ETag forte.
Ao atingir a meta, o motor sincroniza o prefixo do arquivo, confere se
origem e destino ainda pertencem à mesma tentativa e devolve a tarefa
à fila até a janela UTC permitir. Pausa manual continua manual. O prazo
de nova tentativa já informado pelo servidor é preservado. Não se aplica
a partes paralelas, mídia adaptativa, reprodução progressiva, WebDAV,
Metalink, SFTP, FTPS, torrents ou pastas remotas.

É uma meta, não um teto de bytes. O motor só verifica no próximo ponto
de controle, sem consultar cabeçalhos ou o banco de dados por bloco.
Transferências não incluídas, buffers e bytes em andamento podem fazer
a contagem superar a meta. Confirmar rotina de reinício e rede real no
aparelho, além da integridade de um arquivo conhecido após pausa e retomada.
