# Comparação visual: ReiVex e Seal

Referência: [código oficial do Seal 5a4f5fb](https://github.com/JunkFood02/Seal/tree/5a4f5fb920e668424b4ffffa321d36f269c2e019) e os cinco prints comparativos fornecidos por Reinan no Galaxy A15. As medidas de cor são pixels de JPEG, não uma especificação universal do Seal. Nenhum código GPL, recurso visual, marca ou dependência do Seal foi incorporado ao ReiVex.

## Diferenças observadas no aparelho antes da correção

| Superfície | ReiVex anterior | Seal no mesmo aparelho | Correção |
|---|---|---|---|
| Canvas em Downloads, Configurações e Downloads e torrents | Quase preto (#010101 na amostragem) | Cinza escuro (#131315) | Paleta escura fixa ancorada na captura; escala tonal também no modo opcional de papel de parede |
| Configurações | Busca ocupava linha inteira, títulos compactos e margem próxima da borda | Título expandido, bloco de conteúdo central e ícones arredondados | Busca transferida para a barra; coluna central de até 520 dp; título displaySmall e +24 dp de altura no nível principal |
| Itens de configuração | Ícones brancos/azuis, textos e alturas de dois padrões | Ícone tonal de 24 dp, borda de 16 dp, título titleLarge, apoio bodyMedium, 20 dp na vertical | Linhas de entrada reproduzem as medidas da referência; preferências secundárias usam as medidas do componente correspondente |
| Submenus | Cabeçalho compacto | Nas preferências do Seal, barra ampla que pode recolher | Barra expandida e recolhível, compacta em janela de baixa altura ou enquanto se pesquisa |
| Downloads | Cabeçalho pequeno, botão azul vivo e bloco de métricas muito contrastado | Barra ampla no histórico, FAB de superfície acentuada, planos tonais | Barra recolhível, FAB tonal com ícone de download e métrica em superfície neutra |

O seletor de cor dinâmica não afeta o navegador nem o player. O motor do Android fornece os acentos quando essa opção é ativada; as superfícies seguem a rampa de luminâncias da referência. Não presumir que dispositivos ou papéis de parede diferentes produzam o mesmo resultado.

## Organização e exceções

- A edição mantém as cinco abas e seus destinos. O Seal usa menu lateral no compacto e trilho em telas largas; os componentes são adaptados à navegação já estabelecida pelo ReiVex, não importados com novos destinos.
- O navegador normal e privado recupera os arquivos visuais da revisão anterior ao Seal (`3f53506f`). O ponto de entrada recebe tema próprio com os tokens anteriores; diálogos e botões compartilhados respeitam essa exceção. A integração com a fila e o Download Inteligente não mudou.
- O player original mantém controles, gestos, arquivos de layout, tema isolado e reprodução. A janela de pareamento de torrent permanece translúcida por definição, não é um canvas AMOLED.
- Imagens, vídeos, páginas de sites, sistema Android e pixels internos de códigos QR não recebem recoloração.

## Evidência exigida antes de aprovar a aparência

Comparar a compilação nova no Galaxy A15, nas mesmas condições de fonte, escala de tela, tema e papel de parede das cinco referências. Fazer uma passagem separada em claro/escuro e em retrato/paisagem. Registrar as diferenças restantes em vez de considerar o build como validação visual.

1. Configurações: raiz, seis grupos, aparência, armazenamento, todos os submenus de downloads e rede, autenticação, privacidade, backup e opções avançadas.
2. Downloads: lista vazia/ativa, filtros, detalhes, fila e estados, botão de adicionar, formulários, seletores, torrent e janela recebida de outro app.
3. Arquivos: categorias, gerenciador, galeria, leitor, compactados, menus e operações. Separar a verificação do player, cuja aparência deve continuar igual à original.
4. Ferramentas: diretório, verificação, RSS, agendamentos, transferências locais, FTP/FTPS, SFTP/WebDAV, biblioteca offline, backup e confirmações.
5. Navegador: comparar abertura, barra, menus, configurações internas, guias e sessão privada com o **ReiVex anterior ao Seal**, não com o Seal.

A comparação física pós-correção permanece em aberto até haver novas capturas do APK validado. A comparação de medidas no código e os testes locais não substituem essa etapa.

## Rodada adicional

- Não há opção AMOLED nas configurações nem consulta de busca para “AMOLED” ou “preto AMOLED”. Escuro continua disponível, mas usa a paleta tonal do ReiVex. O preto legado fica isolado no navegador e no player, conforme as exceções.
- A fila HTTP e os torrents passam a compartilhar cartão de tarefa (forma padrão Material 3 e 16 dp internos), com indicador circular de 24 dp e traço de 5 dp, conforme a referência de tarefas do Seal. O cartão principal de download mantém a opção de espessura e posição da barra.
- A lista de arquivos usa linhas planas e ícones arredondados de 24 dp; o estado vazio dos downloads usa a hierarquia centralizada e um glifo existente do ReiVex. O conteúdo e os cliques não mudam.
- A barra compacta de ferramentas e subtelas, as linhas de navegação das ferramentas, as folhas de seleção e os diálogos usam as medidas e os padrões Material do Seal. Esses ajustes não alteram os componentes do navegador ou do player.

## Ajustes finais: ícones e transições

- Conferência por rota: Configurações e busca, Navegador (catálogo de
  configurações, visualização de sites, bloqueio e privacidade), Ferramentas,
  Downloads e Fila, Arquivos, Torrents e seus ajustes, registros, modo offline,
  apresentação, armazenamento, atalhos, avisos e opções avançadas. Ações
  distintas nas mesmas listas receberam glifos Material Rounded diferentes;
  um mesmo comando continua reconhecível quando aparece em mais de um lugar.
  O teste do catálogo valida unicidade e estilo em Configurações, Privacidade
  e Ferramentas. Valores de um único seletor mantêm a seleção nativa.
- Somente a rota ativa é composta, sem zoom, fade nem interpolação de tamanho
  na entrada e saída de Ferramentas, submenus e outras rotas do shell. O estado
  salvável de cada destino e a pilha de Voltar foram preservados. Não se
  desativaram indicadores de progresso, feedback de toque ou transições do
  sistema. A sessão privada e o player não foram alterados. As preferências
  compartilhadas com o navegador conservam o visual anterior no host dele.
- Verificar no A15: abrir e fechar Ferramentas e duas subtelas rapidamente,
  trocar entre as abas, voltar de Privacidade e confirmar que nenhum controle
  muda de posição ou ação no navegador normal ou privado.

## Navegador: visual Seal, barra inferior preservada

- A revisão `e7ab6b7` é a referência visual do navegador normal e privado. A inicial, endereço, menus, guias e superfícies voltam a esse padrão. A paleta não altera a calibração posterior das outras abas.
- A barra inferior mantém implementação, callbacks, cores, tipografia, formas, posições e espaçamentos de `d4cfd394`. Isso inclui estados habilitados e desabilitados, contagem de guias, toque longo, atualização e parar carregamento. A personalização salva não mudou.
- No Galaxy A15, comparar a barra com o print de referência e testar suas cinco ações nas duas sessões. Conferir fundo, menus e comportamento com o teclado aberto. As demais telas, o player e a navegação direta da revisão de ícones não foram revertidos.
