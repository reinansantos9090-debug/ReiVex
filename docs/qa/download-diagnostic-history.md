# Diagnóstico exportável de transferências

O relatório de diagnóstico v2 mantém o resumo da transferência e
inclui até 16 falhas recentes registradas para a geração atual, em ordem
da mais antiga para a mais recente. Cada linha inclui etapa e categoria
da falha, resposta HTTP quando registrada e indicação de que a falha
programou uma nova tentativa automática. Isso descreve a decisão no
momento da falha; não indica que a retentativa continua pendente.

O histórico exportado não inclui horários, IDs, bytes por tentativa,
mensagens originais, arquivos, URLs, hosts, sessões ou credenciais.
Sem registros válidos desta geração, o relatório informa a ausência de
registros, não a ausência de falhas. O relatório continua compartilhado
somente pelo fluxo explícito já existente, sem novas consultas à rede.
