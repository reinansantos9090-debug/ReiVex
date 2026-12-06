# Descompactação automática de ZIP

Em **Configurações → Downloads → Avançado → Arquivos e filtros**, escolha uma pasta de extração no seletor de pastas do Android e ative **Descompactar ZIP automaticamente**. A busca de configurações encontra a página por “descompactar ZIP”. A pasta é independente da pasta padrão dos downloads. A opção vem desligada. O resultado mais recente aparece abaixo da pasta de extração.

O motor agenda o trabalho somente após publicar o arquivo e registrar o download como concluído. O trabalhador confirma o registro e o tamanho no descritor de leitura. Somente arquivos com nome `.zip` entram nesse fluxo. Ele não opera retroativamente, em outros contêineres ZIP (APK, EPUB, XAPK etc.), na prévia remota, ou em arquivos internos de torrent. Não altera, baixa novamente ou apaga o original.

As extrações rodam uma de cada vez, em segundo plano, criando uma pasta nova por transferência. Não iniciam com a pasta revogada, e a troca de pasta ou desativação invalida trabalhos que estavam agendados. Sem acesso à pasta original de extração, escolha outra e use a extração manual para o ZIP já baixado. O benefício de extração automática tem custo de processamento e espaço adicional.

Antes de gravar, a implementação valida o catálogo do ZIP, os caminhos, colisões, tamanho declarado, compressão suportada e que os arquivos não sejam criptografados ou links simbólicos. O limite é 1.500 entradas, 256 MiB por entrada e 1 GiB extraído; arquivos com expansão superior a 200:1 acima de 1 MiB são deixados para ação manual. Também exige descritor pesquisável e valida tamanho/CRC durante a leitura. A operação tem uma janela cooperativa de cinco minutos; um provedor que bloqueia E/S pode demorar a devolver o controle. Se falhar, a limpeza automática só tenta remover arquivos criados pela operação e diretórios que continuem vazios. Se o processo for morto abruptamente, o registro impede uma segunda cópia, mas pode restar uma pasta incompleta para o usuário conferir.

## Verificação no Android

1. Com a opção desligada, conclua um ZIP; nenhuma pasta nova deve aparecer.
2. Escolha um destino SAF local, ative a opção e conclua dois ZIPs (inclua pastas aninhadas e nomes acentuados). Verifique as duas pastas, os arquivos, o resultado nas configurações e os ZIPs originais. Reinicie o aplicativo e valide que não reaparece outra cópia.
3. Revogue a pasta antes da execução ou desative a opção enquanto houver trabalho agendado; nada deve ser extraído em destino alternativo. Confirme o estado do download original.
4. Teste um ZIP criptografado ou com caminho inválido, um arquivo comum renomeado para ZIP e um documento de provedor sem leitura pesquisável. Nenhum deve criar pasta automática.
5. Interrompa uma extração em andamento e teste falha de armazenamento. Confira que o original continua disponível, o estado informa a interrupção ou falha e não há segunda extração. Verifique se o provedor permitiu a limpeza.
6. Teste a opção manual de extração integral e seletiva, inclusive depois dos casos acima.

Os testes JVM verificam a política automática, o índice de um ZIP real e a leitura com descritores de dados. Comportamento de gravação e cancelamento em provedores SAF exige Android.
