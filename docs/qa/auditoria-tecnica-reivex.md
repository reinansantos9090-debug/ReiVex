# Auditoria técnica e funcional do ReiVex

Registro incremental da auditoria, iniciado na revisão `f5360c5`, incluindo o visual aprovado da MR !7. Devem ser registrados separadamente: rota inventariada, código rastreado, regressão automatizada e teste real no Android. A existência de um menu ou de um teste antigo não prova que a função opera de ponta a ponta.

## Defeitos corrigidos na primeira rodada

| Área | Evidência e correção | Validação necessária no Android |
| --- | --- | --- |
| Navegador normal | A configuração de cookies do pop-up era aplicada com a regra do site, mas verificada contra a regra do perfil sem essa condição; pop-ups compatíveis podiam ser descartados. A decisão é agora única e preserva as restrições também no perfil padrão. As requisições do pop-up usam o perfil correto de filtragem. | Abrir pop-up legítimo nos perfis padrão e nomeado, com e sem bloqueio de terceiros e exceção de filtro. |
| Histórico do navegador | Voltar pelo Android e escolher um item do histórico aplicavam o modo desktop antes da navegação, mas deixavam as outras restrições para os callbacks. Agora antecipam a mesma política já usada pelos botões da barra. | Testar os três caminhos de navegação em origens com regras diferentes. |
| Vídeo no navegador | O código salvava visibilidade das barras como um único booleano; em modo misto uma barra visível podia continuar escondida ao voltar. Restauração por tipo de barra. | Retrato, paisagem, gestos, navegação por botões e tela cheia. |
| HTTP e torrents | A publicação de hash divergente podia sobrescrever pausa, cancelamento ou outra tentativa. Ela exige estado, geração e origem correspondentes. A fila de torrents serializa os comandos de cada tarefa durante cancelamento/reagendamento e não descarta todos os itens por uma linha incompleta. | Pausar e retomar com rede instável; encerrar e reabrir o app; confirmar os bytes e o arquivo final. |
| PDF, TXT/EPUB e imagens | O conteúdo de uma página de PDF ou foto anterior podia aparecer após troca de chave; a nova leitura tem estado próprio. A busca de texto considera também ocorrências partidas entre blocos de exibição. | PDF grande, navegação rápida, fotos consecutivas, busca entre blocos. |
| Player musical | A troca da sessão descartava o preset do equalizador. Guarda-se em memória persistente somente o nome selecionado, reaplicando quando a nova sessão oferece esse preset. | Mudar saída de áudio e reiniciar serviço, incluindo aparelho sem equalizador. |
| Editor | A validação do tamanho em bytes acontecia depois do seletor criar a cópia. A codificação passa a ser feita fora da interface antes de escolher o destino; o original não muda. | Limite UTF-8 com BOM/CRLF, cancelamento do seletor e rotação. |
| Armazenamento e atalhos | A medição das pastas próprias usava APIs do Android 8 e ficava desligada no Android 7. Agora usa API nativa compatível e continua sem seguir links simbólicos. Os atalhos rápidos exibem falha quando o Android não adiciona o item. | Android API 24/25 para armazenamento; API 33+ para confirmação e falha no painel rápido. |
| RSS/Atom | O corpo XML era convertido forçosamente para UTF-8 antes de chegar ao parser; mantêm-se agora os bytes e sua declaração de codificação. Um registro inválido de fonte também não esvazia as outras fontes válidas. | Importar feeds legítimos UTF-16 e ISO-8859-1; reiniciar com uma linha de dados incompleta. |
| Biblioteca offline | Cancelar durante a cópia final não interrompia o trabalho já decodificado. A cópia e a criação dos índices respeitam cancelamento e fazem rollback das novas entradas. | Cancelar importação grande e verificar que biblioteca e arquivos antigos permanecem. |
| Transferência local | Ao rodar o limite do histórico, um arquivo existente podia perder nome e remetente. Reserva-se parte do limite para as linhas dos arquivos ainda presentes. | Receber arquivo, rodar o histórico, reiniciar e reencontrar arquivo e metadados. |
| Backup protegido | A senha de um seletor pendente era descartada durante recriação da tela; o URI retornado era ignorado sem aviso. O estado pendente fica somente em memória, é consumido uma vez e apagado; após morte do processo informa que a senha precisa ser digitada novamente. | Rotação durante exportação/importação e retomada após encerramento pelo Android. |

## Cobertura e pendências

