# Ponte com o WhatsApp do Windows

Lê e responde o aviso do WhatsApp oficial instalado. `montar.ps1` monta; `python teste/teste_ponte.py <caso>` testa com avisos de mentira.
O contrato das mensagens está no começo de `Ponte.cs`. A ponte exige exatamente um nome de aplicativo.
Nunca testar com o nome `WhatsApp` sem o ok do Gabriel.

## O que o robô precisa respeitar

| A ponte diz | O robô entende |
|---|---|
| `apareceu` | só agora a mensagem vai para o motor; antes disso, outra pessoa não espera por ela |
| `enviado` | `Sent` |
| `nao_enviado` | `Unavailable` com `allowOutboxRetry = false`: nada saiu. Aviso vencido, fora da tela ou cancelado vai com o motivo "Notificação indisponível" (não conta como falha). Se era confirmação, avisar o dono |
| `incerto` | o adaptador LANÇA exceção (a fila fica `UNCERTAIN`). Devolver `Failed` faz o robô repetir a lista |
| `sumiu` | alguém leu ou respondeu: cancelar a resposta pendente |
| `erro` com id | este pedido não fez nada; um anterior do mesmo id ainda pode terminar |
| `ilegivel` | avisar o dono, uma vez por aviso (`win` + `quando`). Aviso com três textos ou mais cai aqui |
| `sem_permissao` | a ponte encerra com código 3 (no início ou no meio): guiar o dono |

A ligação está em `computador/src/main/kotlin/ligacao`. Para rodar: `ligacao.PrincipalKt --dados <pasta> --app <nome> [--ligar] --ponte <ponte.exe>`.

- Identidade da mensagem: `win` + `quando`. O `id` recomeça a cada execução.
- Um aviso por lote, e recusar um segundo envio do mesmo id. Não esperar a ponte dentro de `deliverIfCurrent` (segura o banco).
- Quem entrega o pedido só o põe numa fila em memória: escrever direto na ponte travada prenderia o banco.
- O envio segura a trava geral do robô: enquanto um cliente espera a prova, os outros avisos vencem.
- Dono pausou, bloqueou ou cancelou o horário com o pedido na ponte: mandar `cancelar` e esperar o resultado.
- Número escrito antes do aperto (`apertou`) da última resposta, ou atrás de texto sem resposta, não escolhe lista; se
  nada mais sair para a pessoa, o dono é avisado. Número até 1 s depois do aperto, e "sim" até a prova do envio, fazem
  o motor perguntar de novo em vez de marcar (no resumo incerto o número não entra e o dono é avisado). No resumo, só o
  "1" cedo traz o resumo inteiro; os outros números vão ao motor como "?" e ele pede de novo Confirmar ou Corrigir.
- Resposta comum que não saiu (`nao_enviado`, `erro`, programa morto no meio) vira aviso ao dono, a não ser que outra
  saia para a pessoa. Cancelada pelo próprio dono (pausa, bloqueio) não avisa. `incerto` avisa que pode não ter chegado.
- No limite de respostas da conversa o robô para de respondê-la e avisa o dono uma vez.
- Mensagem aberta quando a ponte cai, ou que chegou com o programa fechado, vira aviso ao dono, uma vez só. As que se
  juntam (abertura do programa) viram um aviso com a contagem.
- Confirmação de horário que o motor gravou e não entregou é cancelada e vira aviso ao dono na hora, também com a conversa
  bloqueada (aí fica parada, sem cancelar) ou o robô pausado. Só não avisa a que foi cancelada junto com o horário.
- Uma cópia só do programa e uma abertura só do banco.
- Ponte caiu com resposta pendente: `incerto`. Esperar o resultado por pelo menos 90 s.
- Fechar todo id com `resp` ou `ignorar`. `antiga` com mais de 5 s (`quando`): não processar.
- O aviso fica uns 6 s na tela e só um por vez: o robô não começa a responder depois de 5 s. A espera de 2,5 a 6 s do celular não serve aqui.
- Texto de cliente só no banco normal do robô.

## Aviso trocado, contato de teste e grupo

