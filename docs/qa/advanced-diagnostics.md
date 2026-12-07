# Diagnóstico avançado offline

Abra **Configurações → Sobre o ReiVex → Diagnóstico avançado** (também aparece na busca). Ative o registro, use o aplicativo normalmente e, depois de um fechamento, reabra o ReiVex e volte ao diagnóstico. O Android pode levar alguns segundos para registrar a saída. Use **Atualizar relatório** se necessário e confira o texto antes de exportar ou compartilhar.

- Eventos internos têm código fixo, horários em milissegundos, PID e thread. As etapas do navegador normal, privado, filtros, mídia, gerenciamento de processos e filas deixam registros separados.
- Nenhuma URL, pesquisa, senha, cookie, cabeçalho, conteúdo, texto de exceção ou memória do processo vai para o relatório. A sessão privada registra etapas técnicas sem conteúdo; deixe o registro desligado se não quiser esse histórico.
- A opção fica desligada por padrão. O registro usa no máximo duas gerações de 256 KiB fora do backup e grava em lotes fora da UI. Um aborto pode perder o último lote ainda em memória. Ações de compartilhar geram cópias temporárias privadas; por ação são mantidas até três cópias, removidas ao limpar o diagnóstico. Arquivos exportados ficam sob controle da pessoa.
- API 30+ informa saídas recentes de processos do ReiVex; API 31+ pode oferecer uma pilha nativa retida pelo Android. Só são extraídos rótulos conhecidos e módulos/offsets permitidos; não se copia o tombstone bruto. JNI não é interceptado e nenhum erro nativo deixa de ser fatal por causa desta ferramenta.
- Builds do CI incorporam o SHA exato. Para APKs compilados fora do CI sem a variável de commit, a compilação é identificada pelo código/versão e o commit consta como desconhecido.
- Verificação física: comprovar o modo desligado; ativar; abrir normalmente a página inicial, menu, página neutra e sessão privada; verificar os eventos distintos; fechar/reabrir; conferir visualização e cópia antes de exportar/compartilhar; limpar e verificar que saídas anteriores não reaparecem. Se ocorrer a falha conhecida no A15, registrar hora e guardar o relatório. Não é necessário provocar falhas nativas nem limpar os dados do app.

## Isolamento temporário do navegador

Em **Diagnóstico avançado**, ative o registro e selecione uma opção em **Isolamento do navegador**. Feche o navegador, se já estiver aberto, e abra-o de novo. A configuração é consumida ao criar uma nova tela de navegador e vale até fechá-la; uma reinicialização do processo volta para o modo normal. Não é uma preferência de navegação e não altera a sessão privada, as regras de rede, certificados, cookies nem o isolamento dos perfis. Teste apenas um cenário por vez.

| Código `BROWSER_ISOLATION` | Componente excluído da rodada |
| --- | --- |
| 0 | Nenhum (controle) |
| 1 | Registro da ponte cosmética: listener e script |
| 2 | Apenas o envio de resposta cosmética pelo proxy; mantém a requisição e resolução |
| 3 | Apenas o registro do script cosmético |
| 4 | Apenas o registro do listener cosmético |
| 5 | Registro da ponte de mídia: listener e script |
| 6 | Apenas o registro do script de mídia |
| 7 | Apenas o registro do listener de mídia |
| 8 | Preparação da ponte do cofre |
| 9 | Preparação da ponte de arquivos gerados |
| 10 | Instalação do observador de Service Workers do app |
| 11 | Observação de mídia em requisições do WebView |
| 12 | Criação de janelas auxiliares pelo app |
| 13 | Solicitação de exclusão de Android Autofill; não desativa implementações internas do WebView |
| 14 | Restauração do estado interno do WebView; usa o endereço salvo normalmente |
| 15 | Ação adicional do ReiVex no menu de seleção de texto |

Em `COSMETIC_SETUP` e `MEDIA_BRIDGE_SETUP`, 1 significa listener registrado e 2 script registrado. Ausência de marcador isoladamente não prova ausência de registro se o provedor não suporta a API ou o registro local se perdeu. `COSMETIC_REPLY` marca a tentativa e `COSMETIC_REPLY_RETURNED` o retorno da API, não a entrega ao JavaScript. Ambos usam a mesma amostragem. `COSMETIC_REPLY_SKIPPED` indica quando o teste suprimiu um envio. Um listener ainda pode criar um proxy nativo antes de chamar o app, mesmo sem resposta.

Compare o controle com uma rodada sem a ponte cosmética e outra sem o envio de resposta. Mantenha o mesmo APK, provedor WebView, perfil e preferências; faça a mesma navegação cotidiana por um intervalo semelhante. Registre também as rodadas sem fechamento. Correlacione pelo PID, horário e `BROWSER_ISOLATION`; não trate uma rodada estável ou o último evento visto como prova de causa.
