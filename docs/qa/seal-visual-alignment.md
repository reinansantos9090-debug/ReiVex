# Padrão Material You do ReiVex

Referência visual oficial: [Seal, revisão 5a4f5fb](https://github.com/JunkFood02/Seal/tree/5a4f5fb920e668424b4ffffa321d36f269c2e019).
A pesquisa comparou o tema, cores dinâmicas, tipografia, formas, componentes
de lista, navegação de configurações e capturas oficiais. A implementação
é independente: usa a biblioteca Material 3 já presente no ReiVex. Não
incorpora código, recursos, marcas, motores ou dependências do Seal.

## Padrão adotado

- Cores do dispositivo em Android compatível; fallback verde tonal,
  claro ou escuro conforme a preferência já salva. Escuro não é AMOLED
  preto. Paletas de dois aparelhos podem diferir.
- Hierarquia tipográfica Material 3; botão, interruptor, ícone, barra,
  seleção, diálogo e superfície usam papéis semânticos de cor.
- Navegação inferior e trilho, ferramentas, downloads, fila e categorias
  usam superfícies tonais. Configurações tem cabeçalho amplo que recolhe,
  linhas planas com ícones e hierarquia de preferências.
- As telas secundárias e avançadas compartilham o tema e componentes de
  títulos, seções, botões, navegação e confirmações. A cor também é aplicada
  ao widget sob controle do ReiVex.
- Mantêm-se ordens/rotas do navegador normal e privado, coordenadas e
  ações dos botões, níveis de menu, isolamento e permissões. Nenhum site
  passa a receber a paleta do app por causa dessa mudança.
- O player de vídeo recebe a paleta, tipografia e formas anteriores no
  host. Não mudam controles, gestos, reprodução, Layout XML, PiP ou motor.

## Conferência antes de considerar aprovado no aparelho

No Galaxy A15, testar claro e escuro, retrato e paisagem, fonte maior
e uso do teclado nas configurações. Comparar menu ⋮, guias, navegação
privada e acesso aos botões com a versão anterior. Percorrer fila
enquanto há downloads ativos, abrir ferramentas, arquivos, backup e
torrent, conferir toques e medir lentidão/quadros perdidos na mesma
carga. Verificar player interno e abertura pelo Android, inclusive PiP.
Um build aprovado não substitui essa medição física.

## Conferência tela por tela

Além da base tonal, houve ajuste direto nas cinco abas e em subtelas:
arquivos e gerenciador; fila e janelas; navegador, inicial, guias, menus,
sessão privada, pesquisa, favoritos, galeria/captura e pacote; páginas
offline e destaques; preferências de aparência, apresentação, rede,
autenticação, conexões, energia, avançado, destino e nome; checagem,
SFV, Metalink e diagnóstico; lista de torrents, entrada externa,
pares, peças, rastreio, opções e pesquisa; ZIP local/remoto, galeria,
documentos, APKs, conversão, inspeção e legendas; RSS, atividades,
credenciais, transferência local, SFTP, FTPS, WebDAV e backup protegido.
Os outros destinos em uso já recebem a aparência pelos componentes
comuns; não substituir seletores ou permissões que pertencem ao Android.

A revisão não atribui similaridade pixel a pixel a ferramentas que não
têm equivalente no Seal. Posições e ações do navegador, operações e
preferências do app, e controles originais do player são critérios de
preservação, não áreas para reorganizar.
