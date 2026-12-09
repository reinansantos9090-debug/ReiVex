# Exportar verificações de integridade

Em **Ferramentas → Integridade**, calcule SHA-256 e toque em **Salvar
relatório TXT**. O TXT UTF-8 inclui o digest e, quando o usuário fornece uma
referência válida, a comparação com esse valor. Sem referência, registra somente
o cálculo. Uma referência inválida deve ser corrigida ou removida antes de
exportar.

Em **Verificar lista SFV**, escolha o manifesto e a pasta, execute a verificação e
salve o relatório a partir dos resultados. O TXT registra o resumo e o estado de
cada item na ordem da verificação. Inclui CRC32 de referência e, quando a leitura
foi concluída, CRC32 calculado. Arquivos ausentes, indisponíveis ou não lidos são
identificados separadamente, sem simular comparação. Uma falha geral do
manifesto ou cancelamento não cria resultado exportável. CRC32 não autentica
arquivos nem demonstra sua origem.

Ambos os formatos omitem nomes, caminhos, URIs, conteúdo dos arquivos,
configurações e credenciais. O seletor do Android recebe um nome sugerido fixo e
é aberto somente pela ação explícita de salvar. O ReiVex pede destinos locais
ao seletor; a disponibilidade depende dos provedores instalados. Não há upload
pelo ReiVex, permissão adicional ou escrita nos arquivos conferidos. Em caso de
falha do destino, o aplicativo avisa que ele pode conter um arquivo incompleto.
Um relatório completo termina com `Fim do relatório.`.

## Validação

- JVM: SHA-256 com e sem comparação, insumos inválidos, correspondências e
  divergências SFV, itens não comparados, ordem/privacidade, falha geral e erros
  de abertura, gravação e fechamento.
- Em aparelho físico: confirme destino local, cancelamento sem gravação,
  recusa de permissão do destino, relatório com caracteres UTF-8 e arquivos de
  origem inalterados. Essa verificação do seletor não é substituída pelos testes
  JVM. Se o Android destruir a tela durante o seletor, os resultados e a ação
  pendente são descartados; gere o relatório novamente.
