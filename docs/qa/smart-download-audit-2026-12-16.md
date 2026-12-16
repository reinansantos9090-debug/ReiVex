# ReiVex — Download Inteligente: correções da auditoria (2026-12-16)

Base da mudança: `main` em `706bc04c13121b676e2a52e9ff92f865d6c2e954`.

## Correções incluídas

- A limpeza de títulos remove somente o sufixo reconhecido `Animes Online` / `Animesonline.io`. Travessões e barras verticais que façam parte do título não são descartados indiscriminadamente.
- Uma URL de vídeo opaca ou com nome genérico (por exemplo, `videoplayback`, `video.mp4` ou `download.mp4`) pode usar o título útil da página quando o MIME, a extensão, o manifesto ou a evidência do player confirmam que se trata de mídia de vídeo.
- Um nome significativo declarado pelo servidor continua tendo preferência. APK, PDF, ZIP, áudio e outros arquivos comuns não recebem nomes de episódios apenas por estarem hospedados em uma página de anime.
- A lista de mídias encontradas usa a mesma política de identidade para mostrar o nome amigável do candidato direto, evitando exibir apenas um token ou nome genérico de CDN.
- A descoberta JavaScript e a expansão HLS aceitam alturas numéricas válidas entre 90p e 4320p somente para candidatos classificados como vídeo/HLS/DASH; dimensões de capas não geram qualidade.
- Capas JPG/PNG/WebP, APKs, documentos e arquivos compactados têm classificações separadas e filtros próprios.
- Respostas HTTP 206 sem Range solicitado são aceitas pelo HLS somente quando Content-Range comprova que o corpo representa o recurso completo.
- O diagnóstico de compatibilidade do WebView informa separadamente o canal `WEB_MESSAGE_LISTENER` e o recurso `DOCUMENT_START_SCRIPT`. A captura inteligente só é reportada como disponível quando ambos existem.

## Limites intencionais que permanecem

- Não há tentativa de contornar DRM, restrições de autenticação ou controles de acesso.
- A captura não repete requisições POST para tentar reconstruir mídia, não transforma conteúdo `blob:` em arquivo remoto e não inspeciona Shadow DOM fechado.
- HLS continua limitado aos tipos de playlist, criptografia e montagem que o motor valida; transmissões ao vivo, descontinuidades e combinações de faixas não suportadas podem ser recusadas.
- A montagem DASH continua limitada a manifestos estáticos de um período contínuo e aos formatos de faixas atualmente aceitos. A seleção completa de todas as representações DASH ainda não é oferecida.
- URLs assinadas podem expirar ou exigir cabeçalhos/sessões que o provedor não permita reutilizar. O app não pode garantir renovação universal nem retomada quando o servidor não confirma a identidade da representação.
- Provedores SAF, cartões SD, versões de WebView e players de terceiros exigem validação nos ambientes correspondentes. Testes locais não comprovam compatibilidade com todos os sites.

## Regressões cobertas nesta mudança

- Título de episódio com travessão interno, sufixo de site e numeração explícita.
- Nome amigável em vídeo direto do tipo Google Video com MIME `video/mp4`.
- Nome de página simples como `one-piece-heroines-dublado` quando a URL só oferece `video.mp4`.
- Preservação de nomes reais de arquivos diretos e de arquivos comuns.
- Capas JPG quadradas não são promovidas a vídeos; APKs, imagens, documentos e compactados preservam suas categorias.
- Variantes HLS com alturas 2880p e 4320p.
- Resposta HLS 206 completa aceita; 206 parcial ou sem faixa completa é recusada.
- Controles de player com rótulos 2880p e 4320p, rejeitando valores abaixo/acima do intervalo.
- Diagnóstico da captura quando cada um dos recursos WebView está ausente.

## Validação manual ainda necessária

Após a CI, testar no aparelho Android:

1. Em uma página com capas JPG e links APK, confirmar que a lista exibe imagem e aplicativo em categorias separadas.
2. Em Send.now, revisar um vídeo direto com nome de URL genérico e conferir a extensão e o nome final antes e depois do download.
3. Em AnimeOnline.io, revisar o episódio `Star Wars: Visions Presents – The Ninth Jedi Dublado 01` e confirmar que o título e o episódio são preservados.
4. Repetir com APK, PDF, ZIP, áudio e um vídeo cujo servidor forneça um nome explícito, confirmando que esses nomes não são substituídos.
5. Em um player de teste, conferir a seleção 720p, 2880p e 4320p, além de um rótulo inválido.
6. Abrir Compatibilidade do WebView e verificar o estado dos dois recursos de captura.
7. Interromper e retomar um download em servidor controlado que forneça ETag forte e respostas Range coerentes.

Também é necessário confirmar em servidor de teste que HLS avança bytes em segmentos 200 e 206 completos e recusa 206 incompletos.
CI verde, quando obtida para o SHA da PR, comprova os testes e a compilação automatizados executados pelo workflow; não substitui os testes físicos acima.

A validação de tipos também rejeita conflitos de categoria: uma extensão `.jpg` não é aceita como vídeo por receber `video/mp4` ou por conter dimensões no nome; a qualidade só é exibida para vídeo, HLS e DASH.
