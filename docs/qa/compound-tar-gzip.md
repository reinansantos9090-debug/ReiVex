# Extração direta de TAR comprimido

Arquivos `.tar.gz` e `.tgz` podem ser extraídos em uma operação pela aba Arquivos. A opção separada de salvar apenas o TAR continua disponível para `.tar.gz`. A extração não apaga nem altera o original.

O GZIP é descomprimido uma vez, para um arquivo temporário privado, com validação do CRC até o fim do conteúdo decodificado. O TAR temporário passa pela verificação ustar completa antes de o aplicativo criar qualquer conteúdo na pasta autorizada. Só permite arquivos e diretórios comuns, sem links, caminhos absolutos ou ascendentes, extensões GNU/PAX, tipos especiais ou arquivos esparsos. Mantém os limites de espaço, 256 MiB comprimidos, 1 GiB descomprimido e dois minutos compartilhados nas duas etapas e na extração.

Verificação física: selecione um TAR ustar comprimido com subpastas e confira se o conteúdo sai diretamente em uma pasta nova. Interrompa a operação e teste destino revogado, CRC inválido e entradas incompatíveis. Não espere suporte a outras variantes TAR.
