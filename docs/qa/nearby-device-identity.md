# Identificação em Entre dispositivos

Em **Entre dispositivos → Identificação deste aparelho → Personalizar**, defina um nome opcional e escolha um ícone local. Em uma instalação existente sem essas preferências, aparecem o ícone padrão e **Este aparelho**. A identificação não é usada em anúncios mDNS nem no código QR.

Ao conectar a outro ReiVex e comparar a impressão digital, a caixa de compartilhar o nome personalizado começa desmarcada a cada pareamento. Marcá-la envia somente o nome nesse pareamento pela conexão TLS existente que valida a impressão digital. Sem marcar, fica o rótulo genérico **ReiVex Android**. O ícone permanece exclusivamente no aparelho.

## Verificação física

1. No Galaxy A15, altere nome e ícone e abra o painel novamente para conferir a persistência.
2. Compare o nome exibido pelo outro aparelho em dois pareamentos: sem compartilhar e compartilhando. Confirme que a escolha não é lembrada na próxima tentativa.
3. Cancele na confirmação da impressão digital e verifique que a conexão não é estabelecida. Confirme também que mDNS e o QR não exibem o novo nome.
