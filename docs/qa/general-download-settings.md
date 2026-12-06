# Configurações gerais do ReiVex
Referência: dois prints das Configurações gerais do 1DM enviados pelo mantenedor. Implementação própria; não há código ou dependência do 1DM.

| Opção de referência | Caminho e comportamento no ReiVex |
| --- | --- |
| Ícone, tema, seguir tema do Android, reduzir animações | Configurações → Aparência do app. O ícone principal continua padrão. O tema AMOLED preserva o padrão, e a preferência por menos movimento desativa transições de página. O launcher pode atualizar ou remover um ícone fixado ao mudar o componente. |
| Idioma | A interface continua em português brasileiro. Não foram cadastrados idiomas sem tradução. |
| Ações primária, secundária, terceira e quarta | Configurações → Blocos de acesso rápido. Quatro atalhos do painel rápido do Android, com destinos internos configuráveis. Cada bloco depende da inclusão pelo usuário. |
| Capturar links, notificação persistente, qualquer URL e extensões ignoradas | Configurações → Download inteligente, reutilizando as preferências existentes. Android 10+ só permite ler a área de transferência quando o app tem foco. O atalho abre o ReiVex; não monitora outros apps nessas versões. |
| Abrir página no navegador | No cartão de sugestão, páginas reconhecidas podem abrir no navegador integrado. Uma URL ambígua sem extensão não é tratada automaticamente como página. |
| Pular editor, confirmar repetidos e início automático | Opções para sugestões do Download inteligente. Nada inicia apenas por copiar ou receber um Intent. Depois de toque explícito, só arquivos HTTPS diretos de tipos conhecidos sem assinatura ou query podem pular o editor. Casos duvidosos, autenticação e conflitos de nome vão para o editor. Desligar início automático cria o item pausado. Um link já cadastrado nunca é sobrescrito. |
| Renomear por tamanho diferente | Quando o tamanho exato está disponível, usa um novo sufixo ao encontrar nome correspondente no catálogo, na mesma pasta, com tamanho confirmado e diferente. Tamanhos desconhecidos ou iguais não sugerem renome. O Android pode acrescentar próprio sufixo quando o destino contém um arquivo fora do catálogo. |
| Notificações de inclusão/início/falha e vibração | Avisos não essenciais de inclusão e erro podem ser silenciados; o progresso obrigatório e as conclusões permanecem. O toque tátil ao detectar uma sugestão é opcional e respeita a configuração do aparelho. |
| Classificação e Wi-Fi | Pastas por tipo são opt-in (Configurações avançadas), para novos arquivos no destino padrão público do Android 10+; pastas explícitas e o destino dedicado de legendas prevalecem. “Somente Wi-Fi” é distinto de “Somente redes sem medição”; afeta as transferências por link e usa a rede ativa reportada pelo Android. Torrents mantêm suas próprias políticas. |
| Filtro de tipo e tempo, bits/s, formato, altura e posição da barra, tempo estimado e nome completo | Configurações → Exibição dos downloads. Tempo estimado depende de velocidade e tamanho suficientes; tamanhos aproximados não são convertidos em percentuais exatos. |
| Progresso de múltiplas partes | Exibe dados de partes HLS já registrados. Não simula progresso por parte para outros motores quando falta uma medida. |
| Oferta de VPN, consentimento de publicidade e redefinição de exclusões | Não foi criada oferta, coleta personalizada ou lista de exclusões só para imitar o menu. As categorias de notificação existentes continuam nos ajustes do Android. |
| Puxar para atualizar e atalhos flutuantes | A atualização por gesto é opcional; o atalho flutuante de navegador e a troca de posição dos atalhos também são opt-in. |
| Barra de progresso: toque no ícone para abrir a fila | A opção transforma o ícone de um cartão com progresso em atalho acessível para a Fila, sem alterar a área de toque da barra. |
| Ocultar ajuda | A lista de downloads não contém os botões de ajuda do 1DM, portanto não há controle sem efeito. |
| Voltar pressionado por muito tempo | O gesto Voltar do Android não é interceptado. Use o atalho Navegador na navegação do app ou o atalho do painel rápido. |

## Validação no Galaxy A15
1. Confirmar tema, contraste de ícones de navegação, troca de ícone no One UI e configuração das quatro ações do painel rápido.
2. Copiar um link normal, um PDF direto, um link assinado e uma página em outro app. Voltar ao ReiVex e testar revisão, fila pausada, início imediato, exclusão por extensão e toque na notificação. Confirmar que sessão privada não transmite histórico ou credenciais.
3. Baixar em Wi-Fi e mudar para dados móveis; verificar pausa e retomada da fila e diferença para a opção “sem medição”.
4. Conferir filtros, barra e legibilidade com zoom e fontes ampliadas. Testar pastas padrão, pastas por tipo e uma pasta escolhida pelo seletor do Android.
