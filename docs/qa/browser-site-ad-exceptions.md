# Exceções do filtro de anúncios por site

Em uma página HTTPS carregada no navegador normal, abra o menu e escolha **Filtros de anúncios deste site**. A opção permite cadastrar a origem (esquema, domínio e porta), não a URL inteira. A tela lista e remove as exceções do perfil atual, inclusive sem página elegível. Não há recarga automática; a escolha passa a valer para novas solicitações compatíveis.

A exceção vale somente para imagens, scripts, folhas de estilo, fontes e mídia se o WebView apresentar metadados compatíveis e a origem indicada pelo Referer coincidir com a página principal. Não é uma garantia sobre todo recurso carregado pelo site. Documentos, quadros, janelas adicionais, pedidos sem metadados confiáveis, filtro visual e os mecanismos de proteção continuam sem a exceção. Nada é copiado ao perfil privado. Não há seleção por subdomínio nem sobrescrita dos filtros padrão.

## Validação no Galaxy A15

1. Acesse uma página de teste HTTPS com mídia do próprio site e um quadro externo. Anote o comportamento antes de adicionar a exceção.
2. Adicione a exceção no menu, espere um novo pedido ou recarregue manualmente. Compare os filtros de rede e visuais; não deve mudar o tratamento de pop-ups ou de quadros.
3. Reabra o navegador e confirme que a regra está salva. Verifique outro perfil e uma guia privada: não devem herdar a exceção.
4. Revogue a regra a partir da lista e confirme que pedidos futuros voltam ao filtro normal. Em HTTP ou antes de a página ser carregada, adicionar deve ficar indisponível.
5. Confira o diálogo com fonte grande na orientação retrato. Sem Referer ou sem destino reconhecido, a regra não muda a filtragem.
