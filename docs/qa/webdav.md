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
