# Preferência de imagens por site

A preferência é salva no armazenamento do perfil normal ativo e só para uma origem HTTPS exata (esquema, host e porta). Padrão do perfil remove a regra e mantém o comportamento normal do WebView. A opção de desativar altera `loadsImagesAutomatically` e pede atualização explícita da página.

O WebView pode iniciar a navegação ou solicitar recursos antes que callbacks de início/commit permitam aplicar a regra de uma origem redirecionada. O recurso não promete controle sobre a primeira requisição, não é proteção de segurança nem bloqueador de rastreadores; imagens já carregadas/em cache podem continuar visíveis e caminhos de navegação dinâmica/API podem não ser interceptados. Sem regra para a origem corrente, as imagens automáticas voltam ao padrão habilitado. A sessão privada não carrega nem grava essas regras.

Teste `BrowserSitePreferencesTest` cobre origem HTTPS exata, portas/subdomínios, redirecionamento para origem diferente, remoção, validação e limite. Não depende de rede, APK ou emulador.
