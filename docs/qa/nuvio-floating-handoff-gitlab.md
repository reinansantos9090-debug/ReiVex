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
