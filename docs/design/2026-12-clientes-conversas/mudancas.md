# Clientes + Conversas + Contatos do celular — desenho para aprovar (versão 3, 20/12/2026)

Pedido do dono (voz, 20/12):
- bloquear e devolver ao robô direto na tela **Clientes**;
- tirar "Conversas" de dentro da Instalação;
- ligar e desligar o robô também em Clientes;
- **trazer clientes dos contatos do celular**, podendo deixar bloqueado quem ele quiser antes de a pessoa
  escrever.

O acabamento pedido: premium, minimalista, fácil de usar, e cada detalhe bem feito.

A versão 3 corrige a segunda rodada do crítico independente (seção "O que mudou na v3"). A estrutura das
versões anteriores ficou.

**Padrão visual:** o mesmo de `../2026-12-redesenho` e das cores do app (`BarberTheme.kt`):
- fundo `#F7F5F1`, cartão branco com borda `#E9E4DC`, cobre `#B4532A`;
- âmbar da espera `#FFF4E5` / `#E8A23A` / `#A35F00`, vermelho `#B3261E` / `#F9DEDC`, verde `#2E8B57` /
  `#1E6B47`;
- fonte Roboto, tela 360x800 dp exportada em 2x.

**Nenhuma cor nova:** toda cor existe no tema do app ou no desenho de 12/2026.

## Elenco fixo, igual em todas as telas

Nomes inventados. Hora "agora" = 09:10.

| Pessoa | Situação | Onde aparece |
|---|---|---|
| André Souza | cliente, o robô responde normalmente | 01, 04b, 04e, 09 |
| Bruno Lima | Com você: você respondeu às 08:58, **volta 09:58**. Tem horários no histórico | 01, 04, 05, 03d, 04i |
| Felipe Ramos | **Pediu o barbeiro** às 09:06, **volta 10:06** | 02, 02b, 04f |
| Gustavo Reis | **Cadastrado pelo robô**, sem telefone, nunca teve horário. Na importação ganha o telefone | 04g, 04h, 09, 10, 10b |
| Lucas Andrade | **O robô não entendeu** às 08:51, volta 09:51 (fica abaixo, ao rolar Com você) | 02 |
| Marcos Silva | **2 conversas neste cliente** → "Resolva em Corrigir" (não volta sozinho) | 02, 06a, 06b |
| Renato Dias | você corrigiu a conversa dele → **"Só volta quando você devolver"** | 02 |
| Rodrigo Alves | bloqueado | 03, 03c, 04d |
| +55 34 99877-1203 | escreveu às 09:05, não é cliente | 01, 06 |
| **Thiago** | escreveu às **08:40**, você respondeu, **Com você, volta 09:40**, não é cliente | 02, 06c |
| +55 34 99102-7744 | escreveu ontem, não é cliente (está em "Ver todos") | — |
| +55 34 98811-0022 | bloqueado sem cadastro | 03 |

Contagens:
- 48 cadastrados.
- Com você **6**: Felipe, Marcos, Renato, Thiago, Lucas e Bruno.
- Bloqueados 3.
- O robô atende 5 agora.
- Escreveram e não são clientes: **3**. Em 01 e 01b aparece o mesmo: 1 pessoa e "Ver todos que escreveram (3)".
- Depois de bloquear o Bruno (03d), as contagens ficam **Com você 5 · Bloqueados 4**.

## As telas (44)

