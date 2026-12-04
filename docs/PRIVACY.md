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
- **GitHub e atualizações.** As consultas vão às APIs do GitHub. Pesquisas públicas
  recebem somente o termo digitado no diálogo próprio; a pesquisa local não
  envia texto. Consultas públicas autorizadas pelo usuário podem manter uma cópia
  temporária e datada. Consultas autenticadas e privadas não são guardadas nesse
  cache. Autorização GitHub é opcional e depende de uma GitHub App configurada.
- **Atividades.** O usuário controla quais categorias registrar. O acompanhamento
  automático de repositórios públicos é opcional, e seus eventos não guardam
  títulos ou conteúdo remoto. Navegação privada não entra no histórico.
- **Conexões do navegador.** Páginas HTTPS não podem carregar recursos
  HTTP mistos; a Navegação Segura do WebView é habilitada quando suportada.
  Endereços HTTP abertos diretamente continuam possíveis, sem indicador de
  conexão segura. O ReiVex não ignora erros de certificado.
- **Captura de mídia.** Uma sugestão da página não autoriza uma consulta
  nativa. A consulta só começa após confirmação explícita no app, na mesma
  navegação. Consultar o tamanho é opcional no diálogo vindo do navegador.
  O encaminhamento à fila é uma confirmação separada.
- **Catálogo de vídeos.** Quando a opção de metadados online está ativa e o
  usuário abre um vídeo local, o ReiVex envia o título limpo para a busca
  pública do AniList. Consulta também o Kitsu quando o AniList não encontra
  correspondência ou quando faltam campos substantivos para complementar. Se o
  número do episódio for identificável e houver correspondência no Kitsu,
  solicita apenas a página de até 20 episódios que o inclui.
  Não envia caminho, URI, arquivo, conta, cookie ou credencial.
  As fichas ficam em memória por até 30 minutos; imagens de catálogo verificadas
  ficam no cache local do app por até 24 horas. O app identifica AniList/Kitsu
  como origem de catálogo, sem afirmar licença de reutilização das imagens.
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