- Frentes iniciadas: WebView normal/privado e guias; downloads HTTP e torrents; abertura de arquivos, visualizadores e música; configurações, editor e ferramentas; armazenamento, biblioteca offline, transferência local, RSS e backup. Revisão independente verificou as alterações de concorrência e compatibilidade do agendador de torrents.
- Checagem estática transversal: árvore de fontes, Manifesto/permissões, inicialização, entry points, widgets e busca de ações vazias. Um interceptador de toque vazio no painel do player é intencional; não é botão funcional.
- Falta validação ponta a ponta: permission denials, perda de Wi-Fi, pressão de memória/ANR, multitarefa, bateria/temperatura, reprodução parcial com SAF, HLS/DASH, P2P, WebView/serviços nativos, migração e testes reais em Android 7, 13 e 16. A assinatura antiga do WebView do Galaxy A15 não foi reproduzida nesta rodada, e não foi usada para atribuir novos crashes.
- A cobertura ainda não engloba cada tela, opção, combinação de preferências, módulo proprietário/nativo e caminho de erro. A auditoria não está encerrada.

## Segunda rodada da auditoria

- **HLS/DASH:** o caminho HLS sem faixas separadas rejeitava HTTP transitório como erro definitivo. As faixas separadas não repassavam a espera informada pelo servidor. Os caminhos compartilham agora a política de retentativas, respeitando Retry-After. Em HLS, o corpo incompleto é retomável e não avança o checkpoint. A validação da faixa solicitada continua obrigatória.
- **Reprodução durante downloads:** a leitura espera pelo intervalo da mesma geração. A checagem roda sob o mesmo bloqueio que atualiza o intervalo confirmado, evitando que uma observação antiga habilite leitura após reinício da transferência. Foi acrescentada uma regressão determinística dessa ordem.
- **WebView:** busca na página e ajuste de texto verificam se o renderer ainda é utilizável. Depois do atraso de busca, verifica-se novamente a propriedade do WebView e o texto da busca; callbacks de uma aba antiga são descartados. Isso não comprova que todos os crashes do aparelho usem esse caminho.
- **SAF:** refazer a seleção da mesma pasta recria a tela e o repositório conforme inspeção de código; não se adicionou uma correção especulativa. Validação em dispositivo de revogação e reabertura continua pendente.
- **Validação local:** 12 testes JVM de política HTTP e ciclo de vida foram executados com sucesso nesta rodada. A execução Gradle Android foi retomada com o JDK 17 e a plataforma base correta. Não se declara APK gerado nem validação em aparelho.

## Terceira rodada: ferramentas e ciclo de vida

- **WebDAV:** o efeito de ciclo de vida agora fecha a sessão capturada, não a sessão nova. O parser não transforma metadados ausentes em texto literal e ignora entradas sem endereço. A listagem foi coberta por teste; autenticação, desconexão e reconexão em aparelho ainda exigem um servidor WebDAV legítimo.
- **ZIP/TAR/GZIP:** a escolha de origem e entradas continua em memória durante uma mudança de configuração e é descartada ao sair da tela. O retorno do seletor não depende de um índice visual que ainda pode estar carregando; as operações revalidam o arquivo. Se a seleção não puder ser recuperada, a tela diz para escolher novamente. Um ZIP sem extensão pode usar o MIME específico, sem tratar EPUB/APK como ZIP genérico.
- **APK:** inspeção aceita MIME válido com capitalização e parâmetros diferentes, sem mudar permissões de instalação nem remover a validação do pacote.
- **Backup:** a senha de um seletor abandonado é descartada, exceto durante mudança de configuração. A senha entregue a um trabalho é também apagada se a corrotina for cancelada antes de executar.
- **Revisão:** o rollback offline e a retenção de nome/remetente foram reavaliados sem nova falha confirmada nessa leitura. O módulo antigo de acompanhamento de releases não possui entrada ativa no aplicativo e não foi reativado como parte da auditoria.
- **Ainda precisa de validação:** recriação da Activity com o seletor aberto, confirmação do Android para APK, WebDAV com provedores SAF distintos (incluindo destino vazio após erro), e teste de servidores FTP/FTPS/SFTP reais.

## Revisão complementar: guias e abertura externa

- O histórico de guias fechadas e sessões salvas agora consideram também o sinal de credenciais observado antes de a guia ficar inativa. Reutiliza a regra da biblioteca offline, sem persistir cabeçalhos ou ampliar a exposição de dados. A restauração automática de guias não foi modificada por esta correção.
- Ao abrir em outro app, APK e ZIP com MIME genérico ou ausente recebem o MIME correspondente à extensão. Um MIME específico do provedor continua tendo precedência, e a concessão permanece somente de leitura para a URI validada. Teste de regressão incluído.

