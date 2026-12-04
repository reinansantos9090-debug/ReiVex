# Configurações do ReiVex

A tela principal reúne seis categorias, na ordem: Geral e Aparência, Downloads e Torrents, Navegador, Ferramentas e Rede, Armazenamento e Backup, Sobre o Aplicativo. Na entrada, cada categoria tem um ícone branco em base neutra arredondada, título e uma prévia do conteúdo, sem cartões ou setas. A lupa no cabeçalho abre a mesma busca. As páginas internas usam linhas planas, ícones de 24 dp, a tipografia compacta de referência, cabeçalhos de seção e interruptores ligados em azul, e o fundo preto AMOLED do tema escuro. Os modos Claro e Sistema continuam disponíveis e não são alterados automaticamente. O padrão de agrupar opções e abrir uma página por categoria foi comparado com a [organização do CloudStream](https://github.com/recloudstream/cloudstream/blob/master/app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsGeneral.kt), sem copiar código.

- A busca e os menus compartilham a mesma lista. Visualização de sites e Backup de favoritos têm dois atalhos intencionais, mas um único destino cada.
- As ferramentas mantêm suas implementações e os ajustes atuais. Voltar de uma ferramenta retorna à categoria das Configurações que a abriu. A lista conserva a posição ao voltar.
- Idioma mostra o português do Brasil disponível nesta versão. A identificação de séries e episódios continua automática quando os metadados permitem.
- O espaço em pastas externas mede só as áreas privativas do app, sem solicitar acesso extra nem ler a pasta do usuário. Quando não pode medir, mostra “Indisponível”. Limpar itens locais remove apenas ícones de sites sob confirmação; favoritos, cookies e downloads não são apagados.

## Validação no Android

1. Abra **Configurações na última aba** e compare as seis categorias com o mapa. Confirme proporções e alinhamento também com letras grandes e em paisagem, sem texto cortado.
2. Busque “lote TXT”, “criptografia portas”, “backup de favoritos” e “preto AMOLED”. Confira que abre a função correta e que o mesmo destino não aparece duas vezes.
3. De **Ferramentas e Rede**, abra cada ferramenta, volte e confirme que regressa à categoria. Em **Entre dispositivos**, abra **Conectar a outro ReiVex**, volte duas vezes e então volte ao início de Configurações.
4. Confira que os dois atalhos de Visualização de sites alteram os mesmos valores; faça o mesmo com Backup de favoritos, sem precisar exportar. Verifique Notificações, Perfis e Configurações de torrent enquanto abrem outras telas.
5. Abra a medição de armazenamento, confira os rótulos e teste cancelar a limpeza. Confira que preferências de itens como downloads simultâneos e atalho rápido permanecem após fechar o app.

## Barra principal e fila

- Confira a ordem **Downloads → Navegador → Ferramentas → Arquivos → Configurações**.
- Abra **Downloads → Fila** e confira velocidade total, filtros, ações individuais e em lote. Volte à lista de downloads e confira o histórico, busca e filtros. Use o atalho de fila na tela Inicial para abrir a mesma área.
- Abra uma URL compartilhada com o ReiVex após visitar a fila. O editor de novo download deve aparecer como antes, na área Downloads, sem confirmação extra.
- Use **Ferramentas** para Agendados, Importar links, Integridade, Checar link, Atividades e Entre dispositivos. A última aba abre Configurações diretamente.
