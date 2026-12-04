# Entre dispositivos: autenticação e conexão criptografada

A transferência usa HTTPS na rede Wi‑Fi local. Não há servidor, conta ou túnel externo. Criptografar sem confirmar a identidade do outro aparelho não basta: compare a impressão SHA-256 com a tela do aparelho que iniciou a sessão. Não use uma impressão ou link de pareamento fornecido por um terceiro.

## Android com ReiVex nos dois aparelhos

1. No aparelho anfitrião, use **Ferramentas → Entre dispositivos**, selecione a rede e inicie a sessão. Mantenha a tela aberta.
2. No outro, use **Conectar a outro ReiVex** e leia o QR ou cole o link mostrado. Também é possível digitar o endereço HTTPS, a impressão SHA-256 e o código.
3. Compare a impressão exibida com a do anfitrião. Só então confirme. O ReiVex confere o certificado, a validade e o endereço antes de enviar o código ou qualquer dado. Não usa uma página HTTP para obter identidade.
4. Selecione apenas os arquivos/textos que pretende enviar. Os arquivos recebidos no cliente Android ficam em **Entre dispositivos → Recebidos**, de onde podem ser exportados.

O QR e o preenchimento do formulário não abrem a sessão automaticamente. O cliente Android verifica o certificado apresentado no TLS contra o hash obtido fora da conexão. Ele não altera os certificados globalmente confiáveis no Android e não aceita redirecionamentos para outro endereço.

## Computador

Um navegador só deve abrir o endereço quando consegue validar o certificado normalmente. **Não ignore o aviso de certificado.** Para computadores em que ele não é confiável, o script deste repositório é um cliente opcional, usando apenas Python 3.10+ e sua biblioteca padrão:

1. Confira a impressão SHA-256 diretamente na tela do telefone. Não copie uma impressão exibida por um site ou por um aviso de navegador.
2. Execute no computador, substituindo endereço, porta e impressão pelos dados do anfitrião:

```sh
python3 scripts/reivex_nearby.py 192.168.1.28 51703 --impressao IMPRESSAO_SHA256
```

O primeiro contato só obtém o certificado público, sem enviar o código nem dados. Somente se a impressão for idêntica, o cliente estabelece uma nova conexão HTTPS com validação completa de certificado, validade e IP. Se já tiver o PEM, pode acrescentar `--certificado reivex.pem` e evitar a primeira consulta. O código é solicitado no terminal, não é salvo no histórico do shell. A conexão continua inteiramente local.

## Verificação

- Experimente o pareamento num Wi‑Fi privado entre dois aparelhos reais e entre Android e computador. Teste arquivo pequeno/grande, pasta ZIP, texto e link. Compare hashes dos arquivos recebidos.
- Compare uma impressão diferente, um certificado vencido ou um IP que não conste do certificado. O cliente deve falhar antes de enviar o código ou o conteúdo.
- Teste a expiração, o desligamento da sessão pelo telefone, a troca de rede e a revogação de um dispositivo sem derrubar os outros.
- O teste `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s scripts -p 'test_reivex_nearby.py' -v` usa TLS real em loopback com certificados de teste efêmeros. Não substitui dois aparelhos físicos nem testa o navegador do computador.
