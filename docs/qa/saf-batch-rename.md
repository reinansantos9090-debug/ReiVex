# Renomear downloads concluídos em lote

Em **Arquivos → Gerenciador de arquivos**, abra uma pasta autorizada e toque
em **Renomear em lote**. Selecione até 20 arquivos, escolha a regra literal
e revise os novos nomes antes de confirmar. O lote só aceita arquivos
diretamente exibidos na pasta com suporte a renomeação e um único registro
concluído que use exatamente a URI selecionada. A extensão é mantida.
Nomes em uso, inclusive os equivalentes em Unicode ou diferentes apenas
por maiúsculas/minúsculas, são conflitos; o lote não troca nomes entre itens.

O app revalida cada arquivo, a permissão e o registro antes da alteração.
O [provedor do Android pode devolver uma nova URI](https://developer.android.com/reference/android/provider/DocumentsContract#renameDocument(android.content.ContentResolver,%20android.net.Uri,%20java.lang.String)).
A URI e o nome efetivos são consultados antes de atualizar o registro, que
mantém o ID, a integridade e a URI virtual. Se o provedor ajustar um nome
válido, o app registra a mudança comprovada e para. Se não confirmar a
mudança ou a referência, orienta a conferir a pasta e não altera os itens
seguintes. A pasta e o banco não compartilham uma transação; não há reversão
automática. O app nunca pede sobrescrita. Alterações externas concorrentes
continuam sujeitas às garantias do provedor.

No aparelho, teste colisão, permissão revogada, mudança de URI, nome ajustado
pelo provedor e interrupção após o primeiro item. Confirme a reprodução e
o histórico dos arquivos renomeados, sem alterar os que não foram executados.
