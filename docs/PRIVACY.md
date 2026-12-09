# Dados e privacidade no ReiVex

- **Downloads.** A fila e as preferências são locais. As transferências fazem
  requisições aos servidores escolhidos pelo usuário. Credenciais e URLs sensíveis
  devem permanecer fora do histórico de atividades; o ReiVex não envia a fila
  para um servidor próprio.
- **Navegador.** Sites recebem as requisições normais do Android WebView.
  Favoritos e histórico comuns são locais. Onde houver suporte a perfis do
  WebView, o modo privado opera em um perfil separado e não salva histórico no
  ReiVex. Não traz anonimato perante sites, operadoras ou serviços de rede.
  Câmera, microfone e localização aproximada no modo normal exigem consentimento.
  Em Configurações, operações separadas limpam cookies, armazenamento de sites
  e cache. O GitHub conectado ao módulo separado não é desconectado nessa limpeza.
- **Cofre de credenciais.** Credenciais salvas manualmente ficam no aparelho,
  vinculadas ao perfil e à origem HTTPS, cifradas com AES/GCM e chaves do Android
  Keystore. O preenchimento interno do navegador normal, quando compatível,
  exige confirmação e autenticação do Android; usa um script em mundo isolado
  para preencher o formulário principal da mesma origem, sem enviá-lo.
  Alguns formulários podem não reconhecer o preenchimento; confira antes de entrar.
  O recurso não funciona na sessão privada e não é um serviço Autofill do sistema.
- **GitHub e atualizações.** Os módulos legados permanecem no código, sem entrada
  na navegação atual. Quando ativos, suas consultas vão às APIs do GitHub. Pesquisas públicas
  recebem somente o termo digitado no diálogo próprio; a pesquisa local não
  envia texto. Consultas públicas autorizadas pelo usuário podem manter uma cópia
  temporária e datada. Consultas autenticadas e privadas não são guardadas nesse
  cache. Autorização GitHub é opcional e depende de uma GitHub App configurada.
- **Atividades.** O usuário controla quais categorias registrar. O acompanhamento
  periódico de repositórios públicos está inativo na versão atual. O histórico
  auxiliar tem fila limitada; em sobrecarga, entradas ainda pendentes mais antigas
  podem ser descartadas sem interromper operações principais. Navegação privada
  não entra no histórico.
- **Conexões do navegador.** Páginas HTTPS não podem carregar recursos
  HTTP mistos; a Navegação Segura do WebView é habilitada quando suportada.
  Endereços HTTP continuam possíveis e não são criptografados. No modo privado,
  o aplicativo exibe aviso de HTTP e pede confirmação nas navegações detectadas;
  o WebView não permite interceptar todos os métodos e redirecionamentos.
  O ReiVex não ignora erros de certificado.
- **Captura de mídia.** Uma sugestão da página não autoriza uma consulta
  nativa. A consulta só começa após confirmação explícita no app, na mesma
  navegação. Consultar o tamanho é opcional no diálogo vindo do navegador.
  O encaminhamento à fila é uma confirmação separada.
- **Vídeos locais.** A lista lê os arquivos conhecidos do gerenciador. As miniaturas
  são extraídas no aparelho; nenhum título, caminho nem arquivo é enviado a catálogos.
  Ao atualizar de uma versão com catálogo remoto, o app remove somente os dados e
  caches privados daquele catálogo. Isso não remove arquivos, histórico nem progresso.
- **Backup.** A exportação é explícita, para arquivo e local escolhidos pelo
  usuário. Os arquivos não são criptografados e não devem ser publicados se
  contiverem dados pessoais de projetos ou notas. O backup de favoritos normais
  guarda somente os endereços principais dos sites. Não inclui credenciais,
  cookies, histórico privado ou permissões de arquivos.
- **Sincronização.** Não há conta ReiVex, sincronização própria de dados entre
  dispositivos ou assistente de IA. Serviços externos usados por sites não são
  controlados pelo ReiVex.

Referências técnicas: [CookieManager no Android](https://developer.android.com/reference/android/webkit/CookieManager)
e [API REST do GitHub](https://docs.github.com/en/rest).
