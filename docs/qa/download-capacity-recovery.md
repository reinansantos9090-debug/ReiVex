# Espera por espaço livre no HTTP direto

Uma transferência HTTP direta que encontra espaço insuficiente em um volume local identificado entra em espera. O ReiVex verifica o espaço antes de abrir outra conexão e só libera o item após medir capacidade suficiente. Se a medição falhar ou continuar abaixo do necessário, a próxima verificação pode ocorrer a partir de 60 segundos, conforme o agendamento do Android.

A espera está vinculada ao destino e à geração do download. Não apaga arquivos nem consome tentativas de rede enquanto a capacidade não foi confirmada. Um prefixo serial escrito pode ser preservado quando sincronizado com sucesso. A retomada ainda depende da confirmação normal da identidade do arquivo. Filas pausadas, horários e limites do servidor continuam valendo. Pastas SAF, transmissões HLS/DASH e Metalink mantêm as políticas existentes; um erro de escrita não é convertido em medição de espaço.

Para validar no aparelho, encha um volume conhecido com um arquivo de teste próprio após iniciar o HTTP, confirme a espera, libere espaço e confirme bytes, integridade e respeito a pausa manual e horário. Faça a verificação separada de pasta SAF e não espere o mesmo diagnóstico nesses destinos.
