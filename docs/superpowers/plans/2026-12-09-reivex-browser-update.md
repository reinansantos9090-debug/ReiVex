# ReiVex: manutenção de filtros e preferências do navegador

- **24:** manter as mesmas cinco fontes, validar antes de substituir cada cópia e acompanhar a idade da mais antiga. Substituir o disparo de rede ao abrir abas por trabalho periódico único, em rede não tarifada, com atualização manual no painel atual. Mostrar último sucesso completo e falhas parciais.
- **25:** adicionar preferência de abertura em paisagem ao controlador fullscreen do próprio WebView, mantendo o comportamento de quem atualiza e restaurando a orientação anterior no encerramento. Nenhuma mudança no player independente.
- **26:** a opção padrão desativada mantém a lista atual; ativada, lista atalhos de todas as pastas antes das páginas em Favoritos, mantendo filtro, busca por nome, exclusão e edição.
- **Validação:** cobrir em JVM os limites de intervalo, idade parcial, hora futura, preferência de orientação e visibilidade das pastas; no dispositivo, testar fullscreen/voltar normal, privado e dividido, pastas vazias e preenchidas e atualização manual sem conexão. Usar somente o build integrado da rodada no CI.
