# Arquivos de referência de torrent

A exportação é opcional. Em **Exportar referências públicas**, escolha os
torrents que deseja incluir e confirme o destino no seletor do Android. O
arquivo lista somente hashes canônicos. Esses hashes podem identificar
conteúdo. Não é um backup dos seus arquivos, do progresso ou dos rastreadores.

Entram na seleção novos arquivos `.torrent` importados manualmente que tenham
uma declaração explícita de que são públicos e cujos metadados correspondam
a todos os hashes da tarefa. Não entram magnets, importações automáticas,
tarefas antigas ou descritores sem confirmação suficiente.

Use **Abrir arquivo de referências**, selecione uma linha e toque em
**Usar no campo Magnet** para preencher apenas o campo editável. O documento
lido não comprova que o torrent é público. Buscar metadados e baixar continuam
em ações separadas. O v1 e o v2 de um torrent híbrido ficam na mesma referência.

## Verificação no aparelho

- Exportar só um item conhecido, conferir os hashes e cancelar outra exportação.
- Abrir o texto exportado, não selecionar nada, cancelar e conferir que o
  campo Magnet anterior e a fila permanecem iguais.
- Abrir de novo, selecionar um item híbrido e usar a referência. Conferir
  os dois hashes no campo e que a fila não iniciou nenhum trabalho.
- Abrir um arquivo com linha malformada, URL ou versão não reconhecida e
  conferir que o campo Magnet anterior permanece igual.
- Repetir com o seletor negado, item de fila removido durante a exportação,
  restauração de tela e um provedor que não consegue gravar.
