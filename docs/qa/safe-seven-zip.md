# Extração local de arquivos 7z

Em Arquivos, selecione um documento `.7z`, confira o catálogo, marque os
arquivos desejados e escolha uma pasta de destino. O aplicativo nunca escreve
no original. O resultado é salvo em uma nova pasta ReiVex 7z.

O ReiVex lê o documento selecionado em cache privado. A segunda leitura,
após a escolha do destino, precisa ter o mesmo SHA-256 da revisão anterior.
Antes de escrever no destino, o leitor verifica a estrutura e os tamanhos
declarados; valida o CRC quando disponível para detectar alterações
acidentais. Isso não autentica a origem do arquivo. Os arquivos preparados
usam nomes internos. O destino recebe apenas os nomes e caminhos já validados.

- Arquivos comuns de um único volume. O suporte inicial não inclui senha,
  volumes separados, itens especiais nem pastas vazias.
- Até 256 MiB compactados, 256 MiB por arquivo, 1 GiB ao descompactar, 1.500
  entradas e 16 níveis de pasta. O tempo é checado entre operações; uma
  resposta bloqueada do provedor do Android pode exceder esses 2 minutos.
- Se uma gravação falhar, a limpeza tenta remover apenas arquivos criados e
  reconfirmados. A pasta recém-criada pode ficar para não apagar conteúdo
  que outro aplicativo gravou ao mesmo tempo.
- Commons Compress tem XZ for Java como dependência opcional, fixada no
  ReiVex em 1.10 (0BSD) para decodificar LZMA/LZMA2. Sem execução de arquivos,
  código nativo adicional ou acesso a um servidor para fazer a extração.
- Ainda requer validação do seletor, cancelamento e pastas reais no Galaxy A15.
