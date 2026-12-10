# Modelos de links em lote

Em **Ferramentas → Downloads em lote → Gerar links por modelo**,
informe um endereço HTTPS com `{n}` no caminho, ou use `{n1}` a `{n8}`
para combinar intervalos independentes. O marcador aceita números ou
letras da mesma caixa, com início, fim e passo positivo. O preenchimento
com zeros vale para números. Por exemplo, `arquivo-{n}.pdf`, de 1 a 5
com passo 2 e três dígitos, gera `arquivo-001.pdf`, `arquivo-003.pdf` e
`arquivo-005.pdf`.

**Gerar e revisar** não consulta a rede nem toca na fila. O fluxo pequeno
mantém a revisão existente. Quando o modelo não cabe na revisão de texto,
a tela produz apenas a página atual (24 endereços), sem expandir o lote em
uma lista. É possível ir diretamente a uma página e confirmar os itens
selecionados nela, ou confirmar explicitamente todo o intervalo. A seleção
individual é local à página; Confirmar lote completo inclui todos os
endereços. O contador usa 64 bits e rejeita somente combinações cujo total
não possa ser representado. A colagem de texto e a importação TXT/CSV não
mudam de limite.

Depois da confirmação, o fluxo gerado registra itens progressivamente na
fila, respeita o destino, a prioridade e o horário escolhidos e mostra o
total aceito (incluindo links já na fila), as falhas e a parte não processada.
Interromper deixa o registro em processamento terminar e não inicia outro.
Falhas consecutivas interrompem uma admissão que já não consegue gravar;
o resultado mantém só uma amostra das primeiras linhas com falha.
O agendador normal recebe uma chamada ao terminar, inclusive se houver
registros aceitos antes de interromper. O modelo e a prévia não são
persistidos. Sair do aplicativo ou perder a tela não deixa um gerador
ilimitado rodando em segundo plano.

Validação no Galaxy A15: abrir a revisão de 137 itens, ir à última
página sem passar pelas anteriores; testar seleção daquela página,
cancelar confirmação completa sem criar itens; confirmar um lote maior,
interromper e comparar a contagem com a fila. Testar uma combinação de
números/letras, repetidos, prioridade/horário e acesso ao destino revogado.
O limite de memória deste fluxo cobre o gerador e o feedback; o espaço
disponível da fila continua dependendo do armazenamento.