| Arquivo | O que mostra |
|---|---|
| `01-clientes.png` | Clientes (Todos). No topo, o robô geral "Robô ligado · atendendo 5 agora" com a chave. Depois a busca, os filtros **Todos / Com você 6 / Bloqueados 3** e "Trazer dos contatos". Vem 1 pessoa que escreveu e não é cliente, mais "Ver todos que escreveram (3)", e os clientes. A lista termina antes do botão "Novo cliente" |
| `01b-clientes-robo-desligado.png` | Robô **desligado** para todos, com as mesmas pessoas de 01 |
| `01c-clientes-robo-falta-passo.png` | Falta um passo: o motivo + **Resolver** + o link **Desligar o robô** |
| `01d-clientes-robo-conferindo.png` | "Conferindo…" (chave apagada) |
| `01e-clientes-vazio.png` | Nenhum cliente ainda. Os filtros **ficam**, porque há 2 bloqueados. Botão principal **Trazer dos contatos**, e "Cadastrar à mão" |
| `02-clientes-com-voce.png` | Com você, **cada linha com o próprio estado**: Felipe "Volta sozinho às 10:06", Marcos "Resolva em Corrigir", Renato "Só volta quando você devolver", Thiago "Volta sozinho às 09:40". Lucas e Bruno vêm ao rolar |
| `02b-clientes-esperando-barbeiro.png` | O cartão âmbar "Esperando o barbeiro" de hoje (igual) |
| `02c-com-voce-vazio.png` | "Ninguém esperando você" |
| `02d-erro-ao-carregar.png` | Erro de leitura, **sem números nos filtros**: "Nada foi apagado." + "Tentar de novo" |
| `03-clientes-bloqueados.png` | Bloqueados, sem ícone na segunda linha (o ícone ali teria outro significado). Embaixo, **"Bloquear dos contatos"** |
| `03b-bloqueados-vazio.png` | Ninguém bloqueado + botão **"Bloquear dos contatos"** |
| `03c-busca-em-todos.png` | Busca "Ro": o bloqueado aparece em Todos com o selo Bloqueado |
| `03d-aviso-depois-de-bloquear.png` | "Bruno Lima bloqueado." + **Desfazer**. Contagens **já atualizadas** (Com você 5, Bloqueados 4) |
| `04-detalhe-com-voce.png` | Bruno: "Ele volta sozinho às 09:58". Botões Devolver ao robô (principal) e Bloquear |
| `04b-detalhe-robo-responde.png` | André: só Bloquear |
| `04c-detalhe-ainda-nao-escreveu.png` | Cliente trazido dos contatos que ainda não escreveu. Mostra "Nome no app" e "Nome no WhatsApp" lado a lado |
| `04d-detalhe-bloqueado.png` | Rodrigo: Desbloquear |
| `04e-detalhe-robo-desligado.png` | "Robô desligado para todos — Ligue no topo de Clientes" |
| `04f-detalhe-pediu-barbeiro.png` | Felipe: "Se ninguém responder, ele volta sozinho às 10:06" |
| `04g-editar-remover-cliente.png` | Editar o **Gustavo Reis** (sem telefone, nunca teve horário). "Remover cliente" em vermelho, com o aviso "Só dá para remover quem nunca teve horário." |
| `04h-confirmar-remover.png` | **"Remover Gustavo Reis?"**: "Ele sai de Clientes. Se escrever de novo, volta a aparecer como “não é cliente” e o robô pergunta o nome." Botões: Cancelar / Remover |
| `04i-remover-recusado.png` | Editar o Bruno, que tem horários: a faixa de recusa **"Tem horários no histórico. Não dá para remover."** |
| `05-confirmar-bloquear.png` | Confirmação antes de bloquear (o texto de hoje) |
| `05b-confirmar-desligar-robo.png` | "Desligar o robô para todos?" |
| `06-detalhe-nao-cadastrado.png` | Quem escreveu e não é cliente: "É um cliente que já tenho" e Bloquear |
| `06a-detalhe-duas-conversas.png` | **Detalhe do Marcos** com as duas linhas "Aparece como “Marcos”" e "Aparece como “Marcos Silva”", **cada uma com o seu Corrigir** |
| `06b-corrigir-conversa.png` | Corrigir conversa (na mesma folha): É outro cliente / Separar de Marcos Silva |
| `06c-detalhe-com-voce-nao-cliente.png` | Thiago: "Escreveu às 08:40", o robô volta sozinho às 09:40 |
| `07-importar-explicacao.png` | Explicação antes da permissão, no caminho de trazer clientes |
| `07b-importar-explicacao-bloquear.png` | A mesma explicação, no caminho de **bloquear** |
| `08-permissao-negada.png` | Negou uma vez: **Tentar de novo** |
| `08b-permissao-negada-de-vez.png` | Negou de vez: o caminho numerado, e a lista abre sozinha quando ele volta |
| `09-importar-lista.png` | Contatos do celular. Filtros **Todos 212 / Já conversaram 14 / Escolhidos 4**: com o rótulo curto, a ponta do terceiro aparece. Cada linha tem o seletor **Cliente \| Bloquear**. Gustavo aparece como "Já é cliente (pelo WhatsApp)". No Rafael ("2 com este nome") o **Bloquear fica desligado** |
| `09b-importar-busca-vazia.png` | Busca sem resultado. "Salvar escolhas" **continua ligado**, porque os 4 escolhidos continuam valendo |
| `09c-marcar-os-da-busca.png` | "Marcar os 14 como cliente?" |
| `09d-importar-carregando.png` | Lendo os contatos |
| `09e-sair-sem-salvar.png` | "Sair sem salvar?" com **"Continuar escolhendo"** e "Sair sem salvar" |
| `09f-nome-repetido.png` | Os 2 Rafael com o **Bloquear desligado**. A dica diz "Mude um dos nomes nos contatos para escolher Bloquear", e Cliente continua liberado |
| `09g-qual-numero.png` | **"Qual número é o do WhatsApp?"** para Paulo Freitas: celular ou trabalho, e "Usar este número" |
| `10-importar-resultado.png` | "2 clientes novos, 1 telefone completado e 2 bloqueados". O telefone completado é do **Gustavo Reis** ("Telefone completado no cliente") |
| `10b-desfazer-confirmar.png` | "Desfazer a importação?". Diz quem sai, quem é desbloqueado e quem fica (o Gustavo fica, e só perde o telefone trazido) |
| `11-instalacao-sem-conversas.png` | Instalação sem a linha "Conversas". O aviso tocável "Abrir Clientes" virou um **cartão branco comum** (sem o rosa de alerta) |
| `12-teste-filtros-2-digitos-fonte-grande.png` | Filtros com 12/25, fonte 1,3x, robô e linhas. O ponto verde fica **alinhado com a 1ª linha** do texto |
| `12b-teste-fonte-2x.png` | Amostra com a **fonte em 2x**: robô em 3 linhas, filtros rolando de lado, e a data descendo para uma linha própria |