## Rodada complementar: FTPS, música e validação de armazenamento

- **FTPS:** aceita uma única barra ao final de uma pasta absoluta, como o seletor SFTP, sem aceitar barras redundantes, componentes ambíguos ou caminhos de volta. O cenário foi reproduzido antes e depois da correção; autenticação TLS, permissões e escopo permanecem inalterados.
- **Música:** a edição de favoritos e playlists aplica a mudança ao estado mais recente, com exclusão estável por identificador e observação entre telas. A ação na fila confirma o identificador da faixa na fila atual antes de atuar. A capa pertence ao estado da faixa correspondente e uma sessão que já chegou com erro é sinalizada sem esperar outro evento.
- **Armazenamento:** a suíte JVM encontrou uma falha no próprio ambiente de teste (a chamada Android `Os.lstat` não existe no JVM puro). O teste usa a detecção de links do host, cobrindo inclusive link quebrado e link para fora da pasta. O Android continua usando a verificação nativa sem seguir links; a aplicação não ganhou novas permissões.
- **Evidências anteriores:** a validação direcionada de `0c4a260` concluiu 30 testes sem falhas nem ignorados. Na suíte regular de `89890c6`, 1.720 testes foram registrados, com a falha de armazenamento e 22 ignorados. A retestagem da candidata segue separada dos testes de uso real no Galaxy A15.
- **Saf/WebDAV:** o seletor pode criar um destino antes de confirmar a rede. Ainda não foi aplicada remoção automática em caso de falha, pois é preciso validar as garantias do provedor antes de apagar por URI; não foi reproduzido em um seletor real nesta rodada.

## Validação e tela Sobre

- Na candidata de música, FTPS e armazenamento, foram registrados 1.725 testes regulares: 1.716 passaram, 2 foram ignorados e 7 falharam antes de o par P2P de loopback ficar pronto. Uma sessão nativa mínima também não abriu endpoints nesse host, que bloqueia a enumeração de interfaces. Isso não confirma nem certifica a transferência P2P no Android. Não se alterou a suíte. A partição nativa isolada do Robolectric passou em 4 de 4 testes.
- **Sobre:** os links removidos do GitHub antigo foram substituídos pelos destinos atuais de código no GitLab e builds no GitHub Actions. Créditos e licença Apache completos ficam disponíveis offline com os textos originais empacotados. O teste Robolectric de leitura dos dois arquivos no APK passou; a navegação e o compartilhamento de diagnósticos em aparelho ainda exigem validação.

## Downloads HTTP encaminhados por apps externos

- Os registros apresentados mostram uma tarefa HTTP ativa, com nome e tamanho exibidos, sem bytes ainda gravados. O contrato público Android do Nuvio encaminha a URI explícita e os cabeçalhos pelo `ACTION_VIEW`. A implementação do ReiVex podia preferir um candidato secundário, fazer GET de sondagem antes de confirmar e descartar a primeira resposta para segmentar. São falhas verificadas no caminho, não prova de qual delas ocorreu no Galaxy A15.
- O caminho exato do `ACTION_VIEW` preserva a URI e vincula os cabeçalhos à origem. A avaliação automática não consome a mídia, e o motor usa a primeira resposta HTTP para começar o arquivo. A retomada mantém suas verificações de identidade; o navegador interno, as restrições de acesso e o fluxo P2P continuam com as regras anteriores.
- Validação local da candidata: compilação Android e 54 testes direcionados passaram, sem falhas. Inclui requisição HTTP real em loopback sem Range inicial, escolha da URI explícita e ausência de sondagem prévia. Ainda falta testar o encaminhamento real no aparelho e confirmar o motivo de um eventual 0 B remanescente por diagnóstico sem URL nem credenciais.

## DNS e estabilidade da aba Downloads

- O relato posterior distingue falha DNS de falha HTTP: a resolução falha antes de uma resposta do destino. O diagnóstico agora separa a conexão inicial de uma falha após redirecionamento. Não troca o resolvedor Android, força uma família IP, expõe o endereço ou retenta HTTP 401/403. Ainda é necessário obter o diagnóstico do telefone para identificar o destino/operação que falhou no caso real.
- A lista e o histórico agora usam o ID da linha SQLite; registros JSON sem identificador ou com identificador duplicado não derrubam a lista nem passam a apontar para a tarefa vizinha. Uma linha ilegível não é apagada e a interface informa o problema, mostrando as outras. Se a consulta falhar, a tela preserva o último resultado e sinaliza isso. A restauração do histórico também trata erro de leitura sem encerrar a interface.
- Testes locais: compilação e **56 testes direcionados aprovados, sem falhas ou ignorados**. Incluem a fila com JSON legado, aviso DNS sem dados sensíveis e uma transferência completa contra um servidor local que só aceita um GET, com conteúdo e hash verificados. A regressão exercita o motor HTTP real, não o Nuvio no Galaxy A15. A causa exata do fechamento no aparelho ainda depende da pilha fatal.

