# Site display preferences

Normal browser profiles can save a mobile or desktop display mode for one exact HTTPS origin. `Padrão do perfil` removes that origin's rule and follows the profile's existing desktop default. Rules are stored with that profile's session preferences, limited to 100 origins, and are not loaded or changed by private browsing.

The existing per-tab mobile/desktop switch remains an explicit override. It takes precedence over a site's saved rule until the user chooses **Usar preferência do site nesta guia**. The override is stored separately from the profile rule and survives tab restoration; older saved `0`/`1` tab modes remain explicit.

Apply the destination rule before explicit loads, reloads and back/forward handled by
ReiVex, and use the saved current URL for WebView restoration. In a normal tab,
**Controles deste site → Recarregar esta página** uses the current WebView URL
to resolve the tab override, site rule and profile default before a single native
WebView reload. The existing site restrictions still apply, including image
blocking retained for the life of the WebView. Form resubmission stays under
WebView control.

WebView's renderer can follow links, redirects, forms, and history without an
app-controlled load;
these cases may retain the current user agent until the next explicit load or
reload. ReiVex deliberately does not modify the agent during a commit or redirect
callback: [Android documents that changing it while loading can restart the
page](https://developer.android.com/reference/android/webkit/WebSettings#setUserAgentString(java.lang.String)).
User-agent and viewport are display preferences, not security boundaries.

These rules change only user agent and viewport display mode. They do not change JavaScript, image loading, cookies, third-party cookies, or site permissions, and they do not alter ad blocking or download handling.

The same dialog also lets the user inherit the active profile's global text
size or choose a supported percentage. The exact HTTPS-origin override is
stored in the active normal profile and changing it updates the current WebView
without reload or another request. Pending URLs do not activate a site rule:
the global value is restored at navigation start, then the final committed
HTTPS origin selects its value. HTTP and other ineligible origins use the
global value. Private browsing keeps its existing global text-size behavior
and never reads or saves site text rules.

## Galaxy A15 validation

1. In a normal tab, open an HTTPS site known to vary its layout by user
   agent. Set **Versão deste site → Versão para computador** and check the
   reload. Set a same-origin explicit mobile tab override; clear it and check
   that the site preference resumes.
2. Load another domain or HTTPS port through the address bar; confirm its
   separate preference, including after restart. Confirm another normal
   profile and the private session do not reuse the preference.
3. Test browser back/forward and a redirect chain; the browser must not
   loop or restart on page commit. In a normal tab, follow a page link to an
   origin with a different display preference. Use **Recarregar esta página**
   and check that the destination's mode applies. Repeat with a tab override
   and an image block already active in the same WebView.
4. Set a global text size, choose **Usar padrão do perfil** and each supported
   override on an HTTPS origin. Change origins by address bar and redirect,
   then use back/forward; only the final committed exact origin should receive
   its value, with no reload when changing the control. Repeat in another
   normal profile and private browsing to verify isolation and unchanged
   private behavior.

### Informações da conexão

No menu da página atual, abra **Informações da conexão** em uma guia normal
já carregada. HTTP deve aparecer como não criptografado. HTTPS deve mostrar
somente a origem, o aviso de que criptografia não valida a confiabilidade do
conteúdo e, quando o WebView fornecer, titular, emissor e datas do certificado.
Nenhuma informação é copiada, compartilhada, registrada ou persistida. Teste
também HTTPS sem certificado disponível, navegação/reload no mesmo URL,
redirecionamento, troca de guia/perfil e falha: a tela deve fechar e exigir
nova abertura após o documento atual confirmar. A sessão privada não oferece
essa ação.

No Galaxy A15, conferir leitura por TalkBack, URLs com porta não padrão,
retorno ao menu e atualização após reload; não inferir segurança do conteúdo
apenas por haver HTTPS.

### Identificação do navegador por perfil

Em **Visualização de sites → User-Agent do navegador**, salve uma identificação
ASCII de até 512 caracteres ou restaure o padrão. O valor é salvo para o perfil
normal indicado na tela, não como regra por site: ele pode ser enviado tanto ao
endereço aberto quanto a redirecionamentos e recursos incorporados. Não configure
senhas, cookies ou tokens. O modo desktop/móvel continua controlando a apresentação;
o valor personalizado substitui somente a identificação. Aplique com uma nova guia
ou com o botão de recarregar, sem interromper uma página que ainda está carregando.

Repetir com dois perfis e a sessão privada; a troca ou a restauração não deve
alterar o outro perfil. Conferir a identificação enviada nas duas áreas da tela
dividida. O gerenciador não repassa o User-Agent personalizado, mesmo após
trocar ou remover a preferência. Depois que um WebView usa uma identificação
personalizada, o processo pode ignorar o User-Agent observado em capturas de
Service Workers, pois o Android não informa de qual guia partiu a requisição;
nesse caso vale a identificação normal do gerenciador. Conferir que os links
externos que já trazem cabeçalhos preservam
a identificação original e que um reload de formulário permanece sob controle do WebView.