## Função hoje → onde fica agora

Hoje a seção **Instalação › Conversas** (`OperationalConversationsPanel.kt`) tem as funções abaixo.
**Nenhuma ficou sem lugar.**

| # | Função hoje | Onde fica agora | Tela |
|---|---|---|---|
| 1 | Interruptor geral do robô | Robô geral no topo de Clientes ("Ligado/Desligado"). É a mesma chave do checklist da Instalação | 01, 01b |
| 2 | Frases de estado do robô (`robotHeaderStatus`) | Mesmo lugar e mesmo texto; "Conferindo…" com tela própria | 01–01d |
| 3 | "Ligar o robô" quando falta algo | **Resolver** | 01c |
| 4 | "Pausar robô agora" | Link **Desligar o robô** | 01c |
| 5 | Pausar o robô geral (sem confirmação hoje) | Chave do topo, **agora com confirmação** | 05b |
| 6 | Ajuda de notificações | Passo a passo e Instalação; "Resolver" leva até lá | 01c, 11 |
| 7 | Aviso "o robô responde todo mundo, bloqueie quem não é cliente" | Quem escreveu e não é cliente aparece no topo de Todos, com Bloquear no detalhe | 01, 06 |
| 8 | Resumo "Robô atendendo / Você assumiu / Precisa de você" | "atendendo 5 agora" no robô geral; os outros dois viram **Com você N** | 01, 02 |
| 9 | Estado de cada conversa | Selo pequeno só quando foge do normal. Em Com você, a 3ª linha diz até quando | 01, 02, 03 |
| 10 | Bloquear | Detalhe, quem não é cliente, contatos do celular | 04, 06, 09 |
| 11 | Confirmação de bloquear | Mesma, com o mesmo texto | 05 |
| 12 | Devolver ao robô | Botão principal do detalhe de quem está Com você | 04, 04f, 06c |
| 13 | Bloqueados + Desbloquear | Filtro Bloqueados + detalhe | 03, 04d |
| 14 | Quem escreveu e não é cliente | Topo de Todos (1 + "Ver todos que escreveram (N)") | 01, 06 |
| 15 | ⋮ "Trocar cliente" | Corrigir › É outro cliente; "É um cliente que já tenho" | 06b, 06 |
| 16 | ⋮ "Separar do cliente" | Corrigir › Separar, com a confirmação de hoje | 06b |
| 17 | Aviso "duas conversas no mesmo cliente" | Selo + "Resolva em Corrigir" em Com você. No detalhe, as 2 linhas, cada uma com Corrigir | 02, 06a |
| 18 | "Última mensagem há X" | Hora à direita da linha | 01, 02 |
| 19 | Lista vazia | Tela vazia de cada filtro | 01e, 02c, 03b |
| 20 | Erro de leitura | Mesmo texto, sem números nos filtros | 02d |
| 21 | Mensagens de retorno | Faixa de aviso com Desfazer | 03d |
| 22 | Linha "Conversas" da Instalação | Sai. No lugar, o cartão "Conversas agora ficam em Clientes · Abrir Clientes" | 11 |
| 23 | Cartão "Esperando o barbeiro" | Igual | 02b |
| 24 | Estado do robô na tela Hoje | **Não muda** | — |
| 25 | Checklist, Mensagens e Testar da Instalação | **Ficam**. O subtítulo da chave passa a ser "Responde quem escrever" | 11 |

