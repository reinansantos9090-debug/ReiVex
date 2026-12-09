# Seleção de arquivos por magnet

Buscar a lista de arquivos é uma ação P2P separada da confirmação de download.
Para encontrá-la, o cliente pode se conectar aos rastreadores informados e
aos pares descobertos conforme as preferências de torrent. O link recebido
não abre uma conexão por conta própria e um magnet sem pares disponíveis
pode não fornecer a lista; o usuário pode tentar novamente ou escolher todos
os arquivos sem fazer a prévia.

A sessão de prévia usa modo sem pedidos de peças de conteúdo e para ao
receber os metadados. Ela tem espera limitada, pode ser cancelada, não abre
mapeamento de portas nem inicia semeadura, e não cria uma tarefa na fila.
Ela só usa uma pasta temporária do cache do aplicativo, não o destino do
usuário. A prévia respeita as preferências de rede sem medição e carregador.

Depois de o usuário escolher os arquivos, o ReiVex salva os índices nativos
(originais do torrent, incluindo a posição de índices não exibidos) e a
revisão dos metadados verificados. O motor confere a revisão e os hashes e
aplica as prioridades antes de baixar o conteúdo. Um registro com revisão
ausente ou incompatível não vira uma transferência de todos os arquivos.
Torrents híbridos preservam a fonte magnet; a prévia não recria um .torrent
potencialmente incompleto. Peças compartilhadas entre dois arquivos podem
ser necessárias para verificar um arquivo selecionado, mas apenas os
selecionados são exportados.

## Validação

- Revisão estável para a mesma ordem e os mesmos hashes; alteração do hash,
  caminho, tamanho, offset, índice ou ordem invalida a seleção.
- Selecionar por índice nativo; omitir padding; rejeitar prioridade para item
  não selecionado; preservar a escolha após reinício.
- Teste nativo opt-in com par e rastreador locais e arquivos próprios: obter
  metadados sem tráfego de peças, confirmar um membro, verificar bytes do
  membro escolhido e ausência de staging para o outro.
- Aparelho real: cancelar busca, negar rede/carregador exigidos, tentar sem
  pares disponíveis, confirmar download completo e baixar um único membro.
