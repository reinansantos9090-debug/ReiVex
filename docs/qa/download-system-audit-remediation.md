# Auditoria do sistema de downloads: correções e validações

Base: `main` no commit `cc602112fd8bb0c2a0f96a8b069ddc028d9d78da`.

Esta PR corrige problemas reproduzíveis no código e acrescenta regressões automatizadas. Ela não afirma que todos os servidores externos possam fornecer nome, MIME, tamanho ou suporte a retomada.

## Correções incluídas

- O fallback de inspeção HLS recebe obrigatoriamente o mesmo `DownloadCookieProvider` e o mesmo indicador de perfil autenticado da inspeção principal. Isso evita que a consulta alternativa perca a sessão ao tentar identificar uma playlist VOD.
- A validação de tamanho HTTP para respostas `206 Partial Content` confere se `Content-Length`, quando presente, corresponde ao intervalo descrito em `Content-Range`. Uma resposta contraditória deixa de ser anunciada como tamanho exato.
- Nomes curtos como `v` (e variantes numéricas como `v1`) e rótulos de navegação como `Player`, `Watch` e `Embed` são reconhecidos como genéricos. Metadados confiáveis podem fornecer uma extensão para o nome curto ou um título de página realmente útil pode identificar o episódio; a escolha explícita do usuário continua protegida.
- A janela Novo download só apresenta o espaço livre consultado no armazenamento padrão quando o destino efetivo também é o padrão. Não apresenta esse valor como se fosse a capacidade de uma pasta SAF, cartão SD ou outro volume.
- As suítes JavaScript de captura do navegador e JVM passam a executar também nos builds da `main` e em execuções manuais do workflow, em vez de ficarem restritas a eventos de Pull Request.

## Limitações que permanecem intencionais

- Se o servidor não fornecer `Content-Length`, um `Content-Range` válido, metadados de tamanho equivalentes ou uma fonte que permita estimativa, o tamanho antecipado continuará desconhecido.
- Tamanho calculado por bitrate, amostragem HLS ou metadados incompletos continua sendo estimativa. Não é usado como limite definitivo de transferência.
- Um nome definitivo não pode ser deduzido com segurança de um identificador opaco sem evidência adicional. O ReiVex deve preservar a extensão e o conteúdo reais, não inventar MP4 para tornar a interface mais bonita.
- URLs temporárias, cookies expirados, DRM, transmissões ao vivo, servidores que bloqueiam Range e provedores SAF sem leitura aleatória podem continuar impedindo uma consulta ou transferência específica.
- A compatibilidade física com MediaStore, cartão SD e provedores SAF exige testes nos aparelhos e provedores correspondentes; testes JVM não comprovam esse comportamento.

## Casos de regressão desta PR

- Resposta HTTP 206 com Content-Length incompatível com o intervalo: não classificar como tamanho exato.
- Resposta HTTP 206 sem Content-Length, mas com Content-Range válido: aceitar o total declarado.
- Playlist HLS VOD que cai no caminho de fallback: manter o cookie fornecido em todas as consultas da mesma tentativa.
- Nome genérico `v`: permitir que metadados confiáveis sugiram um nome melhor, sem substituir uma escolha explícita.
- Destino SAF: não mostrar o espaço livre medido em outro volume.

## Validação necessária

O CI executa os testes JavaScript da captura do navegador, a suíte JVM completa e a compilação/verificação do APK. Ainda são necessários testes manuais em Android real para sessões WebView, links temporários de provedores externos, cartões SD, provedores SAF variados, encerramento do processo e reprodução dos formatos finais.
