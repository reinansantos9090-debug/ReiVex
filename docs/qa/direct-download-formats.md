# Identidade e integridade de downloads diretos

Descoberta de links, sugestão do nome, publicação do arquivo e categoria
usam evidências diferentes. Um link visível do tipo arquivo pode ser
oferecido pelo Download Inteligente sem sondagem adicional ou início
automático. A classificação da página nunca autoriza executar ou instalar
um arquivo.

1. Nome escolhido pelo usuário fica como ele o confirmou. Para nomes
   automáticos, o ReiVex examina `Content-Disposition` (incluindo
   `filename*`), extensão explícita na origem, destino depois do
   redirecionamento e tipo específico. O cabeçalho é uma sugestão de nome:
   caminhos, caracteres impróprios e controles de direção de texto não
   chegam ao nome salvo. Consulte [RFC 6266](https://www.rfc-editor.org/rfc/rfc6266.html).
2. Quando evidências não identificam a extensão, preserva a indicação
   original ou um nome genérico. Assinatura ZIP não prova APK, APKM, EPUB
   ou DOCX. Caixa `ftyp` genérica não prova vídeo MP4. A categoria não é
   autorização de instalação de APK dividido.
3. Arquivos diretos mantêm os bytes recebidos, incluindo MKV, AVI, WebM e
   áudio M4A. A conversão não é uma etapa automática do download direto.
   Transmissões HLS/DASH e captura do player têm fluxos separados, incluindo
   as preferências de conversão.
4. Em novas respostas com ETag forte, o prefixo salvo fica associado também
   ao mesmo recurso efetivo. Uma retomada não anexa bytes de outro destino
   quando apenas o ETag coincide. Hash anunciado ou fornecido é conferido
   sem publicar o arquivo divergente.

## Ensaios

`DirectDownloadFormatEngineTest` usa dois servidores HTTP locais em portas
diferentes. Solicita arquivos reais pequenos com redirecionamento para um
caminho sem extensão; mescla respostas `Content-Disposition: filename*`,
MIME genérico e específico, e resposta sem comprimento explícito. Compara
os nomes e os bytes publicados no Android simulado JVM, confirma que a
credencial não atravessa a mudança de origem, e rejeita um SHA-256 errado.
Os recursos do teste não são distribuídos no APK de produção.

O ensaio cobre APK de teste, invólucros de transporte APKS/APKM/XAPK,
JPG/PNG/WebP/GIF, MP4/MKV/WebM/AVI, MP3/FLAC/AAC/WAV/OGG/M4A,
PDF/EPUB/DOCX e ZIP/RAR/7Z. Não instala pacotes nem afirma que todos os
provedores de rede se comportam do mesmo modo. Aplicativos, navegadores
privados, arquivos com histórico anterior e permissões da pasta escolhida
podem exigir validação no Galaxy A15. Para medir 1DM/ADM e quedas no
Candy Browser, use [o roteiro separado](github-assets-and-share.md).

## Confirmar nome e destino de um download novo

- Com uma regra por extensão, confira que um nome explícito de arquivo direto
  em uma resposta válida pode atualizar a sugestão antes de enfileirar. A regra
  usa o domínio do link inicial, não o do servidor de redirecionamento. A
  sugestão não exige nova consulta nem muda um destino escolhido manualmente.
- Durante a atualização do nome ou da pasta, uma confirmação antiga não deve
  enfileirar o novo par. Uma pasta sugerida por regra precisa estar identificada.
  Para uma pasta já definida cujo nome o Android não informe, a confirmação
  explícita deve manter a mesma pasta ou permitir trocá-la por **Usar padrão**.
- Troque o endereço ou as credenciais durante uma revisão e confira que a
  evidência antiga não muda o destino do pedido novo. Teste uma resposta HTML,
  um HEAD recusado e um manifesto redirecionado. O que foi confirmado no
  formulário não impede o tratamento existente de colisões de nomes nem altera
  a pasta de uma tarefa já gravada.
