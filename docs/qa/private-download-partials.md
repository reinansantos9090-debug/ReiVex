# Medição de arquivos parciais privados

Em Configurações → Armazenamento e backup → Espaço do ReiVex, a medição inclui arquivos privados de downloads HTTP e Metalink reconhecidos por nome interno. É uma contagem pontual do **tamanho lógico** (não do espaço físico ocupado por arquivos esparsos). Downloads na pasta autorizada pelo Android e o cache de peças do Metalink não fazem parte da contagem.

O diagnóstico só consulta os identificadores da fila, incluindo registros temporariamente ocultos; não lê URLs, cabeçalhos ou credenciais. A ausência de um registro no momento da consulta não autoriza excluir o arquivo. A entrada pode mudar enquanto a tela está aberta. A atualização é manual e não limpa, altera nem retoma arquivos. Se a leitura falhar, a medição aparece indisponível; acima do limite da varredura, aparece explicitamente como parcial. O diagnóstico está disponível no Android 8 ou superior.

Validação no aparelho: inicie e pause um download para a pasta padrão, atualize a medição e confirme que o arquivo parcial é contabilizado e continua disponível para retomar. Compare com uma transferência destinada a uma pasta SAF e confirme que ela não altera o total desta linha.
