# Verificação visual do ReiVex em emulador

O workflow **ReiVex Android UI Smoke** roda no PR para a `main` da branch
`work/reivex-plataforma`. O disparo manual (`workflow_dispatch`) também
pode ser usado quando o workflow estiver disponível na branch padrão.
Usa o runner padrão do GitHub, o emulador oficial e uma imagem Android 16
(API 36) x86_64. Não precisa de serviço pago nem segredo do GitHub.

A tarefa compila um APK **debug exclusivo do emulador** com
`-PreivexQaX86=true`. Ela confere que somente x86_64 foi empacotado e que
FFmpeg, cópia nativa e filtro do navegador estão presentes. Este APK não
é publicado e não substitui o build ou os APKs arm64 de PR e produção.

O teste instala uma cópia nova e desativa rede no aparelho virtual
(modo avião, Wi-Fi e dados desativados). Não faz login, downloads, visitas a
sites, escritas no GitHub nem usa dados de uma conta real. A navegação usa
textos e descrições da árvore de acessibilidade do Android; não usa uma
tabela de coordenadas da tela. Verifica a atividade aberta e controles
característicos de cada área antes de capturar as telas.

## Evidência de cada execução

O artefato `ReiVex-Android-UI-Smoke-…` contém a revisão do código testado,
o perfil do Android, fotos PNG e as árvores da interface para as oito
telas principais mais Ferramentas. O teste verifica o botão Voltar
durante a troca de módulos, nos dois perfis:

- **normal:** resolução e densidade padrão, fonte padrão e escalas de
  animação em 1×;
- **compacto:** 320 dp de largura (720 px a 360 dpi), fonte em 130% e
  as três escalas de animação desativadas.

O teste tenta guardar uma gravação curta da ida de Início para Projetos,
da volta ao Início e da abertura de Ferramentas. Se o encoder do emulador
não gravar, o log registra a limitação; as fotos e as demais verificações
seguem válidas. Em caso de falha, a tarefa tenta guardar também a última
tela, a árvore da interface e o log de falhas do Android.

As imagens e os vídeos precisam de revisão humana. Este teste cobre
abertura e navegação básica, não mede fluidez nem prova a ausência de
flicker, recortes, quebras com TalkBack ou incompatibilidades em aparelho
físico. Não substitui testes de fila de downloads, navegador com rede,
autenticação GitHub, formulários, uso prolongado ou validação no Galaxy
A15. Resultado aprovado só deve ser relatado quando a execução da
revisão examinada terminar e a evidência for conferida.

Para a PR da plataforma, o smoke agora roda no mesmo runner depois da
validação e do upload arm64. Reaproveita o classpath Debug com Gradle em
modo offline, evitando novos downloads de dependências. O workflow separado
continua disponível para execução manual em caso de diagnóstico.