**Motivos que o 01c mostra** (os textos de hoje, de `robotHeaderStatus`, um por vez): "Termine o passo a
passo “Ligar o robô”.", "Falta liberar as notificações no passo a passo.", "Falta aceitar o termo…",
"Falta ativar este aparelho na Instalação.", "Instale o WhatsApp Business…", "Serviço de notificações
desconectado.", aviso de Android sem suporte.

## As decisões (já tomadas)

1. **Sem "Marcar todos".** No lugar, o filtro **"Já conversaram"** + "Marcar os N", com confirmação (09c).
2. **Remover cliente** — regra da v3, abaixo.
3. **"Robô atendendo"** virou o texto do robô geral.

## Regras para quem for construir

**Remover cliente (04g, 04h, 04i)**
- Só remove o cliente que **não tem nenhum horário**, nem passado nem futuro. Tipicamente é um contato
  importado por engano, ou alguém que o robô cadastrou e nunca marcou.
- Motivo: `appointments.clientId` é obrigatório e não tem trava (`AppDatabase.kt:16-19`). O próprio app já
  precisou recriar "Cliente importado" para horários que ficaram sem dono (`AppDatabase.kt:377`).
- Se tem horário **no passado**, aparece a faixa: "Tem horários no histórico. Não dá para remover." (04i).
- Se tem horário **futuro**, aparece a faixa: "Tem horário dia 22, cancele antes." (a mesma faixa, com
  esse texto).
- Antes de remover, o app pede confirmação: "Remover Gustavo Reis?" (04h).
- Ao remover, a conversa do WhatsApp dele vira **"não é cliente"**. Se ele escrever, o robô pergunta o
  nome de novo, como faz com qualquer pessoa nova.

**Com você: o estado de cada linha (02)**
- Volta sozinho, a pausa de 1 hora (`PAUSE_AUTO_RESUME_MS`): **"Volta sozinho às HH:MM"**. Vale para
  quem você respondeu, para o anti-laço ("O robô não entendeu") e para "Pediu o barbeiro" quando ninguém
  respondeu.
- Não expira (`pausedAt = 0`: você ligou ou corrigiu a conversa, ou o pedido de barbeiro sem resposta
  bateu no limite): **"Só volta quando você devolver"**.
- 2 conversas no mesmo cliente: **"Resolva em Corrigir"**.
- Ordem da lista:
  1. "Pediu o barbeiro".
  2. Quem não volta sozinho.
  3. Os demais, por quem volta mais cedo.
- Não há mais a frase geral sobre "1 hora".

