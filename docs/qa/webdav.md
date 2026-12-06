# WebDAV em Ferramentas

1. A pessoa informa a pasta HTTPS e, se necessário, usuário e senha para
   autenticação Basic. O endereço não aceita credenciais embutidas. O app
   não procura servidores ou segue redirecionamentos.
2. A listagem fica restrita à origem e à pasta informadas. O XML tem
   limite de tamanho, profundidade e quantidade de entradas e não aceita
   DTD. Links fora do caminho ou apontando a outra origem não são abertos.
3. Escolher um arquivo abre a revisão. Após escolher o destino pelo
   seletor do Android, a cópia é gravada nele. A senha existe apenas na
   sessão e não vai à fila. O tamanho é conferido se informado pelo
   servidor; cancelar ou falhar pode deixar um arquivo parcial.
4. Não há retomada, envio ao servidor ou autenticação Digest nesta fase.
   Com Android físico, verificar certificado confiável, navegação em
   pastas, senha errada, salvar em SAF, voltar durante cópia e arquivo
   indisponível. O teste unitário usa respostas controladas sem acessar
   servidores de terceiros.

## Usar fila de Downloads

A revisão permite manter a cópia direta, que não grava credenciais, ou
usar a pasta padrão e o motor de Downloads. A segunda opção só é executada
depois da escolha explícita do arquivo. Para Basic, a fila protege o cabeçalho
com o codec do Android Keystore para que a tarefa possa retomar depois de
fechar o aplicativo. Não há conta WebDAV salva nem cookies do navegador.
A origem selecionada continua HTTPS, e redirecionamentos são recusados
inclusive na retomada e nas partes paralelas. Arquivos `.m3u8` e `.mpd`
da pasta remota são tratados como arquivos, não como transmissões.

Itens repetidos dentro da mesma sessão reutilizam a tarefa; sessões
diferentes não reaproveitam credenciais nem tarefas umas das outras.
A fila retoma o arquivo quando o servidor confirma a faixa e a versão.
Caso contrário, usa as regras normais de retomada segura. Não permite
trocar a origem ou duplicar uma tarefa autenticada no editor genérico:
revise novamente o arquivo pelo WebDAV. Não adiciona upload, Digest ou
sincronização de pastas.

No Galaxy A15, testar Basic e modo anônimo em servidor autorizado,
fechar/reabrir durante transferência, pausar e retomar, `206` e `200`,
mudança de ETag, pasta padrão revogada e rejeição de redirecionamento.
Os testes locais verificam o caminho de fila e redirecionamentos no
servidor de teste; não presumem compatibilidade de todos os servidores.
