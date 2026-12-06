# ReiVex: verificação da biblioteca offline, recuperação e conexão local

Este é o roteiro de aceitação. Uma etapa só deve ser marcada como verificada depois de executar o fluxo descrito e observar o resultado. Os testes em dispositivo não são substituídos pela compilação do APK.

## Biblioteca offline e espaços do navegador

- Abra no perfil normal uma página de teste com título, texto, CSS, uma imagem local do servidor e um link externo. Salve pelo menu do navegador.
- Feche a guia, ative o modo avião e abra o registro local. O texto, estilo e recursos compatíveis capturados devem aparecer. Dê uma olhada no log do servidor depois de recarregar a prévia: a leitura offline não deve gerar requisições externas. Um link na prévia não deve permitir sair silenciosamente para a rede.
- Feche e reabra o aplicativo; a coleção ainda deve funcionar. Remova a página e confira que não está mais disponível e que o arquivo foi removido.
- Em dois perfis, cadastre um cookie/entre em uma conta de teste em apenas um. Confirme que o outro não vê os cookies, histórico, abas, permissões nem a coleção do primeiro. Teste a troca de perfil, a volta ao perfil normal, a sessão privada e o aviso em WebView sem suporte a múltiplos perfis.
- Não espere capturar vídeo ao vivo, DRM, estados de JavaScript executando ou recursos não carregados. Confirme a renderização real dos MHTML no WebView que equipa o Galaxy A15.

## Recuperação de downloads

- Use um servidor HTTP de teste local e autorizado. Interrompa o envio após alguns megabytes, solte a rede e restabeleça-a. Compare os bytes e SHA-256 do arquivo final com a origem.
- Teste arquivo truncado, conexão sem dados e erro temporário do servidor. Confirme diagnóstico correto, retentativa limitada com espera e que a notificação não chama arquivo parcial de concluído.
- Troque ETag/conteúdo entre tentativas. O motor não deve concatenar duas versões do arquivo. Teste um servidor que não aceita HTTP Range.
- Remova a permissão SAF de um destino ou use ambiente de teste sem espaço. Confirme que o diagnóstico indica armazenamento e oferece ação adequada sem retentar indefinidamente.
- Pause e cancele manualmente durante a recuperação. A intenção do usuário vence a fila automática. Repita com Wi-Fi/VPN/bateria configurados.

## Entre dispositivos

- Na mesma rede privada, abra **Ferramentas → Entre dispositivos** e inicie uma sessão. Teste o QR e endereço copiável com um segundo aparelho e com um computador. Confira a impressão SHA-256 no anfitrião antes de parear. A conexão usa TLS e não tem alternativa HTTP.
- Envie um arquivo pequeno, um grande e uma pasta autorizada. Compare nomes e hashes e confirme o destino. Envie um texto e um link intencionalmente nos dois sentidos. Nada deve copiar automaticamente a área de transferência.
- Confirme que a lista só mostra os arquivos selecionados e que o histórico não divulga conteúdo, IP, tokens nem credenciais. Teste cancelar uma transferência e renomear arquivos com caracteres incomuns.
- Tente abrir a sessão com o código errado, expirado ou após encerrá-la. Saia da tela, bloqueie o celular e mude de rede. Confirme que o serviço para e os links anteriores não voltam a funcionar. Redes de convidados podem bloquear a comunicação direta entre clientes.
- Execute em dois dispositivos reais. Os testes HTTP de loopback apenas exercitam o protocolo; eles não validam permissões, câmera, firewall ou rede física.

## Cobertura e limites da implementação

- A cópia offline é feita com [WebView.saveWebArchive](https://developer.android.com/reference/android/webkit/WebView#saveWebArchive(java.lang.String,%20boolean,%20android.webkit.ValueCallback%3Cjava.lang.String%3E)). O leitor abre somente um URI privado e temporário, sem JavaScript nem rede. Não inclui a sessão privada. Limites de armazenamento persistido: até 12 MiB por página, 50 por perfil e 200 MiB no total. O WebView precisa concluir a gravação temporária antes que o ReiVex confira o tamanho.
- Os perfis nomeados dependem de [AndroidX WebKit MULTI_PROFILE](https://developer.android.com/reference/androidx/webkit/ProfileStore). Se indisponível, o app não mostra a sessão padrão como se fosse a sessão nomeada. O perfil padrão continua com o comportamento atual. A exclusão de perfis usados pode exigir novo início do processo WebView. A integração com a fila usa a sessão WebView que criou o download, sem recorrer aos cookies do perfil padrão.
- A conexão funciona pela rede Wi-Fi IPv4 privada escolhida no Android, sem conta, servidor externo ou descoberta automática. O outro dispositivo usa seu navegador. O QR e código vencem; o acesso a arquivos enviados é individual e as sessões podem ser revogadas. O serviço não fica escutando em segundo plano. O aparelho é autenticado pelo certificado TLS e pelo pareamento. Use Wi-Fi privado; redes de convidados com isolamento podem impedir a conexão. Não ignore avisos de certificado. Veja [conexão criptografada local](reivex-local-tls.md). [Permissões de rede no Android](https://developer.android.com/privacy-and-security/local-network-permission).
- O ReiVex prepara uma pasta autorizada como ZIP, preservando nomes compatíveis e subpastas, com até 300 entradas, 12 níveis, 256 MiB de conteúdo bruto e 256 MiB de saída. A preparação é temporária. Arquivos recebidos ficam no espaço privado do app até a exportação explícita; textos e links são mantidos só em memória enquanto a sessão está aberta e não são abertos automaticamente.
- Do aparelho que hospeda o ReiVex, uma pasta sai como ZIP. Na página web do aparelho conectado, uma seleção de pasta pode enviar os arquivos individualmente; para preservar a estrutura nesse sentido, envie um ZIP já criado.
- Em falha de armazenamento confirmada, o motor faz até 12 retentativas automáticas com espera. Ao esgotar, pede liberar espaço ou reautorizar o destino e conserva o parcial. Eventos de rede continuam usando a política de retentativas configurada.

### Destaques no backup de coleções

A opção **Incluir destaques de artigos** é desmarcada por padrão no
diálogo de exportação. A versão 3 só é usada quando há destaques
válidos incluídos. As versões anteriores continuam importáveis. O ZIP
não é criptografado: o conteúdo salvo e as anotações podem ser
pessoais. O manifesto não duplica a passagem marcada, a URL de
origem ou os identificadores internos do perfil e do artigo.

A importação faz cópias com novos IDs. Em um artigo anotado, os bytes
copiados são conferidos com o SHA-256 do MHTML e os intervalos são
validados no texto extraído da própria cópia. Se o texto mudar ou
a vinculação não corresponder, a importação é desfeita; não se
adivinham posições. Nenhuma URL de origem, navegação ou atualização
em rede é ativada. Teste no aparelho cancelar o seletor, exportar
somente uma coleção e importar em outro perfil conferindo os destaques.
