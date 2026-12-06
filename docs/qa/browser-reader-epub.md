# Browser reader EPUB export integration

`BrowserReaderDocument` is the export input: the current reader extractor returns only bounded plain-text `title` and ordered `BrowserReaderBlock(text, heading)` values from the already-loaded page. It strips markup by reading DOM text, filters hidden/control regions, and enforces block and character limits. Pass the current `readerDocument` directly to `BrowserEpubWriter`; do not pass the source URL or fetch page content again. The reader model has no local image bytes, so this EPUB intentionally contains no images.

## Picker wiring

In the existing browser reader flow, add an AndroidX Activity Result `CreateDocument(BrowserEpubWriter.MIME_TYPE)` launcher with a suggested `.epub` filename. Launch it only while a non-null reader document is available. In the result callback:

1. If the returned `Uri` is null, treat that as user cancellation and return without writing or showing a success message.
2. Capture the article document chosen when launching the picker so a later navigation cannot export a different article.
3. Resolve the destination with `contentResolver.openOutputStream(uri)`; if it returns null, report a clear save failure.
4. Call `BrowserEpubWriter.write(capturedDocument, outputStream)` on an IO dispatcher. The writer owns and closes that stream. Catch `IOException` and other reported write failures and show an actionable error; only show success after the writer returns normally.
5. Keep private browsing behavior consistent with the reader's existing policy; do not persist or export a private article.

`BrowserEpubWriter.write` emits EPUB 3 package/navigation/article documents, writes the required `mimetype` ZIP entry first and uncompressed, XML-escapes title and text, and propagates output failures. It never reads the network. Its inputs are plain text, so strings resembling markup remain text. Keep the existing reader's offline HTML save action independent from this EPUB export.

## Validation

Run `./gradlew :app:testDebugUnitTest --tests com.reivex.browser.downloads.BrowserEpubWriterTest` from `android/`. The tests inspect ZIP ordering and stored MIME entry, parse all XML documents, verify semantic headings and escaping, and check that empty input and storage errors are not hidden.

Na PR: **Modo de leitura → Exportar EPUB** abre o seletor de destino.
O documento aprovado fica somente em memória enquanto o seletor está aberto;
se a sessão deixar de ser válida, não se reutiliza texto de outra guia ou
perfil. Cancelar não dispara escrita nem aviso de sucesso. Integridade do
arquivo documentada no [padrão EPUB 3.3](https://www.w3.org/TR/epub-33/);
o seletor físico e a abertura em um leitor externo precisam de teste no A15.
