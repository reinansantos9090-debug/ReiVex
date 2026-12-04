# AGENTS.md — ReiVex

## Objetivo e identidade

O ReiVex é um navegador Android com gerenciador de downloads integrado. Preserve as funcionalidades existentes, a identidade do aplicativo e as decisões aprovadas pelo usuário.

- Mantenha o ReiVex independente do ReiAnix: não misture código, bancos de dados, configurações, credenciais ou assinaturas dos dois projetos.
- Preserve o applicationId `com.reivex.browser`, os dados dos usuários e os contratos de armazenamento e distribuição existentes.
- Consulte o README, a documentação pertinente e o código atual antes de alterar qualquer funcionalidade. Não trate documentos históricos como prova do comportamento atual.

## Preservação obrigatória

- Preserve todas as funcionalidades existentes que funcionam.
- Não remova arquivos, classes, funções, integrações, testes ou proteções apenas porque parecem redundantes ou antigos. Verifique referências, consumidores, dependências e comportamento antes de alterar ou remover algo.
- Se houver dúvida sobre a necessidade de um componente, preserve-o até esclarecer sua função.
- Não faça alterações fora do escopo solicitado. Não transforme uma correção de bug em uma refatoração ou funcionalidade não relacionada.
- Não enfraqueça testes, tratamento de erros, validações ou proteções para obter um build aprovado.
- Preserve dados, configurações, histórico e transferências existentes durante atualizações e migrações.
- Não encerre uma implementação autorizada deixando requisitos pendentes sem informar os bloqueios concretos.

## Funcionalidades reais e dados confiáveis

- Nenhuma opção, botão, configuração ou fluxo pode ser apresentado como funcional se sua implementação não existir.
- Não apresente simulações, dados fictícios, respostas de sucesso falsas ou implementações incompletas como funcionalidades reais em produção.
- Nunca invente velocidade, progresso, tamanho, tempo restante, conexões, pares, integridade ou status de downloads. Quando um valor não puder ser determinado, indique que é desconhecido.
- Toda configuração deve ser aplicada ao componente que controla. Persista as configurações conforme seu contrato, respeitando modos temporários e privados.
- Toda nova opção de configuração deve ser localizada pela busca de configurações existente, com rótulo e palavras-chave coerentes.
- Verifique APIs e bibliotecas desconhecidas na documentação oficial ou no código-fonte real antes de utilizá-las. Não invente métodos ou contratos.
- Defina critérios de aceitação verificáveis antes de implementar funcionalidades ou modificar fluxos complexos.
- Mantenha a documentação e os contratos pertinentes atualizados quando o comportamento mudar. Comentários devem explicar as decisões necessárias, sem depender de notas privadas externas.

## Interface e experiência de uso

- Preserve o design, a organização, a navegação e a responsividade aprovados pelo usuário.
- Utilize os padrões visuais, componentes, ícones, cores e estilos já adotados pelo ReiVex. Não introduza inconsistências visuais sem autorização.
- Respeite diferentes dimensões de tela, orientações, áreas seguras e configurações de acessibilidade.
- Utilize mensagens claras, naturais e compreensíveis. Evite códigos técnicos e jargões desnecessários nas telas destinadas ao usuário.
- Quando ocorrer um erro, informe o motivo conhecido e ofereça uma ação de recuperação quando possível. Não prometa recuperação quando ela não for tecnicamente viável.
- Não ignore silenciosamente links, arquivos ou outros compartilhamentos recebidos de aplicativos externos. Abra o fluxo apropriado ou apresente uma explicação clara quando o conteúdo não for compatível.
- Não apresente alegações sobre funcionalidades ou resultados que o código e as validações não comprovem.

## Áreas críticas: downloads, navegador e armazenamento

- Preserve os contratos existentes da fila de downloads, pausa, retomada, cancelamento, repetição, persistência e recuperação após interrupções.
- Mantenha estados e transições de downloads coerentes, incluindo aguardando, ativo, pausado, concluído e falha. Não apresente um download como concluído antes de confirmar sua finalização.
- Proteja o progresso e os arquivos parciais. Não descarte dados recuperáveis nem sobrescreva arquivos sem respeitar as escolhas do usuário.
- Preserve os contratos de navegação, guias, sessões, histórico, privacidade, permissões e compartilhamento.
- Respeite o escopo de acesso às pastas e arquivos concedido pelo usuário. Não trate falhas temporárias ou permissões revogadas como autorização para apagar dados.
- Nos recursos de comunicação entre dispositivos, exija autorização adequada e mantenha o acesso restrito aos dispositivos e arquivos autorizados.

