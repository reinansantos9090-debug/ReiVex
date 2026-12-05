# Player e abertura de arquivos: regressões após a PR #41

Esta continuação parte da `main` já com as PRs #40 e #41. O player de referência é [58d7b06](https://github.com/reinansantos9090-debug/ReiVex/tree/58d7b061f4fab8c8dca93a75f46323135bc38a67). Não altera a aparência aprovada, reintroduz catálogos nem muda as permissões de armazenamento do app.

## Caminho para reproduzir e conferir no aparelho

1. Use **Arquivos → Vídeos** para abrir um vídeo local. Em retrato e paisagem, compare com o build #212: voltar e título no topo, reprodução/busca no centro e linha do tempo, bloqueio e menu embaixo. O toque em cada botão deve executar apenas a sua ação.
2. Toque no fundo para revelar/ocultar controles. Teste deslizar para brilho, volume e posição, toque duplo, pinça e pressão longa. Soltar, bloquear, sair do vídeo ou trocar de janela não deve deixar a velocidade temporária presa. Use a borda do sistema normalmente. Com opções abertas, Voltar fecha o painel antes do vídeo.
3. Abra o mesmo vídeo pelo gerenciador de uma pasta SAF. Confirme que abre em tela cheia, sem seletor ou barra principal do ReiVex. Voltar deve mostrar a mesma subpasta. Repita com música, imagem, PDF, EPUB e TXT e confira os leitores correspondentes.
4. Confira um arquivo sem leitor interno e **Abrir com outro aplicativo** no menu de um arquivo compatível. O visualizador externo deve receber apenas leitura daquele documento. Revogue a permissão da pasta e confira a mensagem ao tentar abrir de novo. Um arquivo sem codec disponível deve mostrar o erro do leitor; o menu externo é uma alternativa, não deve aparecer automaticamente no meio da reprodução.
5. Cancele um download enquanto escreve em uma pasta SAF. Confirme a exclusão pelo provedor; após revogar a autorização, o ReiVex deve conservar a referência para tentar de novo. Confira também o comportamento das transferências no armazenamento padrão do Android.

## Evidência e limites

- O host antigo posicionava três regiões distintas por gravidade do Android. O controle de tela inteira novo mantém as dimensões históricas das regiões em Compose e preserva os componentes visuais.
- O Android exige que a superfície de gestos assuma o toque inicial para continuar recebendo o gesto. O controle de vídeo nativo pode não assumir o toque quando sua própria interface está desligada, mesmo que a interface Compose esteja sobre o vídeo. As regiões de toque dos botões, bordas do sistema e PiP não devem ser reivindicadas pelo fundo. [Entrega de toques no Android](https://developer.android.com/develop/ui/views/touch-and-input/gestures/viewgroup) e [hit test no Compose](https://developer.android.com/develop/ui/compose/touch-input/pointer-input/understand-gestures).
- SAF usa um contrato de documentos, distinto da exclusão de itens MediaStore. A limpeza só deve descartar a referência após exclusão ou ausência confirmada. [Contrato de exclusão no Android](https://developer.android.com/reference/android/provider/DocumentsContract#deleteDocument(android.content.ContentResolver,android.net.Uri)).
- Os testes automatizados exercitam a lógica e a entrega de toque em ambiente JVM. A comparação visual e a resposta a gestos, PiP, codecs, permissões de provedores reais, o consumo de recursos e a fluidez ainda exigem o Galaxy A15. A recriação de uma revisão de link compartilhado depois de alterações manuais é um caso de verificação adicional, não uma correção comprovada nesta PR.
