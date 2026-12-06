# Pacotes grandes do Download Inteligente

No navegador normal, abra **Downloads detectados → Adicionar pacote**. O total mostra quantos itens foram marcados, a soma dos tamanhos conhecidos ou estimados e quantos ainda não têm tamanho. A tela não consulta o servidor para preencher esse resumo.

Em uma página HTTPS elegível, **Carregar mais links** lê outro bloco do quadro principal. O scanner automático continua limitado para preservar a memória e o carregamento; a leitura manual vai além da lista inicial, sem baixar itens nem fazer consultas. Cada toque pode acrescentar até 48 links. Um bloco sem links novos não significa fim da página. A opção não busca quadros, não acessa outras páginas e não funciona quando o site está desabilitado para detecção. Mudanças relevantes podem exigir recomeçar a leitura. Links detectados anteriormente mantêm suas seleções; para incluir links novos, marque-os ou use **Selecionar todos**. Essa opção seleciona os links carregados, não os ainda não lidos.

O pacote não impõe máximo fixo de cinco links nem teto de bytes agregados. **Baixar agora** só libera o próprio pacote após registrá-lo e usa as mesmas regras de conexão, rede, simultaneidade e horários do gerenciador. **Adicionar à fila** deixa os novos itens retidos até liberação. Se o registro for interrompido antes da liberação, os itens já adicionados permanecem retidos. Os registros existentes não são recriados; URLs com parâmetros diferentes podem apontar para mídias diferentes.

## Verificação física

1. No Galaxy A15, abra uma página HTTPS de teste com centenas de links próprios. Carregue mais de dois blocos e confirme que links acima dos 96 inicialmente observados ficam acessíveis.
2. Desmarque um link conhecido antes de carregar outro bloco. Confira que ele não volta a ser marcado. Use **Selecionar todos** e depois desmarque um item individual.
3. Teste **Adicionar à fila** e **Baixar agora** com duas filas independentes. Somente o pacote liberado deve iniciar conforme as regras existentes.
4. Repita links já registrados e confirme que não há novo download para a mesma origem identificada. Teste fechar o diálogo, alternar perfil e navegar enquanto o pacote está sendo montado; não deve iniciar um pacote interrompido.

## Resolução informada no pacote

Para vídeos, o pacote pode filtrar por resolução mínima e ordenar pela
maior resolução informada. Usa somente a dimensão que o player já mediu
ou um rótulo numérico já disponível na detecção, sem abrir links,
manifestos ou fazer outras consultas. Um rótulo genérico como «4K» não
é convertido. Links sem informação ficam no fim dessa ordenação e não
correspondem ao filtro mínimo. As seleções fora do filtro são mantidas,
inclusive ao inverter os visíveis. Nenhuma qualidade é escolhida ou
enfileirada automaticamente. Valide no aparelho a lista, seleção,
mudanças de filtro e paginação.

## Duração observada

Quando o player já mediu a duração do vídeo direto usado na página,
o pacote pode filtrar por 5, 20 ou 60 minutos e ordenar os maiores
primeiro. A informação continua restrita ao link e à página observados;
não é transmitida para a fila, não dispara novas requisições e não
é apresentada como duração verificada do arquivo final. Links sem
medição, transmissões adaptativas, vídeos curtos fora da detecção
existente e origens inferidas continuam sem duração informada. As
seleções ocultas pelos filtros são mantidas.
