# Salvar um arquivo gerado pela página

Em páginas HTTPS abertas diretamente pelo ReiVex no perfil **Padrão**, o
menu pode mostrar **Salvar arquivo gerado**. A opção exige suporte do
WebView à execução isolada e uma navegação principal confirmada na mesma
origem e no mesmo documento. Não recarrega a página para tentar aparecer.

1. Abra o menu e toque em **Salvar arquivo gerado**. A lista mostra
   links de download `blob:` que estão visíveis no documento principal.
2. Escolha um arquivo (até 4 MiB). O ReiVex lê apenas a opção escolhida
   e mostra nome, tamanho e tipo declarado antes de salvar.
3. Toque em **Escolher destino** e escolha a pasta no seletor do Android.
   O arquivo não é aberto nem instalado. Nenhuma permissão de pasta é
   persistida e não há item na fila de downloads.

A opção não aparece em modo privado, perfis adicionais, iframes, páginas
restauradas e destinos redirecionados. Não captura botões que geram links
invisíveis, transmitem mídia ou enviam formulários. Um objeto removido,
um arquivo que excede o limite ou uma mudança de página cancelam a leitura.
Os links `data:` continuam com o fluxo existente de toque prolongado.

## Verificação no aparelho

Com um WebView atualizado, use uma página HTTPS controlada com links
`a[download]` para um TXT, PNG e PDF gerados localmente. Abra digitando a URL
completa do documento. Compare os arquivos salvos com os originais, cancele
a revisão e o seletor e confira que nada foi escrito. Teste voltar, recarregar,
mudar de guia/perfil e enviar o aplicativo ao fundo durante a leitura.
Verifique também que iframe, redirecionamento, URL revogada, arquivo grande
e WebView sem o recurso não revelam bytes ou abrem o seletor. As fixtures
Node e JVM não substituem os testes do provedor no Galaxy A15.
