# Sessão privada: tela preta

Na abertura, o modo privado anexava um WebView sem URL inicial e sem conteúdo de boas-vindas na área principal. A página de entrada agora é nativa e não faz uma solicitação de rede. Ao navegar, a tela aguarda o primeiro `onPageCommitVisible`, não apenas `onPageFinished`. Falhas de carregamento, perda do renderizador e falta de suporte têm mensagens distintas. Se o primeiro conteúdo não ficar disponível em 20 segundos, é possível tentar novamente.

A criação e liberação do perfil são vinculadas à vida da tela. A janela privada continua protegida por `FLAG_SECURE`; captura de tela, gravação ou miniatura preta nessa janela é uma proteção esperada e não representa o que o usuário vê no aparelho. A alteração não permite fallback para o perfil normal, HTTP nem cookies.

## Interface compartilhada

A guia privada reaproveita a barra de endereço, a página inicial e a barra inferior do navegador normal. Não há cabeçalho exclusivo: um ícone discreto identifica a guia, e o aviso de privacidade e a ação de encerrar ficam no menu. A página inicial privada não carrega recentes nem favoritos, a visão de guias não exibe URL ou miniatura privada e o atalho de Downloads não transfere dados da sessão.

## Validação física pendente (Galaxy A15, sem emulador)

1. Abra uma guia normal, entre no modo privado pelo menu e confira a tela inicial diretamente no aparelho. Compare as duas barras e a página inicial. Não deve haver um cabeçalho extra, nem endereço, recentes ou favoritos normais na sessão.
2. Pesquise um termo e abra um endereço HTTPS. Confira o carregamento, a exibição da página e os controles de voltar, avançar, atualizar e parar. Abra Início e Guias; volte à página sem encerrar a sessão.
3. Teste sem internet e com um endereço HTTP. Confirme que há feedback e que uma nova tentativa com HTTPS funciona.
4. Encerre pelo menu, abra outra sessão e verifique que a sessão anterior não voltou. Confira que a guia normal permanece intacta.
5. Verifique que a captura continua bloqueada somente enquanto a sessão privada estiver aberta. Se o WebView local não suportar perfis separados, confira o aviso sem fallback para o modo normal.

## Compatibilidade de páginas

- A sessão privada envia o mesmo identificador mobile usado nas guias
  normais. O perfil descartável, o bloqueio de cookies, a validação de
  certificados, o bloqueio de conteúdo misto e o HTTPS continuam iguais.
- O tempo de espera também vale nas navegações seguintes. Um endereço não
  recebe o indicador seguro enquanto o WebView não confirmar o documento.
  Se a resposta HTTPS for 4xx/5xx, mantenha o aviso e mostre o documento
  quando houver confirmação de que ele foi renderizado.
- No aparelho: compare os mesmos sites nos dois modos; uma página que
  depende de cookies ou autenticação indisponível nesse modo pode continuar
  incompatível. Teste um erro HTTPS com corpo, uma falha de certificado,
  voltar, atualizar e uma segunda página lenta depois de uma normal.
