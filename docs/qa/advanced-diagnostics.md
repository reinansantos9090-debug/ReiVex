# Diagnóstico avançado offline

Abra **Configurações → Sobre o ReiVex → Diagnóstico avançado** (também aparece na busca). Ative o registro, use o aplicativo normalmente e, depois de um fechamento, reabra o ReiVex e volte ao diagnóstico. O Android pode levar alguns segundos para registrar a saída. Use **Atualizar relatório** se necessário e confira o texto antes de exportar ou compartilhar.

- Eventos internos têm código fixo, horários em milissegundos, PID e thread. As etapas do navegador normal, privado, filtros, mídia, gerenciamento de processos e filas deixam registros separados.
- Nenhuma URL, pesquisa, senha, cookie, cabeçalho, conteúdo, texto de exceção ou memória do processo vai para o relatório. A sessão privada registra etapas técnicas sem conteúdo; deixe o registro desligado se não quiser esse histórico.
- A opção fica desligada por padrão. O registro usa no máximo duas gerações de 256 KiB fora do backup e grava em lotes fora da UI. Um aborto pode perder o último lote ainda em memória. Ações de compartilhar geram cópias temporárias privadas; por ação são mantidas até três cópias, removidas ao limpar o diagnóstico. Arquivos exportados ficam sob controle da pessoa.
- API 30+ informa saídas recentes de processos do ReiVex; API 31+ pode oferecer uma pilha nativa retida pelo Android. Só são extraídos rótulos conhecidos e módulos/offsets permitidos; não se copia o tombstone bruto. JNI não é interceptado e nenhum erro nativo deixa de ser fatal por causa desta ferramenta.
- Builds do CI incorporam o SHA exato. Para APKs compilados fora do CI sem a variável de commit, a compilação é identificada pelo código/versão e o commit consta como desconhecido.
- Verificação física: comprovar o modo desligado; ativar; abrir normalmente a página inicial, menu, página neutra e sessão privada; verificar os eventos distintos; fechar/reabrir; conferir visualização e cópia antes de exportar/compartilhar; limpar e verificar que saídas anteriores não reaparecem. Se ocorrer a falha conhecida no A15, registrar hora e guardar o relatório. Não é necessário provocar falhas nativas nem limpar os dados do app.

## Isolamento de componentes

Em **Configurações → Sobre o ReiVex → Diagnóstico avançado → Isolamento de componentes**, marque componentes a excluir. **Isolar todos os componentes** e **Restaurar padrão** salvam de imediato; use **Salvar combinação** para ajustes. Volte para o navegador. A atividade é recriada ao voltar para primeiro plano se a seleção mudou. Não são apagados guias, histórico, cookies, perfis ou downloads. A seleção permanece após crash. O modo privado mantém as proteções próprias.

`BROWSER_ISOLATION` registra a máscara aplicada. Zero é o controle; cada código abaixo representa `1 << código`. O histórico de saída do Android pode recuperar a máscara mesmo sem o diário. A máscara indica isolamento, não preferências gerais nem suporte do WebView.

| Código | Exclusão |
| --- | --- |
| 1 | Ponte visual: receptor e script |
| 2 | Envio da resposta visual; não elimina a criação do proxy de entrada pelo provedor |
| 3, 4 | Só script visual ou só receptor |
| 5 | Ponte de captura de mídia inteira |
| 6, 7 | Só script de mídia ou só receptor |
| 8, 9 | Ponte do cofre ou de arquivos Blob |
| 10 | Observador do app para Service Workers; o site ainda pode usá-los |
| 11 | Observação de mídia em requisições do WebView |
| 12 | Janelas auxiliares abertas pelo app |
| 13 | Exclusão solicitada ao Android Autofill, não ao preenchimento interno do Chromium |
| 14 | Restauração do estado interno do WebView; abre pelo endereço salvo |
| 15 | Ação extra do ReiVex na seleção de texto |
| 16 | Uso do motor nativo pelo navegador; não altera regras personalizadas de domínio nem descarrega motor compartilhado |
| 17 | Entrega de sinais de mídia, captura manual via script e callbacks de permissão/tela cheia (negação segura); não remove o receptor sozinho |

Uma ponte inteira sobrepõe opções parciais sem mudar a seleção delas. Para testar o envio da resposta, ponte, receptor e script precisam estar ativos. Isolar só o motor nativo deixa a ponte disponível, mas responde sem regras.

Os IDs numéricos são locais ao processo: `view` (WebView), `doc` (geração da navegação principal), `req` (solicitação amostrada) e `frame` (1 principal, 0 secundário, -1 sem informação). A API não expõe ID nativo de frame. Tipos de WebView: 1 principal, 2 segundo painel, 3 auxiliar e 4 privado. `COSMETIC_SETUP` e `MEDIA_BRIDGE_SETUP`: 1 receptor, 2 script. `WEBVIEW_LISTENERS_RELEASED` marca descarte do WebView, não o retorno de cada callback do provedor. `COSMETIC_REPLY` e `COSMETIC_REPLY_RETURNED` marcam tentativa e retorno Java da mesma solicitação, não entrega ao documento. Eventos prioritários acordam a gravação fora da thread principal sem esperar o lote de 500 ms. Um encerramento ainda pode ocorrer antes do fim da escrita.

Compare padrão e tudo isolado no mesmo APK, perfil, WebView e condições. Desmarque uma opção por vez, observando dependências, depois teste combinações. Exporte o TXT também nas rodadas estáveis, anotando tempo e resultado. Se fechar com tudo isolado, compare a assinatura e investigue as partes que permanecem no navegador básico e no provedor. Uma única rodada estável não comprova a causa.

### Rodada após a correção da ponte de arquivos gerados

O controle de isolamento da ponte Blob desativa a sua observação de navegação e seu script/receptor. No modo padrão, a ponte usa um observador por WebView. Ao perder a autorização do documento, cancela imediatamente o trabalho local e agenda apenas a remoção dos registros antigos; não chama um proxy que já foi revogado. Em uma WebView destruída, a desmontagem do próprio provedor substitui a remoção agendada.

No A15, primeiro restaure o padrão e navegue normalmente como antes. Depois, teste em uma página HTTPS de confiança que já ofereça um link Blob de download visível: abra o menu de arquivos gerados, selecione o item, confirme a revisão, escolha o destino e compare o conteúdo salvo. Repita deixando a página antes de confirmar e valide que nenhum arquivo é salvo; não apague o histórico ou as guias para testar. Esses testes de dispositivo complementam os testes de política e de limpeza agendada do CI.

O TXT registra `BLOB_NAV_OBSERVE`, os dois passos de `BLOB_BRIDGE_REGISTER` (receptor e script), `BLOB_BRIDGE_READY`, a revogação e a remoção agendada, além da tentativa e do retorno de chamadas ao proxy. Nenhum marcador inclui URL, nome do arquivo, bytes ou token de transferência. Ausência de um marcador isolado não prova que uma operação nativa não começou.
