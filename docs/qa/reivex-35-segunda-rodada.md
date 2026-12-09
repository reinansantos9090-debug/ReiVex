# Segunda rodada (ADM × ReiVex)

Base GitLab: `79657798a3d6d5e58afb44c829cf4dd8e4b5a24b` (MR !10 integrada). Somente uma MR para a rodada. Não publicar checkpoints incompletos que falham por código concorrente; manter salvamento local e encaminhar checkpoints testados. Não alterar ReiAnix, Android TV, player ou layout do navegador.

ADM 14.0.43 é referência de comportamento, não fonte de código. Turbo deve usar métricas do ReiVex sob limites existentes. Referências primárias: [aria2](https://aria2.github.io/manual/en/html/aria2c.html#cmdoption-min-split-size), [Android WorkManager e alarmes](https://developer.android.com/develop/background-work/services/alarms), [AndroidX ProxyController](https://developer.android.com/reference/androidx/webkit/ProxyController). O último é **por processo**; não fingir que é por perfil, não configurar fallback direto. Rever cada protocolo e tipo de DNS separadamente, inclusive tráfego auxiliar. Não habilitar em um protocolo se a rota completa não puder ser garantida.

## Registro de integração

'Em trabalho' não equivale a validado. Requer evidência direcionada e build automático do commit final; o teste no Galaxy A15, benchmark ADM, crash e DNS reais são distintos.

| Itens | Frente | Próximo critério |
| --- | --- | --- |
| 1–4 | Motor HTTP | Verificar perfis de execução, reserva e memória com servidor de faixas, 429/503, baixa taxa/rede móvel e bytes idênticos; Inteligente deve redistribuir trabalho futuro, jamais duplicar trechos comprometidos. |
| 5–6 | Rede e controles ao vivo | Integrar em uma mesma política de admissão, rate limiter e novas vagas; não reabrir partes sem prova de identidade. |
| 7, 12 | Filas | Cinco prioridades compatíveis com dados antigos, preferência de uma próxima admissão, teste de hold, Retry-After, conectividade e energia; sem preempção destrutiva. |
| 8, 19–22 | Notificações e métricas | Flags, canais e vibração reais; média com escopo declarado; som privado; verificar DND e permissões reais. |
| 9–11 | Recuperação | Renovar só em sessão autorizada; preservar bytes apenas com prova 206 e recurso/ETag; distinguir ausente de permissão; não adicionar sondagens extras. |
| 13–14, 35 | Roteamento | Implementar matriz fail-closed, perfis, credenciais cifradas e testes de DNS/vazamento, antes de expor switches em protocolos. |
| 15–18 | Automação | Mantém controle do usuário e restrições do SO; horários host-safe, fallback de alarme sem permissão, fila no topo/fim. |
| 23 | Janela flutuante | Permissão explícita, opções reais e posição limitada à tela, nenhum conteúdo confidencial. |
| 24–26 | Navegador | Atualização não invalida lista íntegra, opção de paisagem sem mexer no player, opção de pastas preserva layout. |
| 27–30 | Gestão | Alterações em lote validadas por estado, fila manual, categorias sem apagar padrões, datas pelo fuso local. |
| 31–32 | Escala | Paginação de combinações e admissão em grupos, progresso e cancelamento reais, nenhuma expansão em memória do universo de combinações. |
| 33–34 | Móvel e conclusão | Metadados podem ser necessários; não iniciar corpo grande/desconhecido nem apagar parcial. Alertar fim de fila apenas ao esvaziar toda fila relevante após conclusões inequívocas. |

Pendente de evidência física: teste do link original do Nuvio no A15 e status DNS sanitizado; abrir Downloads e consultar ApplicationExitInfo apenas se falhar; comparar latência P2P limpa/quente com o mesmo torrent autorizado, rede e Android. Não presumir que melhoria local seja causa raiz ou paridade ADM.

## Guia de validação por item

Os testes locais protegem lógica e fluxos simulados. Notificações do fabricante, overlay, alarmes no modo de economia e rede P2P exigem também validação em Android real. Uma configuração que aguarda condições não equivale a uma transferência iniciada.

1. **Turbo adaptativo:** Downloads e torrents → Fila e transferências → Método de transferência HTTP. Meça contra um servidor de faixas sob condições iguais; compara amostras locais, reduz conexões quando não há ganho, usa memória limitada e recua em sobrecarga. Não ultrapassa limites configurados. Não é a implementação interna do ADM.
2. **Clássico:** mesmo seletor. Rodadas contíguas, gravação ordenada com checkpoint as faixas são confirmadas; teste respostas 206 e 503.
3. **Inteligente:** mesmo seletor. Reaproveita conexões quando outras faixas terminam; reserva apenas lacunas ainda não atribuídas e pode redimensionar as próximas. Sem duas requisições para a mesma faixa ativa. Testar uma primeira parte lenta, bytes finais idênticos e nenhuma publicação sobre buracos.
4. **Mínimo por parte:** conexões avançadas. 512 KiB a 4 MiB ou automático; reduz vagas para preservar orçamento de memória e pode usar cauda menor.
5. **Perfis de rede:** Rede e limites. Escolha rede e valores por Wi-Fi/celular; preserva limites de energia, VPN e rede sem medição. Para o motor HTTP; P2P tem regras próprias.
6. **Controles em andamento:** menu do download. Prioridade afeta próximas vagas, velocidade muda durante a transferência, e quantidade de conexões altera as próximas faixas de HTTP direto já segmentado em métodos compatíveis. Uma conexão sem faixas, modo legado antecipado e player progressivo precisam de uma nova tentativa para mudar geometria. Não cancela faixas em voo.
7. **Cinco prioridades:** menu da tarefa ou editor em lote. Máxima, Alta, Padrão, Baixa, Mínima; valores antigos Alta e Padrão mantêm o sentido.
8. **Velocidade atual/média:** Geral → Exibição de downloads. Média da tentativa atual, sem contar bytes já recebidos antes de retomar. Não representa média histórica total.
9. **Renovação assistida:** ação da tarefa para renovar na fonte. Usa sessão autorizada sem copiar cookies entre perfis. Só reaproveita bytes com origem, recurso, tamanho, 206 e ETag forte compatíveis; não há renovação silenciosa genérica.
10. **Suporte à retomada:** revisão do link. Distingue confirmação, indicação do servidor, faixa ignorada e desconhecido, sem nova sondagem por essa função.
11. **Arquivo ausente/movido:** aba Arquivos. Inspeção recente automática limitada; distingue acesso revogado e indeterminado. Alterações confirmadas de MediaStore são informadas sem apagar registro; nem todo provedor SAF permite provar remoção ou movimento.
12. **Forçar download quando permitido:** menu de uma tarefa aguardando. Prefere a próxima vaga, sem ignorar Retry-After, horários, energia, conectividade, retenção ou espaço.
13. **Proxy:** Rede e limites → Proxy dos downloads. Protocolos por tentativa, configuração por perfil, credenciais locais cifradas e teste explícito que não baixa o corpo. Confirmar rotas em Android; SOCKS4a não aceita senha.
14. **Gerenciador de Sites:** menu do navegador. Regras da origem HTTPS no perfil original: UA, cookies, acesso a credenciais, limites, destino e proxy de transferência, e bloqueio do encaminhamento de magnet a partir da origem. Não aplica regras de um perfil a um download externo sem vínculo.
15. **Serviço:** Downloads e torrents → Fila e transferências. Inicia, para ou reinicia a fila HTTP, preservando tarefas e bytes; opções ociosas. Não mata o processo, não altera o serviço de torrents nem contorna restrições Android.
16. **Ações pós-fila:** Geral → Notificações de download. Encerramento ocioso, remoção de notificações antigas de atividade, fechamento opt-in só da interface Downloads em primeiro plano e sem diálogo. Som/vibração seguem seus canais.
17. **Agendamento:** Central de transferências → editar janela da fila. Início/fim, dia único ou dias da semana, término aplicável e silêncio opcional. Alarmes inexatos com reconciliação, sem pedir permissão de alarme exato; Doze pode atrasar.
18. **Novos downloads no topo ou final:** Downloads e torrents → Fila e transferências. Aplica na mesma prioridade para novas tarefas, mantendo as anteriores.
19. **Vibração:** preferências de notificações por evento. Duração e padrões, com as permissões/canais do Android prevalecendo. Validar no aparelho.
20. **Som personalizado:** mesmo menu por evento. Som do sistema ou arquivo de áudio validado e copiado para diretório privado limitado. Não exportar em backup.
21. **Pop-up de conclusão:** opção no evento de conclusão; banner do próprio Android, não overlay imposto. Disponibilidade depende do canal, do aparelho e do Não Perturbe.
22. **Campos de notificação:** menu de notificações. Porcentagem, quantidade/tamanho, velocidades atual/média, tempos e botões. Sem inventar total, ETA ou checkpoint ausente.
23. **Janela flutuante:** Geral → Exibição. Progresso individual ou agregado, campos, fonte, altura, cantos e deslocamentos. Permissão explícita e sem nome, URL ou perfil. Testar fontes grandes e rotação.
24. **Listas do bloqueador:** Configurações → Navegador → bloqueador. Atualização manual ou programada, validade/estado parcial e última atualização, mantendo última lista válida em falha.
25. **Paisagem em tela cheia:** visualização do navegador. Opção preserva comportamento anterior até alteração, não muda o player interno e restaura orientação ao sair.
26. **Pastas antes dos favoritos:** visualização do navegador. Opção de organização da biblioteca, sem mudanças na página inicial ou barra.
27. **Edição em lote:** Central de transferências → editar downloads em lote. Pasta, prioridade, velocidade, conexões, agendamento e fila; mudança de pasta é rejeitada se houver arquivo parcial/destino já alocado, sem movimentação destrutiva.
28. **Ordem manual:** Central de transferências, menu da tarefa. Cima/baixo/topo/fim na mesma fila e prioridade. Não substitui os limites, a preferência excepcional ou a ordem entre prioridades.
29. **Categorias próprias:** Configurações → Downloads e torrents → Categorias personalizadas. Ícone, nome, extensões, destino autorizado; filtro na aba Downloads. Seis categorias originais preservadas. Destino explicitamente escolhido e regra existente têm precedência; não migra arquivos antigos nem aplica a todos os importadores.
30. **Histórico:** filtro de data na aba Downloads. Hoje, ontem, semana, mês, ano, período personalizado inclusivo, com fuso local e horário de verão. Os filtros anteriores continuam disponíveis.
31. **Gerador de lotes:** ferramenta de links em lote. Não materializa toda a combinação; prévias paginadas e admissão com contagem/cancelamento. Sem o teto anterior de 50 para o gerador; não altera limites de colagem/importação manual.
32. **Semeadura em lote:** tela Torrents → concluídos. Sem teto fixo de 100 na ação; grupos internos, progresso, cancelar após operação atual, preserva semeaduras já admitidas. Só usa dados locais verificados.
33. **Cota móvel por arquivo:** Rede e limites. Mantém progresso em HTTP/HLS comum e torrent; HLS/DASH só usam dados móveis com tamanhos de faixas confiáveis. Manifests e metadados podem ser necessários. Quando a montagem usa faixas temporárias sem checkpoint durável, o bloqueio não preserva os bytes internos não confirmados; esse cenário ainda precisa de recuperação validada por segmento.
34. **Aviso de fim conjunto:** opção de evento da fila. Inclui HTTP, WebDAV, Metalink e transmissões no motor HTTP, além de torrents. Não inclui semeadura ou ferramenta local. Exige conclusão real na sessão, não dispara com trabalhos pendentes/pausados nem restaura alerta antigo.
35. **Proxy por fluxo:** extensão para transferências HTTP diretas e vinculadas a perfil, manifestos/chaves/partes de HLS/DASH, WebDAV e Metalink. Evita conexões diretas silenciosas nessas rotas. A interface do WebView usa proxy por processo, não garante isolamento individual de perfis; não apresentar esse suporte como pronto. Torrents exigem validação nativa integral; quando exigido proxy sem rota auditada, não iniciam a sessão P2P. Isso não é suporte a proxy nativo de torrent.