**Nome repetido nos contatos (09, 09f)**
- Em contato marcado "2 com este nome", o **Bloquear fica desligado**. A dica é: "Mude um dos nomes nos
  contatos para escolher Bloquear".
- Motivo: o robô só vê o nome no WhatsApp. Bloquear "Rafael" bloquearia os dois.
- **Cliente continua liberado**: o app guarda o telefone e sabe quem é na hora de marcar horário.

**Contato com 2 números (09g)**
- Ao marcar como Cliente alguém com 2 números, o app pergunta "Qual número é o do WhatsApp?" e guarda só
  esse.

**Desfazer o bloqueio (03d)**
- "Desfazer" volta ao estado **de antes**: por exemplo, o Bruno volta a "Com você · volta 09:58".
- Para isso, guardar o estado antes de bloquear (pausado, `pausedAt`, `invalidStreak`), porque bloquear
  zera tudo isso (`ConversationBindings.kt:252`).
- Se a hora de voltar já passou enquanto estava bloqueado, ele volta ao robô.

**Robô desligado para todos (04e)** — o que cada pessoa mostra:
- Quem está **Bloqueado** continua mostrando "Bloqueado". Desligar o robô não muda isso, e Desbloquear
  continua disponível.
- Quem está **Com você** mostra "Robô desligado para todos" e, embaixo, quando volta a ele se o robô for
  ligado. Por exemplo: "Quando ligar, Bruno continua com você até 09:58". Se essa hora já tiver passado,
  o texto diz que ele já volta ao robô.

**Nome no WhatsApp e reconhecimento**
- O robô só recebe o **nome que o WhatsApp mostra**, que é o nome salvo nos contatos do celular. Nunca
  recebe o número.
- O app guarda esse nome **separado** do nome do cliente. O nome antigo fica como **apelido**, para a
  conversa não se soltar.
- O texto para o dono é honesto: "Mudou o nome de alguém nos contatos? Abra Clientes uma vez para o robô
  aprender o nome novo." (04c, 10).

**Importar sem duplicar**
- Se o nome do contato bate com o `displayLabel` de uma conversa que já tem cliente **sem telefone**
  (`phone = ""`, "Cadastrado pelo robô"), o app **não cria outro cliente**: completa o telefone.
- Na lista isso aparece como "Já é cliente (pelo WhatsApp)" (09). No resultado, como "Telefone completado
  no cliente" (10), no exemplo do Gustavo Reis.

**Desfazer a importação (10, 10b)**
- Vale só enquanto ele está na tela de resultado, e a tela diz isso.
- Pede confirmação dizendo quem sai, quem é desbloqueado e quem fica.
- Quem tem horário ou conversa fica, e só perde o que veio dos contatos.

**Busca e filtros**
- A busca procura dentro do filtro escolhido.
- Em Todos, o bloqueado aparece com o selo Bloqueado.
- A fileira de filtros rola para o lado (telas 12 e 12b).
- Com erro de leitura, os filtros ficam sem números.
- Sem clientes, os filtros continuam se houver bloqueados. Se não houver nenhum bloqueado, somem.

**Ícone com significado fixo**

| Ícone | Significa |
|---|---|
| relógio | robô pausado, com hora para voltar |
| mão | pediu o barbeiro |
| interrogação | o robô não entendeu |
| balões | 2 conversas |
| proibido | bloqueado |
| visto verde | ligado / completado |
| alerta | atenção |

"Ainda não escreveu" fica **sem ícone**.

**Textos fixos**
- "Contatos do celular", nunca "agenda".
- "Trazer dos contatos" em Todos; "Bloquear dos contatos" em Bloqueados.
- "Trazido dos contatos" ou "Cadastrado por você" no detalhe.

## O que mudou na v3 (2ª rodada do crítico)

