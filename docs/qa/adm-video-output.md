# Saída de vídeo: arquivo direto, transmissão e conversão local

O [anúncio do ADM publicado pelo desenvolvedor na Google Play (russo)](https://play.google.com/store/apps/details?hl=ru&id=com.dv.adm)
confirma downloads M3U8 e MPEG-DASH. O [site de suporte indicado pela loja](https://advancedapp.kz/)
documenta o download direto e a interceptação de MP4. Esses materiais não
comprovam um seletor MP4/MKV, o algoritmo de remultiplexação nem o tratamento
de todas as faixas do ADM. MP4/MKV aqui atende aos requisitos do ReiVex,
não é alegação de cópia do menu ou de paridade no dispositivo.

## Contratos da implementação

- Arquivos HTTP diretos mantêm o contêiner e os bytes recebidos. A extensão
  MP4, MKV ou TS por si só não habilita conversão. A identidade, hash e
  retomada desses downloads seguem [os testes de formatos diretos](direct-download-formats.md).
- **Configurações avançadas → Vídeos e legendas → Formato de saída das
  transmissões** define MP4 ou MKV para novas tarefas. A configuração é
  registrada na fila; não muda o formato de uma tarefa já iniciada.
- Áudio e vídeo são copiados em vez de recodificados quando o contêiner
  permite. Não publicar nome MP4/MKV sobre um TS. Se mantiver o TS original
  por configuração, a interface explica o motivo.
- **Ferramentas → Converter mídia** distingue cópia completa das faixas
  (MP4 ou MKV) de compactação de MP4/extração de áudio M4A e recorte.
  A cópia sem recodificação não modifica o original e não promete recorte.
- Não alterar as proteções de transporte, sessões de navegador ou DRM.
  Playlist ao vivo, WebView, mídia protegida e fontes fora do suporte não
  são tratadas como teste aprovado.

## Ensaio de contêiner em Linux

Com uma amostra criada para o teste (H.264, duas trilhas AAC rotuladas
`por` e `eng` e uma legenda WebVTT), o FFmpeg Linux manteve o mesmo
SHA-256 dos pacotes codificados de cada trilha de áudio e vídeo quando
gravou MKV ou MP4. O MKV aceitou WebVTT sem converter a faixa. O muxer
MP4 deste ambiente recusou WebVTT direto e aceitou texto de legenda
representado como `mov_text`, sem tocar nos codecs de áudio e vídeo.
O ensaio não é prova de estilos/legendas gráficas, nem substitui
verificar tempos, idiomas e trilhas no Android. A escala de tempo e
o padding inicial do áudio podem ser representados de forma diferente
pelos contêineres, mesmo sem alterar o conteúdo dos pacotes codificados.

Referência técnica: [documentação de seleção e streamcopy do FFmpeg](https://ffmpeg.org/ffmpeg.html#Stream-copy).

Também foram geradas e desmontadas duas fontes finitas, HLS fMP4 e DASH
estático de período único, cada uma com vídeo H.264 e áudio AAC alternativo
em português e inglês. Os segmentos locais dessas duas fontes geraram
MP4 e MKV no FFmpeg Linux (quatro montagens), preservando os idiomas e
os hashes dos pacotes de todas as três faixas. Nenhum site remoto, áudio,
vídeo ou legenda de terceiros foi usado no ensaio.

## Roteiro de aparelho

1. Baixar o mesmo arquivo MKV e TS por links diretos com a preferência
   definida em MP4 e em MKV; comparar nome, bytes e hash do original.
2. Usar fontes de teste próprias HLS e DASH com áudio alternativo, em MP4
   e MKV; alternar os idiomas, procurar o fim do vídeo e conferir duração.
3. Incluir uma legenda compatível e confirmar texto e sincronização.
   Repetir com faixa não representável: deve falhar de modo explícito
   ou manter o TS se autorizado, sem publicar arquivo incompleto.
4. Pausar e retomar durante transferência e durante a publicação.
   Conferir a preferência, limites de velocidade e duração da mídia.
5. Em Converter mídia, tentar salvar sobre o original e cancelar no meio
   de uma cópia opcional. Checar que o arquivo original continua íntegro
   e que um arquivo interrompido não aparece como sucesso.
