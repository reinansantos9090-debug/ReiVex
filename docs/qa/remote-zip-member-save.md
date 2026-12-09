# Salvar um arquivo específico de ZIP remoto

Na tela **Prévia de ZIP remoto**, um ZIP via URL HTTPS explícita é
indexado sem cookies, autenticação automática, redirecionamentos ou
entrada na fila. Itens compatíveis exibem **Salvar arquivo**. A operação
consulta os cabeçalhos locais e os bytes comprimidos daquele item, valida
o conteúdo em cache privado e só então abre o seletor de documentos.
Um ZIP pequeno pode caber inteiro na janela final da prévia: a economia
é não exigir o pacote completo, não garantir menos tráfego em todo caso.

Cada leitura exige uma resposta 206 com a faixa exata, o mesmo ETag
forte e o mesmo tamanho da prévia; se o arquivo mudar, é necessário
consultar novamente. O aplicativo valida correspondência de nomes e
metadados local/central, tamanho e CRC32. CRC verifica consistência
do arquivo, não a identidade de quem publicou o conteúdo.

A extração remota oferece apenas arquivo regular ZIP32 com método
STORED ou DEFLATE, sem criptografia, descritores de dados, entradas
duplicadas, links simbólicos ou ZIP64. Limita o arquivo selecionado a
32 MiB comprimidos e 64 MiB descomprimidos, com limite de expansão.
Outras entradas podem aparecer na prévia sem o botão de salvar.

O seletor do Android pede um novo documento; o provedor escolhido
é responsável pelas garantias de escrita. Se a escrita falhar,
a tentativa de remover uma saída incompleta depende do provedor.
O cache intermediário é descartado após a operação e vencido
em uma consulta posterior se o processo for encerrado abruptamente.

Verificar em aparelho físico: ZIP HTTPS com suporte a faixas, salvar
em um provedor local e um externo autorizado, cancelar o seletor e
trocar a versão do arquivo entre a prévia e a confirmação. Usar
somente arquivos próprios ou autorizados.
