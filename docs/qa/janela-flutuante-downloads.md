# Janela flutuante de progresso

ReiVex → Configurações → Geral → Janela flutuante de progresso. Exige
Android 8 ou superior. O recurso fica desligado na primeira instalação.
O aplicativo só abre a tela de permissão de sobreposição quando solicitado
pela opção correspondente. Após conceder a permissão no Android, ative
a janela no ReiVex. Desligar a preferência remove a janela sem alterar
permissões nem transferências.

- Exibe apenas a quantidade de downloads ativos e, quando é conhecido,
  o percentual agregado dos dados. Transmissões sem total conhecido não
  mostram um percentual inventado. A janela pode mostrar “Finalizando”.
  Não são mostrados nomes, caminhos, links, credenciais ou notificações.
- Posição em seis pontos (esquerda/centro/direita, topo/base), largura,
  altura, opacidade e cores de fundo/progresso são preferências locais.
  Tamanho de tela e fonte podem limitar as dimensões reais. A prévia
  nas configurações é claramente identificada como amostra.
- Não acrescenta serviço, trabalho, acesso à rede ou leitura da base.
  Observa somente as mesmas informações locais já publicadas para a
  interface, com atualização de percentual limitada. Sai de cena ao
  voltar ao aplicativo, ao não haver downloads ativos, ao ser desligada
  ou quando o Android revoga a permissão.
- A janela não captura toques nem foco. Seu teto de opacidade respeita
  também o limite do Android para passagem de toques no Android 12+.
  O Android pode esconder janelas flutuantes em aplicativos e telas
  protegidas; o ReiVex não tenta contornar esse comportamento.
- Acompanha a fila de downloads do ReiVex; não inclui a fila de semeadura
  de torrents. As notificações existentes não mudam.

## Roteiro de teste no Android

1. Instalação limpa: confirmar desligado e sem solicitação de permissão.
2. Abrir a permissão, cancelar e testar que não aparece janela. Conceder,
   voltar, ativar e iniciar um download próprio. Abrir outro aplicativo e
   confirmar que só aparece a contagem e o progresso conhecido.
3. Alterar posição, dimensões, cores e opacidade; rotacionar, aumentar a
   fonte e reproduzir em tela dividida. Confirmar que o app de baixo
   recebe toques, inclusive sobre a área coberta pela barra.
4. Pausar/cancelar/concluir e confirmar a remoção quando não restar
   download ativo. Retomar um download e testar também fonte sem tamanho.
5. Desligar a preferência e revogar a permissão com download ativo.
   Conferir que não fecha a transferência, não reaparece sem consentimento
   e não solicita permissão automaticamente.
6. Testar as telas que ocultam overlays, incluindo permissões do Android.
   Não deve haver ação de transferência por tocar na área da janela.

## Ajustes de dados e posicionamento

- **Modo de progresso:** agregado calcula o percentual pelo total de
  bytes de todos os downloads ativos quando todos os totais são conhecidos.
  O modo individual fixa um download ativo até ele terminar ou ser pausado;
  só então mostra o próximo. O indicador de quantidade, se escolhido, segue
  refletindo toda a fila ativa em ambos os modos.
- **Dados exibidos:** quantidade ativa, percentual, estado, tamanho
  recebido/total, velocidade medida e quantidade em espera, além da barra
  opcional. Tamanho e taxa não aparecem por padrão. Valores não medidos não
  viram zeros ou estimativas. Nenhum modo identifica nomes de arquivos,
  caminhos, links, perfis ou histórico.
- **Aparência:** cor e tamanho de texto independentes, altura mínima de
  linha, altura mínima da janela, cores da barra e fundo e opacidade.
  A altura real pode se adaptar ao tamanho de fonte do aparelho e limitar
  as últimas linhas quando a área em paisagem não comportar tudo.
- **Âncoras e deslocamento:** topo/base e esquerda/centro/direita, com dois
  deslocamentos em dp. Nos cantos, o deslocamento aproxima a janela do centro
  a partir da borda escolhida. No meio, horizontal negativo move à esquerda
  e positivo à direita. Os limites são recalculados ao girar ou redimensionar
  a janela, deixando todo o retângulo dentro da área segura do display.
- **Teste adicional no aparelho:** usar dois arquivos próprios com tamanhos
  distintos; trocar entre os modos e terminar/pausar o selecionado; ligar e
  desligar cada tipo de informação; testar os quatro cantos com deslocamentos
  altos e combinar fonte ampliada, retrato/paisagem e navegação por gestos.
