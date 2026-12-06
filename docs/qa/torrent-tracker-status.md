# Estado dos rastreadores ativos

A tela de rastreadores lê o estado que o motor já mantém enquanto está em
primeiro plano. Ela não anuncia, executa scrape nem modifica rastreadores.
Quando o motor indica que um rastreador respondeu, a tela exibe uma
resposta anterior, não uma garantia de disponibilidade atual. Sem
evidência de resposta ou falha, o estado permanece desconhecido.

A lista não usa mensagens brutas do motor, endereços de interface ou URLs
de rastreadores em diagnósticos. A associação exata com uma entrada já
presente na tela usa uma chave descartável em memória. Entradas que não
correspondem a uma linha conhecida são identificadas só por número.

O motor copia sua lista nativa; o aplicativo examina até 32 entradas e
quatro destinos ativos por entrada, com intervalo mínimo de três
segundos. Leituras parciais são indicadas. A tela descarta dados antigos
após sete segundos, ao sair de primeiro plano ou ao encerrar a tarefa.

## Verificação

- Conferir localmente rastreadores próprios com resposta anterior, espera
  por resposta e falha; sem uma resposta verificada, zero erros não
  significa sucesso. Usar conteúdo autorizado.
- Abrir e fechar o painel durante pausa, retomada e semeadura. Verificar
  que não há nova consulta ao abrir a tela e que o estado fica
  indisponível ao sair, sem mostrar URLs privadas ou tokens.
- Confirmar no aparelho estados parciais e ausência de resposta;
  testes puros não comprovam anúncios reais em todos os rastreadores.
