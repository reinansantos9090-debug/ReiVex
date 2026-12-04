# Configurações do ReiVex

A tela principal reúne seis categorias, na ordem: Geral e Aparência, Downloads e Torrents, Navegador, Ferramentas e Rede, Armazenamento e Backup, Sobre o Aplicativo. Na entrada, cada categoria tem um ícone branco em base neutra arredondada, título e uma prévia do conteúdo, sem cartões ou setas. A lupa no cabeçalho abre a mesma busca. As páginas internas usam linhas planas, ícones de 24 dp, a tipografia compacta de referência, cabeçalhos de seção e interruptores ligados em azul, e o fundo preto AMOLED do tema escuro. Os modos Claro e Sistema continuam disponíveis e não são alterados automaticamente. O padrão de agrupar opções e abrir uma página por categoria foi comparado com a [organização do CloudStream](https://github.com/recloudstream/cloudstream/blob/master/app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsGeneral.kt), sem copiar código.

- A busca e os menus compartilham a mesma lista. Visualização de sites fica em Navegador e Backup de favoritos em Armazenamento e Backup, sem entradas repetidas.
- As ferramentas mantêm suas implementações e os ajustes atuais. Voltar de uma ferramenta retorna à categoria das Configurações que a abriu. A lista conserva a posição ao voltar.
- Idioma mostra o português do Brasil disponível nesta versão. A identificação de séries e episódios continua automática quando os metadados permitem.
- O espaço em pastas externas mede só as áreas privativas do app, sem solicitar acesso extra nem ler a pasta do usuário. Quando não pode medir, mostra “Indisponível”. Limpar itens locais remove apenas ícones de sites sob confirmação; favoritos, cookies e downloads não são apagados.

## Validação no Android

1. Abra **Configurações na última aba** e compare as seis categorias com o mapa. Confirme proporções e alinhamento também com letras grandes e em paisagem, sem texto cortado.
2. Busque “lote TXT”, “criptografia portas”, “backup de favoritos” e “preto AMOLED”. Confira que abre a função correta e que o mesmo destino não aparece duas vezes.
3. De **Ferramentas e Rede**, abra cada ferramenta, volte e confirme que regressa à categoria. Em **Entre dispositivos**, abra **Conectar a outro ReiVex**, volte duas vezes e então volte ao início de Configurações.
4. Compare os destinos de Visualização de sites e Backup de favoritos pela busca e pelos menus. Verifique Notificações, Perfis e Configurações de torrent enquanto abrem outras telas.
5. Abra a medição de armazenamento, confira os rótulos e teste cancelar a limpeza. Confira que preferências de itens como downloads simultâneos e atalho rápido permanecem após fechar o app.

## Barra principal e fila

- Confira a ordem **Downloads → Navegador → Ferramentas → Arquivos → Configurações**.
- Abra **Downloads → Fila** e confira velocidade total, filtros, ações individuais e em lote. Volte à lista de downloads e confira o histórico, busca e filtros. Use o atalho de fila na tela Inicial para abrir a mesma área.
- Abra uma URL compartilhada com o ReiVex após visitar a fila. O editor de novo download deve aparecer como antes, na área Downloads, sem confirmação extra.
- Em Exibição de downloads, ative e desative o atalho do Navegador e a inversão de ordem. Adicionar deve ficar acessível nas quatro combinações. Alterne os filtros e as contagens em Avançado e volte a Downloads; a lista deve refletir os valores novos sem reiniciar o app.
- Em tema Claro manual, abra e feche o Navegador via Downloads e alterne rapidamente entre Fila, Ferramentas e Configurações. Compare também AMOLED, Sistema e animações reduzidas. A tela inicial controlada pelo Android pode usar o tema dos recursos antes de ler a preferência manual; verifique esse caso separadamente da navegação dentro do app.
- Use **Ferramentas** para Agendados, Importar links, Integridade, Checar link, Atividades e Entre dispositivos. A última aba abre Configurações diretamente.
