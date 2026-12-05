# Navegação e leitura offline

## Por que esta seleção

- A biblioteca existente guarda arquivos MHTML por perfil. A busca anterior
  filtra apenas título e domínio. Convém indexar o conteúdo localmente e
  preservar os arquivos já guardados em vez de criar uma segunda biblioteca.
- O navegador já restaura guias normais por perfil, com filtros de privacidade.
  A busca e a organização devem usar o gerenciador existente, sem adicionar
  URLs sensíveis ou credenciais ao armazenamento.
- O modo de leitura deve extrair apenas texto da página aberta. O usuário
  deve poder voltar à mesma guia sem recarregar. Páginas sem artigo legível
  devem conservar a navegação normal e mostrar a limitação.
- Referências de interface e fluxo: [EinkBro, ações do menu](https://github.com/plateaukao/einkbro/wiki/Action-Menu)
  e [Linkwarden, preservação e pesquisa](https://docs.linkwarden.app/usage/preservation).
  Não se importa código nem se adiciona um serviço de sincronização.

## Critérios para validar

1. Abrir várias guias, buscar pelo título e pelo endereço, limpar a busca e
   recuperar a lista completa. Fixar uma guia, testar fechamento em lote,
   fechar/reabrir o app e mudar de perfil. Não gravar guias privadas.
2. Abrir um artigo carregado no navegador. Modo de leitura deve mostrar os
   parágrafos principais sem controles/menus da página. Voltar mantém a guia e
   seu contexto. Cobrir página vazia, não suportada e troca de página durante a
   extração.
3. Salvar páginas de dois perfis. Sem internet, buscar uma frase que não está no
   título, organizar em coleção e tags, registrar nota e alternar lido/não lido.
   Fechar/reabrir e repetir. Um perfil não mostra dados do outro.
4. Reabrir um MHTML existente, testar item sem texto compatível, apagar uma
   cópia e confirmar que o resultado de busca some sem afetar outras páginas.
5. No Galaxy A15, testar teclado e áreas de toque com guias e biblioteca,
   incluindo diferentes provedores WebView. Android físico é evidência
   independente de compilação e testes JVM.

## Triagem das demais frentes

- **Navegador:** grupos de guias são a próxima extensão natural do estado por
  perfil. Tradução do texto no aparelho evita enviar o conteúdo do site, mas
  necessita baixar modelos e não equivale a traduzir toda a página no lugar.
  PDF, voz, EPUB e tradução merecem fluxos separados do modo de leitura.
- **Offline:** preservar MHTML e o limite existente. Versões, importação,
  atualização, notas por trecho, lotes e deduplicação precisam manter cotas e
  origem por perfil; uma cópia salva não autoriza refazer requisições com cookies.
- **Privacidade:** começar depois por controles efetivos e verificáveis.
  Cofre de senhas, proxy, DNS e WebRTC não devem aparecer como opções se o
  WebView ou a arquitetura não sustentarem seu comportamento e isolamento.
- **Downloads:** priorizar limite por tarefa e checksum antes de protocolos
  adicionais. Espelhos exigem prova de identidade antes de combinar partes.
- **Download Inteligente:** galeria e seleção de imagens ganham prioridade sobre
  varreduras amplas. Manter limites, confirmação explícita e isolamento de sessão.
- **Torrents:** sequência, prioridade por arquivo e dados de peças exigem
  verificação da API do motor e respeito às preferências de semeadura.
- **Arquivos:** a extração ZIP já tem operações próprias; ampliar formatos exige
  validação de caminhos, limites de extração e compatibilidade com SAF.
- **Mídia:** conversão local pode partir dos encoders do Android; não confundir
  combinação de codecs disponível no aparelho com suporte universal.
- **Dispositivos:** descoberta local não implica confiar automaticamente no host.
  Retomada e controle remoto devem preservar autenticação e autorização separadas.

### Decisões de organização e tradução

- **Grupos:** usam um identificador opaco estável e nome/cor por grupo,
  com grupo opcional por guia. A restauração deve manter o vínculo mesmo
  quando uma URL sensível virar guia vazia. Excluir o grupo só desagrupa,
  não fecha páginas. Grupos vazios e abas fixadas precisam de tratamento
  explícito. Perfil privado não participa desse armazenamento.
- **Tradução:** o [ML Kit Android](https://developers.google.com/ml-kit/language/translation/android)
  roda a tradução localmente após baixar o modelo; os
  [termos de atribuição](https://developers.google.com/ml-kit/language/translation/translation-terms)
  continuam aplicáveis. Uma alternativa deve ser avaliada por qualidade,
  tamanho, suporte ao WebView, licença e funcionamento offline. Nenhuma
  tradução remota automática para páginas privadas ou autenticadas.

## Limites da implementação

- A pesquisa examina o primeiro documento HTML do MHTML, até 2 MiB
  de HTML decodificado e 250 mil caracteres de texto. Não indexa anexos,
  imagens, vídeos, frames externos nem executa scripts. Títulos e detalhes
  continuam pesquisáveis mesmo quando o MHTML não permite extração.
- O índice é mantido somente na memória da biblioteca para não duplicar
  conteúdo privado no disco nem alterar a cota. Busca e leitura não fazem
  requisições extras. A coleção é de um nível, com múltiplas tags por página.
- “Salvar artigo offline” grava a versão de texto formatado obtida no
  modo de leitura: sem mídia, scripts, credenciais ou URL original. “Salvar
  para ler offline” continua disponível para a página inteira.

### Transferência de coleções

- O menu na biblioteca offline exporta a coleção selecionada ou toda a
  biblioteca do perfil. A importação cria cópias com novos IDs no perfil
  atual, respeitando a cota local e a cota global. Páginas existentes não
  são substituídas; a importação pode adicionar cópias repetidas.
- O ZIP do ReiVex tem esquema versionado, ordem previsível, contagem e
  tamanho limitados e SHA-256 de cada página. Antes de copiar os arquivos,
  são conferidos índice, nomes e integridade. Os testes cobrem ida e volta
  entre perfis, adulteração, caminhos inesperados e rollback.
- O arquivo não contém as configurações nem o armazenamento de cookies do
  navegador. Pode incluir dados pessoais já presentes na página, inclusive
  conteúdo visível de sessões autenticadas, além de notas e tags. Não é
  um arquivo criptografado e deve ser tratado como uma cópia privada.
- No Galaxy A15: exporte com o seletor do Android, reimporte em outro perfil,
  confirme que abre sem rede e que não sobrescreve nada. Teste cancelar o
  seletor, baixar a cota e escolher documento inválido.

### Tradução no navegador

- Nas guias normais, abra **Traduzir página** com uma página carregada.
  Escolha os idiomas oferecidos pelo Android. Em dispositivos compatíveis
  com Android 12 ou posterior, o ReiVex usa o [serviço de tradução local](https://developer.android.com/reference/android/view/translation/TranslationManager);
  a disponibilidade depende do dispositivo e dos modelos instalados.
- O texto visível é lido em lotes limitados e não é enviado pelo ReiVex
  à rede. O recurso não traduz formulários, editores, quadros externos
  nem conteúdo oculto; páginas grandes podem ficar parcialmente traduzidas.
  Após a tradução, o menu oferece **Voltar ao original**. Trocar página,
  guia, perfil ou abrir sessão privada invalida a solicitação em andamento.
- No Galaxy A15: compare uma página curta e outra extensa, um idioma
  com modelo instalado e outro sem modelo, navegação durante tradução,
  retorno à página original e um dispositivo sem provedor disponível.
  O build e os testes controlados não verificam a disponibilidade no telefone.

### Favoritos em HTML

- O backup JSON anterior (somente origens) permanece disponível. O formato
  Netscape HTML guarda títulos, pastas e caminhos, sem parâmetros, fragmentos
  ou credenciais embutidas na URL. O arquivo não é criptografado e pode
  incluir dados pessoais presentes nos nomes e caminhos.
- A importação usa o seletor do Android, valida o arquivo como texto sem
  executar conteúdo, apresenta a lista e só grava após confirmação. Pastas
  aninhadas são achatadas; os limites de favoritos e pastas continuam em
  vigor. Favoritos existentes não são sobrescritos e a tela recusa uma
  prévia quando o perfil ou o conteúdo atual muda.
- No aparelho: teste dois perfis, pasta de destino local e provedor de
  arquivos, cancelamento do seletor, atualização de favoritos durante a
  prévia e uma exportação lida pelo navegador de sua preferência.

### Seleção da maior imagem declarada

O atalho da galeria sugere até 20 arquivos por revisão usando apenas a
variante que o site anuncia no conjunto ativo. Larguras e densidades
são comparadas separadamente; um conjunto ambíguo volta à imagem
já carregada. As variantes manuais continuam disponíveis. O atalho
não faz requisições nem confirma downloads, e o tamanho real não é
garantido pelo descritor do site.

### Preferência opcional de HTTPS no navegador normal

No menu do navegador ou em Configurações → Navegador → Priorizar HTTPS, a
preferência vem desligada e é salva somente no perfil selecionado. Testar
endereço HTTP digitado (incluindo caminho e consulta codificados), link HTTP
clicado e redirecionamento HTTPS → HTTP. Recusar não navega para o destino;
a autorização vale somente para aquele endereço, guia e navegação. Trocar de
perfil ou guia deve descartar o pedido, assim como fechar o navegador.

Erros DNS, de rede e de certificado não autorizam retorno para HTTP. O modo
privado mantém sua política HTTPS separada. A opção não é um firewall:
o [contrato do WebViewClient](https://developer.android.com/reference/android/webkit/WebViewClient#shouldOverrideUrlLoading(android.webkit.WebView,%20android.webkit.WebResourceRequest))
não entrega todos os fluxos ao aplicativo, incluindo POST. Histórico,
restauração do WebView e sub-recursos não são migrados retroativamente.

### Detecção de downloads por site

Em uma página HTTPS carregada, abra o menu e escolha **Detecção de downloads
neste site**. A regra vale para a origem exata (incluindo porta), no perfil
normal atual, e não guarda caminhos nem parâmetros. Desativar limpa as sugestões
pendentes e impede novas consultas do detector no documento atual. Na próxima
carga, o [script de início de documento](https://developer.android.com/reference/androidx/webkit/ScriptHandler)
não roda no documento daquela origem. Documentos de outros domínios incorporados
podem receber a rotina, mas o app ignora seus resultados enquanto a página
principal estiver desativada. Downloads explícitos entregues pelo WebView
continuam pedindo confirmação. Recarregue o documento depois de reativar.

No aparelho: teste desativar, alternar guia ou perfil, abrir subdomínio, reativar
e recarregar. Em seguida confirme que um link de download iniciado pelo site
ainda funciona e que o modo privado não ganhou regras ou persistência.