## Segurança, privacidade e Google Play

- Proteja cookies, sessões, tokens, credenciais, arquivos privados e informações sensíveis. Preserve a criptografia e as proteções existentes.
- Não exponha segredos em código, logs, commits, testes ou artefatos. Não reutilize chaves ou credenciais do ReiAnix.
- Solicite permissões somente quando justificadas pela funcionalidade. Explique sua finalidade e ofereça uma alternativa ou caminho de recuperação quando forem negadas.
- Respeite as restrições de segurança e privacidade do Android e as políticas aplicáveis da Google Play.
- Não adicione fontes pré-configuradas que incentivem violações de direitos autorais, mecanismos de evasão de proteções ou funcionalidades incompatíveis com a distribuição pretendida.
- Preserve os avisos de licenças e as obrigações legais das bibliotecas utilizadas.

## Atualizações, assinatura e distribuição

- Preserve a compatibilidade com as instalações existentes, os dados do usuário e o mecanismo de atualização adotado pelo projeto.
- Não altere applicationId, assinatura, chaves de release, versionamento ou configuração de distribuição fora do escopo explicitamente autorizado.
- Proteja a chave original de assinatura e os segredos de release do ReiVex. Não publique chaves privadas nem credenciais no repositório.
- Não confunda APK de teste com APK de distribuição. Informe o tipo de artefato e suas limitações de instalação ou atualização.
- Não publique releases, tags ou versões sem autorização.

## Trabalho com múltiplos agentes

- Antes de delegar, defina responsabilidades, critérios de aceitação e interfaces entre as tarefas.
- Atribua a cada agente um escopo e os arquivos pelos quais será responsável. Dois agentes não devem editar simultaneamente o mesmo arquivo.
- Coordene dependências e alterações compartilhadas para evitar conflitos, duplicação e perda de trabalho.
- Revise e integre os resultados de todos os agentes antes de considerar a implementação concluída.
- Não declare que uma tarefa foi delegada, executada ou concluída sem evidências reais.

## Fluxo Git e execução segura

- Entenda o estado atual do repositório e o escopo autorizado antes de editar.
- Reúna as alterações solicitadas em uma única PR, a partir da branch main atual, salvo orientação explícita diferente do usuário.
- Não faça commits diretamente na main nem mescle PRs sem autorização explícita do usuário.
- Preserve alterações de outros agentes e do usuário. Não sobrescreva trabalho existente nem reverta mudanças alheias fora do escopo.
- Quando a tarefa for de implementação, entregue a implementação autorizada, não apenas recomendações.
- Não amplie o escopo nem inicie outra tarefa sem autorização.
- Se houver bloqueio que impeça a conclusão, informe o motivo concreto e o que permanece pendente.

## Validação e conclusão

Para alterações que afetem o funcionamento do aplicativo:

1. Revise o diff completo e confira os arquivos modificados.
2. Verifique os critérios de aceitação e os fluxos diretamente afetados.
3. Execute os testes e builds aplicáveis conforme a autorização e os workflows existentes.
4. Não remova testes, desative proteções ou enfraqueça verificações para obter aprovação.
5. Confira as validações exigidas no SHA final. Um build anterior aprovado não valida alterações posteriores.
6. Quando um build aplicável falhar, identifique a causa, corrija-a dentro do escopo autorizado e informe qualquer bloqueio externo.
7. Diferencie análise estática, testes executados, build aprovado, artefato gerado e validação em dispositivo físico.

Não declare uma implementação concluída enquanto seus requisitos obrigatórios ou validações aplicáveis estiverem pendentes. Não invente resultados, links, commits ou evidências. Informe explicitamente o que não pôde ser verificado.

Alterações exclusivamente documentais não exigem gerar um APK ou disparar testes de aplicativo apenas por rotina. Respeite as instruções específicas do usuário sobre execução e acompanhamento de CI.

## Prioridade

Preserve a integridade dos dados, a segurança, a estabilidade e as funcionalidades existentes. Cumpra o escopo autorizado e mantenha as decisões aprovadas pelo usuário. Quando houver conflito entre simplificar uma implementação e preservar um comportamento necessário, preserve o comportamento.