| Item | Correção | Telas |
|---|---|---|
| A. Remover cliente | Só sem nenhum horário; confirmação desenhada; faixa de recusa; a conversa vira "não é cliente"; regra escrita | 04g, 04h, 04i |
| B. Com você | Sem a frase geral; cada linha com o próprio estado ("Volta sozinho às…", "Só volta quando você devolver", "Resolva em Corrigir"); Felipe volta 10:06, igual à 04f | 02 |
| C. Nome repetido | Bloquear desligado + dica; Cliente liberado; regra escrita | 09, 09f |
| Elenco: Thiago | Com você às 08:40, volta 09:40, aparece na 02 e na 06c | 02, 06c |
| Elenco: telefone completado | É do Gustavo Reis (Cadastrado pelo robô), não do Bruno | 09, 10, 10b |
| Elenco: 03d | Contagens atualizadas (Com você 5, Bloqueados 4) | 03d |
| Elenco: 01 × 01b | As mesmas pessoas e o mesmo "Ver todos que escreveram (3)" | 01, 01b, 01c, 01d |
| Melhora 2 | "Bloquear dos contatos" em Bloqueados | 03, 03b |
| Melhora 3 | Desfazer volta ao estado anterior (regra escrita) | 03d |
| Melhora 4 | A lista termina antes do botão "Novo cliente" | 01, 01b, 01c, 01d, 03d, 05b |
| Melhora 5 | Detalhe do Marcos com 2 linhas "Aparece como", cada uma com Corrigir | 06a |
| Melhora 6 | "Já conversaram 14": aparece a ponta do filtro seguinte | 09 e telas de contatos |
| Melhora 7 | Sem números nos filtros com erro | 02d |
| Melhora 8 | Filtros visíveis em Clientes vazio quando há bloqueados | 01e |
| Melhora 9 | "Qual número é o do WhatsApp?" | 09g |
| Melhora 10 | Ponto verde alinhado à 1ª linha; teste da fonte em 2x | 12, 12b |
| Anotados | 09b com "Salvar" ligado; 09e com "Continuar escolhendo"; 11 sem o rosa de alerta; ícone com significado fixo (03, 10, 04c); 04e com a regra de bloqueado e Com você | 09b, 09e, 11, 03, 10, 04c |

## Desvios do padrão, declarados

- **A data fica na linha do nome**: ela subiu para não bater com os selos longos.
- **Fonte muito grande (2x)**: a data desce para uma linha própria, para não cortar o nome.
- **Com você tem linhas de 80 dp com 3 linhas**: nome, motivo e até quando. É a mesma linha, mais uma.
- **Nas imagens, a lista termina antes do botão "Novo cliente"**. No app, a lista rola e tem 88 dp de
  folga no fim, para o botão nunca cobrir a última pessoa.
- **O robô geral usa texto de 14 px.**
- **Clientes vazio fica sem o botão flutuante.**
- **Seletor, filtros e Resolver** têm 32 a 40 dp desenhados, com área de toque de 48 dp.
- **A faixa de aviso fica no lugar do botão flutuante** enquanto aparece.
- **Diálogos:** caixa de texto de 272 dp, e botões empilhados quando o texto não cabe lado a lado (09e).
- **O seletor Cliente \| Bloquear desligado** usa os cinzas do tema (`#F1EDE6` / `#B9B4AC`).

## Acabamento conferido

- Toques: 48 a 56 dp nos botões, linhas de 72 dp (80 dp em Com você), toque mínimo de 48 dp.
- Contraste acima de 4,5:1 em todos os textos: cinza 5,6:1, âmbar `#A35F00` ~5:1, cobre 5,0:1,
  vermelho 6,5:1, verde 6,5:1.
- Nomes e números são inventados.
- Verificação automática (`fonte/check.py`), que mede a quebra de linha real de cada texto:

```
telas: 44  textos conferidos: 1236
teste 2 digitos + fonte 1,3x (tela 12): 21 textos de filtro/botao, 0 vazando do proprio filtro
problemas: 0
```

## Fonte do desenho

- `fonte/clientes-conversas.figcraft` abre no FigCraft.
- `fonte/telas.py` e `fonte/lib.py` geram o desenho: `python telas.py` gera `telas.json`, que o FigCraft
  abre.
- `fonte/check.py` confere texto cortado, vazado ou saindo da tela. Ele lê o `.figcraft`
  da mesma pasta (rodar dentro de `fonte/`).
