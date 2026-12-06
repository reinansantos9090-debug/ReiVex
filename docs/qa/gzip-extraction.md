# Arquivos GZIP

Em **Arquivos → Outros arquivos**, abra um arquivo .gz e toque em **Descomprimir .gz**. Escolha a pasta de saída no seletor do Android. O ReiVex grava em uma nova pasta dentro dela. Usa o nome externo, sem .gz, não o nome dentro do GZIP. Um arquivo .tar.gz produz um .tar; os arquivos dentro do TAR não são extraídos.

O original não é modificado. A saída é preparada em cache privado e só é copiada ao destino depois de o leitor GZIP validar o CRC do conteúdo descomprimido. São aceitos até 256 MiB comprimidos e 1 GiB descomprimido, com limite de dois minutos nas operações que retornam ao aplicativo e reserva mínima de armazenamento local. Um provedor que não devolva o controle pode atrasar cancelamento. Se a gravação no destino falhar ou for interrompida, a implementação tenta remover somente o documento criado, jamais uma pasta inteira com conteúdo desconhecido.

## Verificação física

1. Extraia um .gz pequeno para uma pasta autorizada. Abra o arquivo resultante e compare com o original que foi compactado.
2. Repita com um .tar.gz, um arquivo corrompido e um destino sem espaço ou sem permissão. Nenhum arquivo anterior deve ser sobrescrito.
3. Em um teste controlado, interrompa a gravação e confirme que outros arquivos continuam intactos, inclusive se uma pasta vazia tiver sobrado.
4. Abra novamente um ZIP e confirme que o fluxo anterior continua funcionando.
