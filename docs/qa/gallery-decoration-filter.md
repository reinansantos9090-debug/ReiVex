# Ocultar imagens decorativas da galeria

A galeria abre com todas as imagens que o ReiVex encontrou. Use
**Ocultar imagens decorativas** para esconder as imagens que a página marcou
explicitamente como decorativas ou ocultas para tecnologias assistivas.
O filtro só vale na galeria aberta. Use **Mostrar imagens decorativas** para
ver a lista completa novamente.

Imagens com descrição, título ou associação a controles ou links continuam
visíveis. Tamanho, nome de arquivo e aparência não classificam ícones ou
avatares. Fundos CSS e recursos cuja marcação não pôde ser confirmada não são
tratados como decorativos. A galeria preserva os grupos responsivos; se um
mesmo endereço aparece também em um uso sem essa marca, não o esconde.

O filtro não baixa nem remove nada. Se uma imagem já estava marcada, permanece
selecionada e a galeria informa quantas seleções estão fora do filtro. O
atalho de maior resolução não escolhe novos decorativos enquanto o filtro
estiver ativado. A galeria não consulta os endereços e não tenta detectar
decorativos fora da área capturada.

## Verificação

- As fixtures locais cobrem marcação direta, imagens descritas e interativas,
  URLs duplicadas, grupos responsivos e o teto de bytes da captura.
- No Galaxy A15, selecionar manualmente uma decoração, ativar o filtro,
  usar o atalho de tamanho e confirmar se a seleção anterior continua na
  revisão. Abrir e fechar a galeria deve voltar ao filtro desligado.
