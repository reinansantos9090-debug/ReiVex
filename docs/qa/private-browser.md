# Sessão privada: tela preta

Na abertura, o modo privado anexava um WebView sem URL inicial e sem conteúdo de boas-vindas na área principal. A página de entrada agora é nativa e não faz uma solicitação de rede. Ao navegar, a tela aguarda o primeiro `onPageCommitVisible`, não apenas `onPageFinished`. Falhas de carregamento, perda do renderizador e falta de suporte têm mensagens distintas. Se o primeiro conteúdo não ficar disponível em 20 segundos, é possível tentar novamente.

A criação e liberação do perfil são vinculadas à vida da tela. A janela privada continua protegida por `FLAG_SECURE`; captura de tela, gravação ou miniatura preta nessa janela é uma proteção esperada e não representa o que o usuário vê no aparelho. A sessão não volta para o perfil normal e aceita HTTP quando o usuário aceita o aviso, nos fluxos que o WebView permite interceptar.

## Interface compartilhada

A guia privada reaproveita a barra de endereço, a página inicial e a barra inferior do navegador normal. Não há cabeçalho exclusivo: um ícone discreto identifica a guia, e o aviso de privacidade e a ação de encerrar ficam no menu. A página inicial privada não carrega recentes nem favoritos, a visão de guias não exibe URL ou miniatura privada e o atalho de Downloads não transfere dados da sessão.

## Validação física pendente (Galaxy A15, sem emulador)

1. Abra uma guia normal, entre no modo privado pelo menu e confira a tela inicial diretamente no aparelho. Compare as duas barras e a página inicial. Não deve haver um cabeçalho extra, nem endereço, recentes ou favoritos normais na sessão.
2. Pesquise um termo e abra um endereço HTTPS. Confira o carregamento, a exibição da página e os controles de voltar, avançar, atualizar e parar. Abra Início e Guias; volte à página sem encerrar a sessão.
3. Teste sem internet e com um endereço HTTP. Confirme que há feedback e que uma nova tentativa com HTTPS funciona.
4. Encerre pelo menu, abra outra sessão e verifique que a sessão anterior não voltou. Confira que a guia normal permanece intacta.
5. Verifique que a captura continua bloqueada somente enquanto a sessão privada estiver aberta. Se o WebView local não suportar perfis separados, confira o aviso sem fallback para o modo normal.

## Diferenças verificadas com o navegador normal

| Área | Perfil normal | Sessão privada |
| --- | --- | --- |
| JavaScript, DOM Storage e User-Agent | JS e DOM Storage ligados; UA móvel padrão com opção desktop | Mesmo UA móvel e mesmos JS/DOM Storage. Viewport amplo e zoom alinhados ao normal |
| Cookies e login | Cookies do próprio site e de terceiros; pode manter a sessão | Cookies do próprio site no perfil exclusivo somente se o WebView oferecer limpeza completa. Cookies de terceiros e autenticação HTTP nativa continuam bloqueados |
| Navegação e certificados | Pode abrir HTTP conforme a configuração; conteúdo misto bloqueado | HTTPS preferido, HTTP com aviso, conteúdo misto de páginas HTTPS bloqueado e certificados inválidos recusados. Sem abrir aplicativos por redirecionamento |
| Vídeo | Controle de tela cheia do WebView | Mesmo controlador de tela cheia; continua sem encaminhar downloads |
| Pop-ups e proteção | Exceções de pop-up configuráveis e filtro de anúncios | Janelas múltiplas e pop-ups automáticos desativados. Sem compartilhar regras, cookies ou histórico com a guia normal |

Bloquear todos os cookies impedia páginas que precisam reconhecer o mesmo
visitante no próximo pedido, mesmo sem login. A política nova corrige essa
classe de falha onde a limpeza está disponível. Nenhum URL reportado foi
reproduzido neste ponto; login federado, pop-ups, HTTP e cookies de terceiros
podem continuar diferentes.

Os cookies da sessão privada não são acessados pelo perfil normal. Ao sair,
o app destrói o WebView, limpa dados no perfil separado e solicita a exclusão
do perfil. [A limpeza completa do WebView](https://developer.android.com/reference/androidx/webkit/WebStorageCompat)
inclui cookies, cache de rede e armazenamento de JavaScript. A
[exclusão do perfil](https://developer.android.com/reference/androidx/webkit/ProfileStore)
pode terminar de forma assíncrona. Isso não é um perfil exclusivamente em
RAM: se o Android encerrar o processo abruptamente, o ReiVex tenta descartar
qualquer perfil órfão na próxima abertura do navegador, sem reabri-lo.
Permissões, autofill, captura de tela e filtragem TLS ficam preservados.

Comparação pública: a [página oficial do 1DM](https://play.google.com/store/apps/details?id=idm.internet.download.manager)
confirma o modo anônimo, mas não explica tecnicamente como isola cookies.
O [Chrome para Android](https://support.google.com/chrome/answer/95464?co=GENIE.Platform%3DAndroid)
descarta os dados ao fechar a sessão e bloqueia cookies de terceiros por
padrão no modo anônimo. O [Firefox para Android](https://support.mozilla.org/en-US/kb/private-browsing-firefox-android)
documenta o encerramento das guias privadas e a ausência de histórico.

### Validação adicional no aparelho

- Use os mesmos endereços HTTPS nos dois modos. Teste um site de teste que
  precise de um cookie no redirecionamento, reprodução em tela cheia com
  retorno e recarregamento de uma página dinâmica.
- Confirme que um login do modo normal não pré-autentica o privado. Em
  seguida, encerre o privado e abra uma nova guia privada: ela não deve
  restaurar o login nem a página anterior; a guia normal deve ficar intacta.
- Repetir com processo encerrado e restaurar o app, além de testar um WebView
  sem suporte de limpeza completa (nesse caso, os cookies ficam desligados).
- Testar certificado inválido, HTTP e fluxo com cookies de terceiros para
  confirmar que as restrições não foram removidas.


## HTTP e reprodução no perfil privado (PR #46)

- Digitar um domínio sem protocolo continua preferindo HTTPS (comportamento do resolvedor normal, incluindo seu tratamento de localhost). Um endereço HTTP explícito permite escolher Tentar HTTPS ou Continuar em HTTP. Um redirecionamento HTTP interceptado oferece consentimento sem forçar novo HTTPS em loop. A permissão fica só em memória na sessão, limitada à origem exata (incluindo porta), e é descartada ao navegar em HTTPS ou sair da origem/sessão.
- A [API WebViewClient](https://developer.android.com/reference/android/webkit/WebViewClient) não promete o callback de navegação para POST ou todos os caminhos internos. O app nunca repete um formulário como GET e mostra a indicação de conexão não criptografada em uma página HTTP comprometida, mesmo quando não houve oportunidade de aviso prévio.
- O perfil, os cookies temporários, a limpeza, o bloqueio de permissões e o cancelamento de erro SSL ficam intactos. HTTPS com vídeo ou outro recurso inseguro permanece sujeito a `MIXED_CONTENT_NEVER_ALLOW`. Nenhum link, cookie ou credencial é encaminhado ao player normal, aplicativos externos ou downloads.
- Em aparelho real, validar vídeo HTML5 comum em página HTTP autorizada e HTTPS válida, inclusive tela cheia/Voltar. Testar HTTP→HTTPS, HTTPS→HTTP, duas origens/portas, página só HTTP e certificado inválido (sem fallback), e verificar que encerrar a sessão apaga os dados. A reprodução depende do codec, controles, autenticação e suporte do WebView; não há promessa de contornar DRM ou compatibilidade com todos os sites.