- O WhatsApp tira o aviso antigo quando chega um novo da mesma pessoa. Com um mais novo, o texto antigo segue no lote e só
  não serve para responder; sem nenhum em 6 s, o dono assumiu a conversa (e um "1" depois não confirma o resumo de antes,
  se o que sumiu era outra coisa). Mensagem não lida que some até 5 s de uma resposta nossa vira aviso ao dono.
- `nao_enviado` porque o aviso foi trocado: uma tentativa no mais novo. Depois de `incerto`, nunca.
- No WhatsApp o robô de linha de comando exige `--permitir-whatsapp-real` e `--contato-de-teste "<nome exato>"`; o resto é ignorado.
- No programa de janela quem decide é a montagem (`-PformaBarber`): sem nada, o robô não liga; `teste`, um contato só,
  escrito na tela; `venda`, todos, com a ponte montada por `montar.ps1 -Forma venda`.
- Texto que começa com `autor` + U+200E + dois pontos é grupo: ignorado.

## Mais novo, mensagem largada e tempo da prova

- "Mais novo" é o número que o Windows dá ao aviso (`win`), nunca a ordem em que a ponte leu. Sem número, com número
  repetido ou com número e hora discordando (o Windows recomeçou a contar), a dúvida conta como mais novo: a ponte responde
  `incerto` na saída tardia e o robô repete o resumo em vez de marcar.
- Toda mensagem largada sem o motor ler (passou da hora, não apareceu, velha, ponte caída, programa fechado, erro, número
  cedo demais, aviso ilegível) faz o "1" seguinte só repetir o resumo, menos quando o texto largado é "1" ou "sim". Quando
  não se sabe o texto ou de quem é, vale para os resumos à espera. Resumo que ficou sem prova passa a "falhou" para isso.
- Depois de resumo sem prova, "1" não marca: o robô repete o resumo. Se o envio nunca tiver prova, o "1" nunca marca.
- Mensagem escrita antes do "1" que mexeu na agenda e lida só depois: o horário fica, e o dono é avisado uma vez. Só vale
  com o programa aberto desde o "1".
- Não coberto: mensagem que chega e é apagada com o programa fechado.
- Mantido como está: há caso em que a confirmação de um horário não vai para o aviso mais novo. O horário fica marcado e o
  dono é avisado de que ela não saiu.
- `provas.txt`, na pasta de dados: uma linha por resposta, milissegundos do aperto até a prova (`-` sem aperto) e o
  resultado. Sem nome nem texto. Uma linha `longo N` avisa que a resposta seguinte tem N letras, mais que 768.

## Quebras de linha

O campo do aviso troca LF por CR e o celular não quebra linha em CR (nem nos outros caracteres de quebra). A ponte põe no
lugar de cada quebra 40 espaços largos (U+3000): o que vem depois começa embaixo. Linha em branco leva um espaço duro
sozinho, e nada vai depois da última linha. Passando de 768 letras, 32 espaços por quebra; passando mesmo assim, o texto
sai inteiro e a ponte avisa (`longo`): o WhatsApp pode esconder o fim em "Ler mais". Depende da largura da tela do
cliente, então só o ensaio no celular decide.

## Falta antes de cliente real

WhatsApp de verdade (várias mensagens da mesma pessoa, grupo, foto, áudio, ligação); tela bloqueada; conversa aberta;
opção do Windows que tira avisos da Central; dois contatos com o mesmo nome; dono respondendo junto; celular e PC ligados
juntos; Não perturbe; identidade própria no lugar da do PowerShell (`QUEM_AVISA`).

## Windows 10

No aviso da tela o título se chama `Title` no 11 e `TitleText` no 10 (medição de terceiro, build 19045); a ponte lê os dois.
Os nomes do campo e do botão de responder (`Edit`, `BuddyButton`) nunca foram medidos num 10. `--testar-avisos` só prova a
LEITURA: no 10, só uma conversa de teste prova a resposta. `instalador-windows/provar-windows10.ps1` (GitHub, ramo
`computador-testes-windows10*`) mostra os nomes que o Windows Server 2022, parente do 10, usa.