## Vídeos em download e exportação de mídia

- A biblioteca só oferece reprodução progressiva através de URIs virtuais próprias, coerentes com o ID da linha da fila. Para registros UUID antigos sem URI utilizável, a leitura volta a construir esse identificador sintético; os dados salvos e o destino real não são removidos nem alterados pela leitura. O teste valida a recuperação e rejeição de outra autoridade.
- O conversor mantém recorte, predefinição e bitrate ao recriar a tela durante a escolha do destino, e cancelar a troca da origem não descarta a seleção anterior. Isso não transforma uma conversão em andamento em tarefa persistente.
- Validação local desta candidata: compilação e 27 testes (fila legada, notificações terminais, reprodução progressiva, índice de vídeos e regras de conversão), sem falhas ou ignorados. A rotação com o seletor aberto e a exportação real precisam de teste no aparelho. Esta rodada não confirma a causa DNS ou do fechamento no Galaxy A15.

## Preferências legadas de Downloads

- Uma preferência local com tipo incompatível podia lançar `ClassCastException` ao entrar em Downloads, em Exibição e em Opções avançadas. A opção de manter a tela ligada também é consultada ao voltar para uma atividade. A leitura agora aplica o padrão correspondente apenas à entrada incompatível, sem reescrever os valores gravados ou ativar extração ZIP automática por engano. O importador de preferências atual não escreve nesses arquivos.
- Compilação Android local e 12 testes direcionados aprovados, incluindo duas regressões de tipos incompatíveis, preservação de valores válidos, fila antiga e mensagens de falha. A origem do fechamento relatado no Galaxy A15 ainda não foi confirmada pela pilha real.

## Downloads com espelhos Metalink

- O reenvio da URL principal como link comum podia substituir a lista de espelhos e o mapa de verificações, mantendo apenas metadados públicos incompatíveis com o novo conteúdo da tarefa. Agora o duplicado não muda a solicitação de um manifesto já enfileirado, seu prefixo verificado, a tentativa pendente ou o espelho em uso. A importação repetida de manifesto também não redefine uma tarefa comum. O fluxo de credenciais dos links HTTP comuns não foi alterado.
- Compilação local concluída e 11 testes direcionados aprovados. As três regressões cobrem manifesto com progresso e espera, manifesto já na fila mas sem bytes e link comum reenviado como manifesto. O resultado não identifica a causa do DNS no Nuvio.

## Backup da fila com linhas legadas

- Uma linha local ilegível abortava a exportação de todas as tarefas. Agora ela é ignorada somente no arquivo exportado e contabilizada separadamente na interface. A fila original permanece intacta. Não foram alterados os critérios de privacidade, a criptografia ou o limite de mil registros candidatos; linhas ilegíveis também consomem esse limite.
- Compilação local e 13 testes aprovados. Os novos testes verificam exportação e reabertura de um backup protegido, exclusão de tarefas autenticadas e linhas ilegíveis, preservação byte a byte da linha local e aplicação do limite mesmo quando os registros não podem ser exportados. O seletor físico do Android não foi validado nesta rodada.

## Diagnóstico da origem e histórico ao retomar Arquivos

- Ao editar a URL, o host mostrado na cópia local acompanha a mesma atualização da origem criptografada. O host que já respondeu é rotulado como histórico, sem confundi-lo com o destino de uma falha de DNS. A exportação sem dados sensíveis não expõe endereços nem credenciais. Nenhum resolvedor foi alterado.
- A leitura opcional do histórico de remoções ao voltar para Arquivos recebe a mesma proteção de Downloads. A indisponibilidade da consulta ou de uma preferência de perfil gera aviso, não fechamento; o trabalho de leitura pode ser cancelado ao sair, e um novo desfazer não é substituído por uma leitura antiga.
- Compilação local e 13 testes passaram sem falhas ou ignorados. Exercitaram troca da URL, privacidade da exportação, erros de leitura, cancelamento e corrida com um novo desfazer. A validação do erro original no Galaxy A15 ainda depende de diagnóstico e teste no aparelho.
