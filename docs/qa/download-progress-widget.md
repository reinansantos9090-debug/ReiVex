# Widget de downloads do ReiVex

Adicione **Downloads do ReiVex** pelo seletor de widgets da tela inicial do
Android. Ele não é instalado automaticamente. Remova-o pelo mesmo launcher.

- Mostra as contagens agregadas de downloads ativos (inclui preparação e
  salvamento) e aguardando (fila e novas tentativas). Pausados e registros
  encerrados não entram nessas contagens. Torrents têm uma fila separada.
- O percentual ponderado por bytes só aparece quando todos os downloads ativos
  estão recebendo bytes e têm tamanhos exatos e coerentes. Não usa estimativas
  de transmissões adaptativas nem promete a conclusão da gravação.
- O widget reaproveita os estados que o próprio ReiVex já publica. Só assina
  essas atualizações quando há um widget na tela inicial. Não adiciona
  consultas à fila, serviços ou sincronização periódica. Mudanças apenas no
  percentual são limitadas a uma atualização a cada quatro segundos; mudanças
  de estado são publicadas imediatamente. Após o encerramento forçado do
  aplicativo pelo Android, o launcher pode manter a última visualização até
  a fila ser publicada novamente.
- O botão **Abrir Downloads** abre a área de downloads. Pausar, retomar e
  excluir continuam dentro do app; o widget não expõe comandos de escrita.
- A tela inicial recebe apenas contagens e, quando disponível, percentual.
  Não recebe nomes, origens, links, pastas, perfis ou credenciais. O widget
  não é publicado para tela de bloqueio e não envia esses dados a um host
  que declare outra categoria.

Verificação em dispositivo: adicione dois widgets e inicie downloads com e sem
tamanho conhecido. Confira os dois widgets, pausa, salvamento, saída da tela
principal, encerramento e nova abertura do ReiVex, remoção de ambos e o botão
do widget no launcher. Confirme que a tela de bloqueio não ganha informações
da fila e que o launcher consegue renderizar a barra e o texto (inclusive
com fonte ampliada).

Referência: [Widgets básicos do Android](https://developer.android.com/develop/ui/views/appwidgets).
