# Pacotes grandes do Download Inteligente

No navegador normal, abra **Downloads detectados → Adicionar pacote**. O total mostra quantos itens foram marcados, a soma dos tamanhos conhecidos ou estimados e quantos ainda não têm tamanho. A tela não consulta o servidor para preencher esse resumo.

Em uma página HTTPS elegível, **Carregar mais links** lê outro bloco do quadro principal. O scanner automático continua limitado para preservar a memória e o carregamento; a leitura manual vai além da lista inicial, sem baixar itens nem fazer consultas. Cada toque pode acrescentar até 48 links. Um bloco sem links novos não significa fim da página. A opção não busca quadros, não acessa outras páginas e não funciona quando o site está desabilitado para detecção. Mudanças relevantes podem exigir recomeçar a leitura. Links detectados anteriormente mantêm suas seleções; para incluir links novos, marque-os ou use **Selecionar todos**. Essa opção seleciona os links carregados, não os ainda não lidos.

O pacote não impõe máximo fixo de cinco links nem teto de bytes agregados. **Baixar agora** só libera o próprio pacote após registrá-lo e usa as mesmas regras de conexão, rede, simultaneidade e horários do gerenciador. **Adicionar à fila** deixa os novos itens retidos até liberação. Se o registro for interrompido antes da liberação, os itens já adicionados permanecem retidos. Os registros existentes não são recriados; URLs com parâmetros diferentes podem apontar para mídias diferentes.

## Verificação física

1. No Galaxy A15, abra uma página HTTPS de teste com centenas de links próprios. Carregue mais de dois blocos e confirme que links acima dos 96 inicialmente observados ficam acessíveis.
2. Desmarque um link conhecido antes de carregar outro bloco. Confira que ele não volta a ser marcado. Use **Selecionar todos** e depois desmarque um item individual.
3. Teste **Adicionar à fila** e **Baixar agora** com duas filas independentes. Somente o pacote liberado deve iniciar conforme as regras existentes.
4. Repita links já registrados e confirme que não há novo download para a mesma origem identificada. Teste fechar o diálogo, alternar perfil e navegar enquanto o pacote está sendo montado; não deve iniciar um pacote interrompido.

### Agrupamento visual por domínio

Na revisão de um pacote com mais de um candidato, **Filtrar e ordenar → Agrupar por domínio**
agrupa os resultados visíveis pelo host exato do endereço do arquivo. É opcional e começa desativado
em cada revisão. Subdomínios têm cabeçalhos separados; endereços sem host reconhecido ficam em
**Domínio não identificado**. O primeiro item visível determina a ordem dos grupos, e a ordenação
selecionada continua valendo dentro de cada grupo.

É apenas uma apresentação da mesma lista: seleção, filtros, nomes e endereços originais,
deduplicação, paginação e enfileiramento continuam iguais. Agrupar não faz requisições.

### FPS e codecs declarados

Quando o ReiVex lê um manifesto mestre HLS que informa `FRAME-RATE` ou
`CODECS` para uma variante, os dados aparecem junto do link exato no pacote.
O FPS indicado é o **máximo declarado** pelo servidor, não a taxa medida
durante a reprodução. Em **Filtros avançados**, use um intervalo de FPS ou
informe um identificador de codec, como `avc1` ou `mp4a`. Uma parte da
lista pode não ter declarações: os itens sem o dado exigido só somem
enquanto o filtro estiver ativo. O filtro não muda a seleção ou o download.

As indicações são obtidas do manifesto já lido, sem novas requisições.
Elas não são emprestadas de outra página, janela ou URL, e valores
ambíguos ou inválidos não são preenchidos. Não inferimos HDR, faixa ou
codec de URLs, nem tratamos códigos do manifesto como compatibilidade
comprovada do aparelho.

### Filtros salvos por perfil

Em pacotes com mais de um candidato, **Filtrar e ordenar → Filtros salvos** deixa cada perfil normal guardar até oito conjuntos
nomeados. **Salvar filtros atuais**, **Aplicar** e **Remover** são ações separadas. O conjunto
guarda só filtros reconhecidos: tipo, origem, extensões, MIME, tamanho, duração, e declarações HLS
de taxa de pico, FPS e codec. Não guarda domínio, busca, links, cookies, seleção, ordenação nem
agrupamento. A busca e o domínio atuais continuam aplicados à revisão quando um conjunto é
carregado. O conjunto não baixa, verifica nem seleciona arquivos. Não está disponível na sessão privada.
