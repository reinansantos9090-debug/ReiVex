# Configurações avançadas do ReiVex

Entrar por **Configurações → Downloads → Configurações avançadas**. A tela concentra as opções da referência sem retirar os atalhos existentes nem alterar as escolhas padrão da fila. Os recursos que aumentam o consumo de energia, antecipam a transferência, mudam o cliente HTTP ou redistribuem arquivos exigem ativação explícita.

- **Arquivos e filtros:** escolha um app preferido para abrir arquivos; o seletor do Android continua disponível se o app não aceitar aquele tipo. Importe uma lista local de hosts, domínios simples ou regras estritas `||domínio^`. Sintaxes de script e filtros arbitrários não são executadas. As listas integradas mantêm seu mecanismo atual. A lista local não bloqueia navegação principal nem desafios de verificação.
- **Energia:** tela ligada apenas em primeiro plano. Bloqueios de CPU e Wi-Fi opcionais são exclusivos das transferências realmente ativas e liberados ao esvaziar a fila, cancelar ou interromper o motor. O Android pode reduzir ou ignorar o bloqueio de Wi-Fi conforme o aparelho.
- **Mídia:** aproveita a conversão TS→MP4/AAC compatível do ReiVex e permite manter TS após falha. Não troca a extensão de um vídeo incompatível nem baixa legendas sem ação. A captura reconhece arquivos de legenda vinculados por `track` a um vídeo visível da página principal; playlists de legendas ou legendas embutidas não passam a ser extraídas. Os arquivos de legenda vão para `Downloads/ReiVex/Vídeos` quando a opção está ativa e não há pasta escolhida. HLS/DASH reconhecidos podem usar armazenamento interno para a transferência temporária e publicam no destino usual. O serviço de limpeza age apenas sobre temporários desativados da conversão, não sobre partes em retomada.
- **Rede:** o OkHttp opcional compartilha a validação de redirecionamentos, cabeçalhos e faixas do motor existente. O WebView e conversões adaptativas do Android continuam usando os clientes da própria plataforma. O modo antecipado mantém a janela ocupada sem elevar o limite configurado de conexões; o tamanho é reservado somente quando o servidor confirmou HTTP segmentado e tamanho conhecido. Uma área vazia não conta como progresso; só bytes contíguos gravados e sincronizados reaparecem após retomar.
- **Fila e entrada de links:** novos links podem ganhar uma espera padrão configurável em minutos. Agendamentos explícitos prevalecem. A lista de filtros visíveis permite incluir Erros e Agendados, e o Agendador abre o painel existente. Contagens podem ser mostradas ou ocultadas. A integração com um 1DM+ externo não é necessária: o ajuste equivalente encaminha os links recebidos pelo navegador ao editor do próprio ReiVex, sem baixar automaticamente. Os dois manipuladores HTTP/HTTPS são independentes para o Android; desativá-los não bloqueia digitar endereços no app ou usar Compartilhar.

## Validação em aparelho físico, pendente

No Galaxy A15, mantenha uma transferência ativa, pause ou cancele e confira tela, bateria e Wi‑Fi. Teste com um MP4/TS autorizado, um HLS pequeno, legendas VTT/SRT vinculadas a um vídeo, e um arquivo grande com faixas confirmadas. Confira que o redirecionamento entre hosts não recebe credenciais do endereço original, use seletor de arquivos, alterne os manipuladores no Android e verifique agenda, filtros, contagem e retomada sem perda do prefixo. Desative o bloqueio de anúncios para confirmar que a lista importada deixa de interferir, e reative para validar a lista.

### Gráfico de velocidade por download

O menu de uma transferência na aba Downloads abre o gráfico. Ele reúne
até 60 medições dos últimos cinco minutos enquanto o diálogo está aberto,
sem consultar a rede nem gravar histórico. Pausas e velocidades não medidas
ficam como lacunas, e o gráfico respeita a preferência de bits ou bytes por
segundo. Fechar o diálogo descarta as amostras.

### Espelhos Metalink

Na importação de um manifesto confiável, revise as fontes antes de entrar
na fila. O ReiVex pode tentar outra origem confirmada após uma falha de
conexão ou uma resposta elegível. O limite de tentativas e a espera do
servidor continuam valendo. O app não encaminha cookies, senhas ou
cabeçalhos do navegador aos espelhos.

Se um Metalink v4 aprovado contém uma tabela completa de SHA-256 ou
SHA-512 por parte, uma interrupção pode levar ao próximo espelho
confirmado. O app relê a parte salva, confere seus hashes e reaproveita
somente a sequência de partes completas e válidas desde o início. O
espelho precisa devolver a faixa restante e confirmar o tamanho declarado.
Se devolver o arquivo inteiro, o app reinicia a gravação no byte zero.
Sem a tabela de partes, a troca automática continua limitada a tentativas
sem bytes gravados. Divergência do hash completo continua impedindo a
conclusão e não aciona outra troca de fonte.

Referências [RFC 5854](https://www.rfc-editor.org/rfc/rfc5854.html),
[RFC 6249](https://www.rfc-editor.org/rfc/rfc6249.html) e
[RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html).
