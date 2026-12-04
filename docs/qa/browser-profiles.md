# Perfis de navegação do ReiVex

O ReiVex consulta `WebViewFeature.MULTI_PROFILE` no WebView instalado em tempo de execução. Quando o provedor oferece o recurso, cada perfil nomeado recebe um `ProfileStore` com nome `reivex-profile-<UUID>`, e cada WebView é associado a esse nome com `WebViewCompat.setProfile` antes de receber configurações ou carregar uma URL. A referência do AndroidX descreve cookies, WebStorage, permissões de geolocalização e controlador de Service Worker próprios para cada `Profile` ([Profile](https://developer.android.com/reference/androidx/webkit/Profile), [WebViewFeature.MULTI_PROFILE](https://developer.android.com/reference/androidx/webkit/WebViewFeature#MULTI_PROFILE)).

O perfil padrão continua no perfil WebView `Default` e mantém os SharedPreferences e cookies já existentes. Histórico, favoritos, página inicial, lista de guias restauradas, configurações de pesquisa e visualização, biblioteca offline e permissões de pop-up usam uma área app-local separada por UUID para cada perfil nomeado. A chave de workspace é um UUID não secreto; não use essa chave como credencial.

O perfil privado existente continua temporário, sem guia persistida. Ele usa um nome `reivex-private-*` diferente e não participa da lista de perfis nomeados. Em aparelhos ou versões do Android System WebView sem `MULTI_PROFILE`, o ReiVex só abre o perfil padrão e mantém a sessão privada indisponível como hoje. Não há fallback que compartilhe dados entre perfis.

O AndroidX documenta que `ProfileStore.deleteProfile` falha se o perfil foi carregado na memória por `getProfile`/`getOrCreateProfile` ou se há WebViews vivas, e informa que a limpeza física pode continuar de forma assíncrona ([ProfileStore.deleteProfile](https://developer.android.com/reference/androidx/webkit/ProfileStore#deleteProfile(java.lang.String))). Por isso, a confirmação grava uma remoção pendente e seleciona o perfil padrão. `ReiVexApplication.onCreate` tenta processar a fila antes de uma Activity abrir perfis; erros mantêm o pedido para outra inicialização. A interface informa que a exclusão foi solicitada, sem afirmar que o armazenamento já foi apagado.

Downloads enviados pelo navegador são vinculados ao perfil de origem. A fila resolve cookies para a URL de cada requisição e redirecionamento pelo CookieManager daquele perfil, e não pelo perfil atualmente aberto. Cabeçalhos explícitos de autenticação não atravessam origens. Se o perfil não estiver acessível ou tiver sido removido, a transferência não pega cookies de outro perfil; preserve o arquivo parcial e use o diagnóstico. O modo privado temporário continua separado e não grava sua sessão no gerenciador persistente.

Os testes automatizados cobrem validação e persistência da chave, isolamento do histórico, falhas de abertura sem fallback, recuperação pendente após perfil carregado, provedores incompatíveis e a origem de sessão dos downloads. Eles não verificam renderização física em Android nem substituem teste manual com um provedor WebView que anuncie `MULTI_PROFILE`.

## Verificar isolamento de downloads

1. Entre no mesmo site de teste em dois perfis autorizados com contas diferentes e inicie um download em cada um. Troque de perfil antes da conclusão e confirme que cada arquivo e sessão continuam ligados à conta correta.
2. Configure em ambiente local de teste um redirecionamento para outro caminho/domínio de teste e valide que cookies têm o escopo da URL de destino, do mesmo perfil; o Authorization do servidor de origem não deve aparecer na outra origem.
3. Inicie transferência com retomada, feche e reabra o aplicativo. Em produção verifique o WebView do Galaxy A15: se o perfil persistente continuar acessível o download deve manter o vínculo; se for excluído, valide o erro explícito e o arquivo parcial, sem cookies de outro perfil.
4. Repita com arquivo direto, HLS e DASH, e com o editor consultando tamanho antes de confirmar. A sessão privada temporária não deve persistir credenciais.
