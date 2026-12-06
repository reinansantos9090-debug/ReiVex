# Validação da prévia no Galaxy A15

Use arquivos, sites e repositórios próprios de teste, sem credenciais reais nos
logs ou nas gravações. Anote a versão do APK, SHA, versão de Android e de WebView.
O GitHub Actions verifica compilação, identidade de pacote e assinatura. Isso não
prova instalação, migração ou desempenho no aparelho.

**Não desinstale a versão atual para testar.** O APK de PR pode usar certificado
temporário. O Android não atualiza um app com o mesmo pacote e outro certificado;
desinstalar pode apagar a fila e dados locais. Para testar migração, use um APK com
a mesma assinatura confiável ou um aparelho/perfil de teste com os dados do cenário.

| Prioridade | Cenário | Evidência esperada |
| --- | --- | --- |
| P0 | Atualizar versão anterior assinada; abrir com fila pendente | Fila, arquivo parcial, configurações e atalhos de compartilhamento mantidos |
| P0 | Baixar fonte comum, fonte com Range e fonte HLS autorizada | Bytes/nomes corretos, hashes válidos quando informados, fila não duplica |
| P0 | Pausar, retomar, cancelar, reiniciar app, desligar Wi-Fi | Estado correto e sem arquivo órfão; retomada real só quando o servidor permite |
| P0 | Fila simultânea, prioridade, início agendado, limite global | Taxa comparável ao APK-base sem limite; limites e ordem aplicados quando ativos |
| P0 | Limitar um item HTTP/HLS e deixar outro sem limite individual | Taxa controlada somente no item escolhido, respeitando também o limite global; pausar e retomar mantém a seleção |
| P0 | Salvar numa pasta SAF, reiniciar aparelho e revogar acesso | Permissão persistente funciona; revogação é tratada sem perda silenciosa |
| P0 | Compartilhar e abrir arquivo concluído, remover registro | Somente o URI autorizado é entregue ao app destinatário; remoção não apaga o arquivo |
| P0 | Enviar download pelo navegador | Confirmação aparece, a fila recebe um item, retornar à aba não perde a sessão |
| P0 | Sugestão do player na página e troca de aba | Consulta nativa só após confirmar na página original; cancelar não inicia a transferência |
| P0 | Página HTTPS com recurso HTTP misto e página com certificado inválido | Recursos mistos bloqueados; certificado inválido não é aceito |
| P0 | Abas, favoritos, histórico, restauração e bloqueio de pop-ups | Abas preservam estado; bloqueios e exceções funcionam na origem escolhida |
| P0 | Sessão privada com WebView compatível e sem o recurso | Cookies e histórico isolados; encerramento, recriação e bloqueio coerentes com a versão |
| P0 | Câmera/mic permitido, negado e revogado | Nada é concedido antes da confirmação correspondente; outra origem não herda acesso |
| P0 | Pouca memória, rotação, DPI e fonte ampliada | Navegação sem truncar controles importantes; UI utilizável durante downloads |
| P1 | Atividades, filtros, registro por categoria e limpeza | Mudanças reais, sem spam de progresso ou dados de sessão privada |
| P1 | GitHub App em instalação de teste, desconexão e offline | Acesso limitado às permissões aprovadas; nenhuma escrita sem confirmação |
| P1 | Vincular uma issue pública a um projeto ativo duas vezes | Um único link local, visível offline, removível sem alterar o GitHub |
| P1 | Abrir armazenamento e limpar somente o cache ou ícones | Números atualizam sem apagar downloads, favoritos ou projetos; falha de medição aparece como indisponível |
| P1 | Releases públicas, notificação permitida/negada, erro de rede | Cache sinalizado, atualização identificada, nenhuma instalação automática |
| P2 | Projetos, tarefas/anotações e busca global sem rede | Dados locais acessíveis, links abrem no lugar correto |
| P2 | Backup válido, inválido e restauração com conflitos | Prévia antes de gravar; v1 preserva atalhos, v2 restaura a seleção; sem tokens no arquivo |

Compare desempenho com o mesmo conjunto de URLs, servidor, dispositivo e rede.
Registre tempo até primeiro byte, taxa média, tempo final e se a interface
permaneceu responsiva. Não conclua que não houve regressão só pela velocidade
instantânea de um único download.
