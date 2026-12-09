# Modelos de links numerados

Em **Ferramentas → Downloads em lote → Gerar links numerados**,
informe um endereço HTTPS com `{n}` no caminho, início, fim,
passo e, opcionalmente, os dígitos mínimos. Por exemplo,
`https://exemplo.com/arquivo-{n}.pdf`, de 1 a 5 com passo 2 e
três dígitos, gera `arquivo-001.pdf`, `arquivo-003.pdf` e
`arquivo-005.pdf`.

**Gerar e revisar** apenas prepara a lista local, de até 50 links.
O usuário ainda pode desmarcar endereços e deve confirmar no fluxo
existente antes de o ReiVex tocar na fila. O gerador rejeita modelos
com credenciais, parâmetros, fragmentos, marcador fora do caminho,
intervalo inválido ou expansão acima dos limites da revisão. Não
consulta a existência de arquivos durante a prévia.

Validação física pendente: abra a opção no Galaxy A15, gere e revise
a lista, volte sem confirmar e confira que a fila continua intacta.
