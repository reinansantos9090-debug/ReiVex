# Informações técnicas da mídia local

Em **Ferramentas → Informações da mídia**, o usuário escolhe explicitamente um
áudio ou vídeo nos provedores locais SAF autorizados. O leitor usa o descritor
já concedido pelo Android, não altera o arquivo e não inicia rede.

Além dos campos existentes, cada faixa pode mostrar:

- Família do codec identificada pelo MIME real da faixa. MIME desconhecido
  continua visível sem inventar nome de codec, perfil ou nível.
- Tag de idioma declarada pelo extrator, sem tradução ou inferência pelo nome.
- FPS informado pelo MediaFormat, inteiro ou fracionário. O valor não é uma
  medição do FPS de reprodução ou uma promessa de taxa constante.
- Transferência de cor declarada (Linear, SDR, PQ/ST2084 ou HLG). PQ/HLG são
  apresentados como **sinal HDR**, não como certificação HDR10/Dolby Vision,
  prova de metadados estáticos/dinâmicos, nem capacidade do aparelho de exibir HDR.

Campos ausentes, não finitos ou fora dos limites permanecem desconhecidos.
Não inferimos HDR de HEVC, resolução ou profundidade de cor. A inspeção continua
limitada a 32 faixas; proteção de permissões, limites e liberação dos recursos
originais permanecem ativos. Esta ferramenta não inspeciona URLs detectadas no
navegador nem expande o acesso a documentos remotos.

Referência oficial:
https://developer.android.com/reference/android/media/MediaFormat

Verificação física pendente: escolher arquivos próprios com AVC/HEVC/AV1,
idiomas e FPS fracionário, PQ/HLG/SDR e arquivos sem essas informações; confirmar
que os valores do extrator aparecem sem substituir ausências por estimativas.
Testes de política cobrem os campos válidos, desconhecidos e inválidos e a
supressão de atributos exclusivos de vídeo nas faixas de áudio.
