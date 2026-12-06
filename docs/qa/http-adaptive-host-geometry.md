# Partes HTTP ajustadas ao teto por servidor

Quando o ajuste automático estiver ativado e não houver uma escolha individual de conexões, o ReiVex pode planejar as faixas de um arquivo HTTP direto com o teto já configurado para o servidor final. Isso evita criar faixas menores só para ocupar vagas que o próprio aplicativo já sabe que não poderá usar em paralelo.

A regra não aumenta o número de conexões, não estima a capacidade da rede e não usa a velocidade como prova. O semáforo por host continua valendo a cada requisição, incluindo redirecionamentos. O orçamento de memória, a validação do conteúdo, os limites de velocidade, a pausa e o Retry-After permanecem intactos. A reprodução progressiva, o fluxo com limitação de velocidade e teto de uma vaga não mudam nesta etapa.

Com 32 partes configuradas, teto do host de duas e preferência de 4 MiB, uma transferência de 32 MiB tem 64 faixas de 512 KiB no planejamento antigo e oito de 4 MiB no novo, no cenário controlado sem limitação adicional. Menos requisições não é uma garantia de maior velocidade em rede real.

A regressão de 8 MiB usa requisições HTTP reais contra o servidor local, com o mesmo teto de duas requisições antes e depois. Espera 16 faixas no plano anterior e duas no novo, com o mesmo SHA-256 e validador por faixa.
