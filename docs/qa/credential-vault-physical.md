# Cofre de credenciais: verificação em dispositivo físico

O cofre está ligado ao ID do perfil normal selecionado pelo navegador. A interface não oferece seletor de perfis; a tela só é aberta pelo menu do navegador normal. A tela privada não recebe o hook. Os arquivos ficam em `noBackupFilesDir`, contêm apenas envelope AES/GCM e usam nomes HMAC do perfil/origem, sem expor a origem. O Android Keystore exige autenticação e autoriza operações por uma janela curta de 30 segundos; a interface ainda solicita o prompt antes de cada ação e limpa os dados da tela ao pausar.

## Requisitos do aparelho

- Dispositivo físico com Android 11 / API 30 ou mais recente.
- Bloqueio de tela seguro configurado.
- Biometria forte cadastrada para testar biometria; também testar PIN, padrão ou senha do dispositivo quando o sistema oferecer essa opção.
- Android Keystore que aceite chaves AES/GCM e HMAC vinculadas à autenticação do sistema.
- Testar no Android System WebView real usado pelo ReiVex. Emulador não comprova biometria, credencial, Keystore ou isolamento de perfis.

## Verificações

1. No perfil normal atual, salvar um acesso para uma origem HTTPS e confirmar que o prompt real do Android é exigido.
2. Localizar a origem sem revelar a senha; confirmar que somente a origem informada é consultada e que nenhum registro é enumerado na interface.
3. Desbloquear explicitamente a senha, confirmar o valor, ocultá-la e verificar que a tela protegida impede capturas.
4. Tentar localizar com outra origem, outra porta e HTTP; nenhum acesso deve ser apresentado.
5. Trocar para outro perfil normal, salvar/localizar um registro e confirmar que ele não aparece no perfil anterior.
6. Abrir navegação privada e confirmar que não há entrada para o cofre. Abrir Downloads/Configurações a partir da tela privada e confirmar que o atalho do cofre continua ausente.
7. Cancelar o prompt, voltar da tela, alternar app, bloquear tela e pausar a atividade. Campos e senha revelada devem ser limpos e nenhuma operação cancelada deve terminar gravando ou revelando dados.
8. Confirmar remoção na origem correta e verificar que o arquivo desapareceu; cancelar a confirmação e verificar que o arquivo continua.
9. Inspecionar arquivos no diretório privado: nenhum host, usuário ou senha em claro; IV aleatório de 96 bits e ciphertext/tag AES-GCM no envelope. Os nomes de arquivo devem ser HMAC do perfil e origem.
10. Remover um perfil normal e confirmar que o hook de limpeza remove arquivos e aliases Keystore antes de finalizar a exclusão do perfil.
11. Reiniciar o aparelho, desbloqueá-lo e verificar que cada ação no cofre ainda solicita autenticação.

Registrar modelo, versão do WebView, API e método de autenticação. Nunca registrar valores de credenciais. Essas verificações físicas ainda não foram executadas.
