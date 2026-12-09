# Planejamento separado: Autofill Android

Este plano trata do serviço Android `AutofillService`, ainda não implementado. O cofre atual também oferece preenchimento interno no navegador normal compatível, após confirmação e autenticação, usando JavaScript em mundo isolado e origem HTTPS exata. Esse recurso não é o Autofill do sistema. Consulte [o fluxo atual](reivex-browser-next.md) e [os testes físicos pendentes](credential-vault-physical.md).

## Caminho proposto para avaliação

1. Em uma alteração separada, avaliar o serviço Android `AutofillService` e o suporte real do Android System WebView a `AssistStructure`, `AutofillId`, rótulos dos campos, domínio HTTPS e limites entre frames.
2. Exigir adesão explícita do usuário nas configurações de Autofill do Android e uma escolha explícita de uma sugestão pelo usuário. A consulta deve permanecer local e usar o AES/GCM e o HMAC associados ao perfil/origem.
3. Usar somente os nós e APIs de Autofill fornecidos pelo framework. Não usar `evaluateJavascript`, ponte JavaScript, formulário injetado, eventos sintéticos ou preenchimento em origem/frame diferente.
4. Comparar a origem HTTPS normalizada exatamente com a origem criptograficamente vinculada ao registro. Rejeitar HTTP, origem ausente/ambígua, cross-origin iframe sem origem confiável, redirects não verificados e estruturas WebView incompletas.
5. Impedir Autofill em navegação privada. Se o framework não fornecer uma forma confiável de excluir o WebView privado e distinguir o perfil normal ativo, bloquear o preenchimento nesse contexto em vez de inferir o modo.
6. Para requisições fora do ReiVex, definir um escopo separado e explícito: o serviço não deve inferir o perfil normal ativo do navegador para preencher outro aplicativo.
7. Validar em aparelhos físicos, com WebView atualizado, formulários normais e privados, iframes same-origin/cross-origin, perfil alternativo, redirects HTTPS, cancelamento, lock screen e rotação. Inspecionar que nenhum dado é enviado à rede.

Só anunciar suporte após confirmar a estrutura de origem/campos no WebView real e concluir testes de segurança e físicos para cada modo. Até então, o serviço Autofill do sistema permanece planejado e desligado.
