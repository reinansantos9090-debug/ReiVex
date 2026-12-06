# Coleta local de links das guias

No navegador do perfil **Padrão**, abra uma página HTTPS compatível e escolha
**Coletar links desta guia** no menu da página. Repita nas guias desejadas. Depois
abra **Guias → Opções → Links coletados**, marque as guias e toque em **Revisar**.
Um mesmo endereço exato aparece uma vez, com as guias em que foi encontrado.

Esta etapa lê o primeiro bloco da página principal já aberta, com até 48
candidatos e 4.096 elementos examinados. Não clica, visita links, abre guias,
consulta metadados, usa credenciais ou cria downloads. Endereços com parâmetros,
fragmentos, indícios conhecidos de autenticação, anúncios, playlists e segmentos
não são incluídos. As extensões são pistas, não uma verificação do conteúdo ou
da disponibilidade. Páginas privadas, perfis adicionais, endereços HTTP e
guias sem um documento compatível já carregado não participam.

Os resultados ficam apenas em memória, por até dez minutos, em até oito guias
ainda abertas. Fechar, navegar novamente ou recarregar uma guia invalida sua
coleta. Entrar na sessão privada ou mudar de perfil descarta a coleção. O menu
indica quando a leitura pode ter coberto apenas parte da página. Este fluxo
não varre páginas recursivamente, nem carrega guias em segundo plano.

## Verificações

- **JVM:** os rascunhos são isolados por perfil, guia, endereço e identidade
  do documento. A troca de URL ou token, pausa durante uma leitura, fechamento,
  expiração e mudança de perfil não publicam resultados antigos. Os limites
  rejeitam o excesso sem sobrescrever um rascunho anterior.
- **JavaScript:** o leitor retorna um único bloco e remove seu observador na
  mesma execução. O teste simula mudança de URL e não realiza rede.
- **No aparelho:** use duas páginas autorizadas com um link em comum, um link
  diferente, um com parâmetros e links suficientes para exceder um bloco.
  Colete as duas guias uma a uma. Confirme no painel que o resultado preserva
  as duas origens, exclui o link com parâmetros e sinaliza a leitura parcial.
  Recarregue uma guia no mesmo endereço e confirme que a captura antiga some.
  Repita alternando rapidamente para Guias, mudando de perfil e entrando na
  sessão privada. Observe se não houve navegação adicional nem tarefas de
  download. Teste físico não substituído pelo teste de sintaxe ou pelo build.
