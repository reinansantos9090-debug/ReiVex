# ReiVex: evolução da captura e pendências da #47

Base do GitLab: `89421895`, depois do merge da janela do Nuvio. Esta frente
progride numa branch e MR únicos. Não compor 141 + 150 + 125 como 416 funcionalidades
distintas: as listas se sobrepõem e incluem validações, ampliações e entradas antigas.

## Primeiras entregas

- Players tocados/reproduzidos com interação recente têm evidência mais forte:
  duração abaixo de dois minutos e retrato deixam de ser exclusões absolutas.
  Players escondidos, anúncios conhecidos e autoplay silencioso em loop
  continuam fora. Duração desconhecida não é tratada como zero nem como
  download validado. A captura é somente uma sugestão; nunca enfileira sozinha.
- Descoberta sob Shadow DOM aberto, com limites de varredura e sem ler raízes
  fechadas. Interação é vinculada à origem efetiva do vídeo/elemento;
  a revisão da página continua sujeita às guardas de guia, perfil e sessão.
- O arquivo automático capturado ainda passa por verificação local de formato
  e duração, com tolerância menor para clipes curtos e tratamento de rotação.
  Para HLS o manifesto precisa corresponder à duração do player; não existe
  contorno de DRM nem gravação ao vivo nesta etapa.
- Pacote: extensão, domínio com subdomínios opcionais, faixa de tamanho,
  MIME e duração quando informados, ordem por tamanho/domínio e seleção
  dos itens visíveis que preserva a seleção oculta. Totais confirmados são
  apresentados separadamente de estimativas. Nenhum filtro dispara sondagens.
- A inspeção de arquivos locais usa idioma, FPS e transferência de cor reais
  quando o Android os informa. Não representa inspeção remota de um candidato.
- D20 em parte: backup cifrado de links diretos sem sessão, restaurados
  pausados. Não inclui credenciais, cookies, arquivos parciais, torrents ou
  filas especiais. Não declarar D20 integral.
- D08: o código anterior já enfileirava WebDAV. O trabalho remanescente é provar
  retomada e segurança em rede real, disponibilidade do servidor e restrições
  de gravação/autenticação antes de declarar suporte integral.

## Próximas prioridades e critérios para não simular completude

1. **Captura local por aplicações web**: `blob:`, `data:`, objetos Canvas e
   downloads iniciados por POST pedem uma transferência explícita, delimitada
   por origem, aba, gesto, tamanho e cancelamento. Não reenviar POST, obter
   cookies de outra sessão ou criar ponte genérica que aceite arquivos arbitrários.
2. **Mídia adaptativa**: consolidar grupo/qualidade DASH, áudio, legendas, codecs e
   duração desconhecida usando sinais reais. Manifestos e segmentos não são a
   mesma coisa. Mostrar bloqueio DRM sem tentar contorná-lo. Gravação ao vivo é
   uma operação nova, com limites e somente sobre conteúdo autorizado.
3. **Grabber e galerias**: primeiro capturas limitadas de guias/URLs selecionadas,
   depois expansão com autorização clara, domínio, limites, progresso,
   deduplicação, pausa e recuperação. Não navegar automaticamente para hosts
   fora do escopo; não promover anúncios, ícones e segmentos a download completo.
4. **Renovação**: validar identidade antes de reaproveitar bytes; distinguir
   acesso negado, servidor indisponível e expiração. Não reaplicar cookies ou
   autorização em outra origem. Lotes devem respeitar fila, retomada e limites.
5. **Privacidade e rede**: DNS seguro, proxy e WebRTC dependem do WebView e do
   isolamento de perfis. Se a API não permitir cumprir isso, documentar o
   impedimento específico; não apresentar um interruptor sem funcionamento.
   Manter descoberta LAN autenticada e controle remoto explicitamente autorizado.
6. **Arquivos/transferências antigas**: fechar recuperação/reciclagem sem perda,
   SMB/NAS com consentimento do servidor, mover torrents sem perder peças e
   integração real da lista de bloqueio de IP na sessão torrent compartilhada.
   FTP/SFTP e espelhos têm recortes parciais; nunca trocar fonte depois de
   receber bytes sem provas de identidade adequadas.
7. **Validação física**: comparar precisão, velocidade, memória e bateria em
   condições iguais no Galaxy A15 com ADM/1DM; fixture e APK debug não comprovam
   paridade. Nenhum teste em emulador é incluído.
