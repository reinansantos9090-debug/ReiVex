# Gerenciador de sites

Disponível em **Configurações → Navegador → Gerenciador de sites** e em
**Navegador normal → ⋮ → Configurações → Gerenciador de sites**.

- O índice mostra as origens HTTPS com regras no perfil normal ativo. Endereço
  e porta definem a regra. Não usa histórico, favoritos, URLs de download,
  credenciais, cookies nem dados da navegação privada. Um endereço digitado
  serve apenas para selecionar a origem; caminhos, consultas e fragmentos não
  são armazenados pelo painel.
- O painel usa as regras que o navegador já consome: versão móvel/desktop,
  tamanho do texto, carregamento de imagens, JavaScript, cookies de terceiros,
  pop-ups, exceções do filtro de rede e sugestões do Download Inteligente.
  Conceder nova exceção de pop-ups ou de filtro exige a origem HTTPS carregada
  na guia ativa; revogação não exige visita. Exceção de filtro não altera os
  filtros visuais. A regra de download não impede downloads iniciados pelos
  próprios sites.
- Cookies de terceiros têm controle por perfil e por origem; a regra do site
  não relaxa um bloqueio do perfil. A alternativa para remover propriedades
  de um WebView já restrito é reabrir a página em uma nova guia, pois a
  restrição pode continuar valendo naquela instância.
- Perfis, User-Agent e cofre continuam nos fluxos existentes. O atalho de
  autenticação por link leva ao gerenciador de downloads, não ao cofre do
  navegador; não preenche campos automaticamente nem transfere credenciais
  entre essas áreas.

## Verificação

1. No aparelho, salve duas regras diferentes em dois perfis. Troque de perfil
   e confirme que a lista, o User-Agent e o estado de cada origem pertencem ao
   perfil mostrado. Verifique o caminho pelos dois menus e pela busca nas
   configurações. Confirme que não há atalho na sessão privada.
2. Informe `https://exemplo.test:8443/pagina?consulta=temporaria#marca` sem
   acessar o site. Confira que apenas `https://exemplo.test:8443` aparece ao
   revisar e que a regra difere de `https://exemplo.test`. Recuse HTTP e
   endereços com credenciais. Ajuste e restaure os controles.
3. Em uma origem de teste HTTPS ativa, conceda e revogue as duas exceções.
   Abra outra origem e verifique que as exceções anteriores só podem ser
   revogadas. Recarregue para verificar os efeitos no navegador e confira que
   regras de outro perfil não mudaram.
4. Bloqueie cookies de terceiros pelo perfil e mantenha o padrão em um site.
   Confirme que o bloqueio continua. Teste o diálogo em página normal e na
   página inicial, voltar do formulário de autenticação, rotacionar e reabrir.
5. Desative e reative a detecção de mídia em uma origem compatível. Confira
   que sugestões daquela página se atualizam e que o painel não inicia
   transferências ou consulta links enquanto é usado.

Os testes JVM cobrem inventário de regras sem conteúdo sensível, escopo de
perfil/guia e a condição para conceder exceções. Não substituem o teste do
WebView e da interface num Android físico.
