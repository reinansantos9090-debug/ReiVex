# Recebimento externo de torrents — retomada GitLab

O snapshot GitLab 8ca6272 tinha o parser de torrent:// e a seleção verificada de
arquivos, mas encaminhava a Intent para a tela de torrents com confirmação
intermediária. Esta retomada abre uma Activity translúcida, sem permissão de
sobreposição. O app que enviou o link pode continuar atrás da janela.

- Para torrent:// com índice e magnet com so singleton, o índice original é
  preservado. O parâmetro so não é passado ao motor; intervalos, índices
  repetidos e parâmetros remotos proibidos são recusados.
- A janela consulta em segundo plano somente os metadados de uma seleção
  explícita enquanto está focada e em primeiro plano. O motor mantém as regras
  de rede, energia, rastreadores e integridade. Índice inválido não cai para
  baixar todos os arquivos.
- Adicionar grava a fila pausada sem agendar. Iniciar usa o agendamento já
  existente. Cancelar não cria tarefa. A tela antiga continua acessível dentro
  do app e para arquivos locais .torrent.
- O conteúdo é identificado a partir da URI e título visíveis. Não se tenta
  descobrir hashes por URLs HTTP temporárias ou usar tokens de rastreador na UI.
- A aparência sobre o Nuvio e o fluxo real com conteúdo autorizado ainda devem
  ser testados no Galaxy A15. Nenhum teste de emulador foi adicionado.

## Diagnóstico e meta de metadados

O índice vindo do Nuvio é usado somente depois que o motor valida os metadados
do torrent inteiro. Não há uma requisição por arquivo. Para achar a demora,
separe: tempo para a Intent chegar, tempo até conhecer o primeiro par, tempo
até o recebimento e a validação dos metadados e tempo até aparecer o nome do
arquivo. Não exponha na comparação URLs de rastreadores com credenciais nem
o magnet completo.

Use um torrent próprio com vários arquivos (incluindo o índice 17) e um
seeder disponível. Teste dois casos separadamente: com rastreador configurado
no magnet e com apenas o hash, que depende de descoberta de pares. Compare
ReiVex e ADM no mesmo Galaxy, com a mesma rede, usando o mesmo seeder e
alternando a ordem dos apps. Faça rodadas frias e quentes; registre o tempo
até aparecerem nome, tamanho e arquivo correto e conte falhas separadamente.
Não conte um tempo limite menor como sucesso. A meta de 10 segundos vale
para condições equivalentes; não é garantia se nenhum par tiver metadados.

O teste nativo com rastreador e seeder locais verifica a troca real de
metadados e o índice, mas não comprova DHT público, tempo no Galaxy ou
aparência atrás da janela. Confira também que Cancelar não cria tarefa, que
Adicionar deixa pausado, e que Iniciar baixa apenas o arquivo revisado,
com o Nuvio novamente ativo quando a janela fechar.

## Inicialização a frio do DHT

Na revisão nativa de libtorrent usada pelo app, a sessão pode começar
antes de terminar a resolução de DNS dos roteadores DHT. Se o magnet for
retomado nessa janela, a primeira consulta não ganha prioridade e pode
ficar para depois do prazo da prévia.

Para magnet v1 simples (campos de hash e de nome, sem rastreador),
com DHT ligado e modo anônimo desligado,
a prévia mantém o mesmo handle pausado até a instância DHT iniciar.
Desse ponto, a retomada única deixa a biblioteca priorizar a primeira
consulta. Isso não modifica o prazo total da prévia, os endereços dos
roteadores nem as regras de rede. Também não espera que a tabela esteja
populada e não dispara consultas adicionais. O diagnóstico
`DHT_STARTUP_WAIT` indica que a prévia esperou o início da instância;
não comprova resposta do DHT, descoberta de pares ou sucesso.

Para validar no aparelho, compare um magnet autorizado sem rastreador
na primeira abertura (DHT frio), numa repetição e com um rastreador
explícito como controle. Registre os sinais de diagnóstico e diferencie
o início da consulta, a conexão com pares e o recebimento de metadados.
