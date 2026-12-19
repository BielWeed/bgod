# Versão Google Play do Barber Flow — plano

> Decisões do dono (19/12/2026, voz, aprovadas): D1 mesmo código de ativação, sem link de compra; D2 testadores
> só com o teste grátis de 7 dias ("Um mês não. Sete dias é o máximo."); D3 mesmo `com.barberflow.app` + mesma
> chave de assinatura (PEPK); D4 só Brasil + não comerciante. Memória:
> `~/.claude/memoria/barber-flow-versao-play-decisoes-aprovadas-19-12.md`.

**Objetivo:** gerar um AAB `playRelease` aceitável no teste fechado do Play, sem mudar NADA do APK que os clientes usam.

**Arquitetura (revista 19/12):** propriedade Gradle `-Pdistribuicao=apk|play` (padrão `apk` = build de hoje),
NÃO `productFlavors`: flavors renomeiam todas as tarefas e caminhos de saída e quebrariam scripts, CI e a receita de
release que publica o APK dos clientes — o que já funciona é o bem maior. Custo aceito: o play se testa numa chamada
Gradle separada (`-Pdistribuicao=play`). Diferenças só por
flags de `BuildConfig` + `src/play/AndroidManifest.xml` (`tools:node="remove"`) + no máximo 1–2 pontes em
`src/apk`/`src/play`. Mapa completo: `C:/rt/gemini-play-mapa.out` (Gemini Neon, 19/12).

## Restrições globais
- `apk`: applicationId, chave, targetSdk 35, KEEP_ALIVE_FGS, atualizador, isenção direta de bateria: INTACTOS.
- `play`: targetSdk **36** (exigido desde 31/08/2026); sem `REQUEST_INSTALL_PACKAGES`, `WRITE_SECURE_SETTINGS`,
  `FOREGROUND_SERVICE*`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; sem `RoboLigadoService`, `UpdateInstallReceiver`,
  `UpdateCheckReceiver`; `UPDATE_MANIFEST_URL`/`UPDATE_PUBLIC_KEY` vazios (cuidado: `buildTypes.release` sobrescreve
  campo de flavor — injetar por variante).
- Nada de botão/link de compra, preço ou Pix na versão `play`.
- Sem servidor, custo zero, sem tela/passo novo para o barbeiro.

## Tarefas
- **T0 — Ferramentas para API 36.** FEITO 1c43dbe: AGP 8.13.2 + Gradle 8.13 (o 8.11 já exige Gradle 8.13), `compileSdk = 36`; `targetSdk` continua 35 no `apk`. Robolectric continua em SDK 35 nos testes
  (`robolectric.properties`/`@Config`) até subir a versão. Prova: suíte de mensageria + `assembleRelease` iguais.
- **T1 — Flavors + manifesto + flags + guardas de release + scripts/CI.** `flavorDimensions("distribution")`;
  flags `KEEP_ALIVE_FGS`, `SELF_UPDATE_ENABLED`, `DIRECT_BATTERY_EXEMPTION`, `PLAY_DISTRIBUTION`;
  `src/play/AndroidManifest.xml`; guarda `apkRelease` exige keystore + `chave-atualizacao.pub` (como hoje),
  `playRelease` exige keystore e NÃO a chave de atualização; `ManifestContractTest` atualizado (deixa de proibir
  flavors, passa a provar que o manifesto mesclado do `apk` é idêntico ao de hoje e o do `play` não tem nada
  proibido); `scripts/*.sh`, `scripts/barber-flow.ps1`, `ci.yml`, receita de release (`rel05xx.sh`, caminho do APK
  passa a `outputs/apk/apk/release/android-app-apk-release.apk`). CI: suíte inteira no `apk` + compilar e rodar os
  testes de contrato no `play`.
- **T1 FEITO 1c09cfe** (chave `-Pdistribuicao=play` no lugar de flavors; manifesto `src/play/AndroidManifest.xml`).
- **T2 FEITO 3266a24** (ativação sem botão de enviar, texto com o WhatsApp (34) 99958-8039, tela de atualizações diz Play Store). Ainda não feito do T2: esconder a linha "Atualizações"/banner e avaliar tirar INTERNET no play.
- **T3 FEITO b62dc55, Opus APROVADO** (`gerar --revisor`; anotado: tratar o código como segredo; `--meses` aceita o aparelho do revisor e suja o registro, inofensivo).
- **T2 resto FEITO (19/12 ~17:45):** a linha "Atualizações" FICA na versão Play (decisão: é o único lugar que mostra
  a versão instalada, que o suporte pede pelo WhatsApp; lá ela diz "As atualizações chegam pela Play Store" e não tem
  botão). O aviso "versão nova" da tela Hoje não acende na Play nem com cache herdado do APK (teste em
  `UpdateRuntimeTest`). INTERNET sai do manifesto Play: só o pacote `update/` usa rede (teste de contrato prende).
  `DistributionFlagsTest` confere as flags contra `-Dbarberflow.distribuicao` (as duas chamadas). CI: job `play`.
- **T4 FEITO (19/12, doc oficial behavior-changes-16 + behavior-changes-all lidas):** nada exige código. Edge-to-edge
  já é `enableEdgeToEdge()` sem opt-out; voltar só por `BackHandler`/`OnBackPressedDispatcher` (activity 1.10.0),
  nenhum `onBackPressed`/`KEYCODE_BACK`; sem trava de orientação; sem `elegantTextHeight`, `scheduleAtFixedRate`,
  JobScheduler/WorkManager, multiprocesso; "intents mais seguros" é opt-in (`intentMatchingFlags`, não usamos) e não
  vale dentro do mesmo app; nada novo para NotificationListener, alarmes, wake lock. Robolectric 4.14.1 vai até 35:
  `src/test/resources/robolectric.properties` fixa `sdk=35` (no APK é o mesmo de antes).
- **Revisão do lote (19/12 ~18h):** Opus APROVADO_COM_RESSALVAS em 46ce5a5; Gemini Neon achou o banner da Hoje (teste/plano
  vencido) abrindo "Enviar pelo WhatsApp" na Play. Corrigido junto com as ressalvas: banner → "Ativar" na Play; "Ligar avisos" de
  atualização some na Play; passo 1 da bateria com texto da lista geral; a abertura da Play cancela alarme e aviso de atualização
  herdados do APK; pacote Play sai como `android-app-play-*`; CI confere o manifesto mesclado da Play. ANTES DE CRESCER (dono):
  com mesma chave e numeração, a Play pode oferecer atualizar quem tem o APK de venda.
- **Teste no emulador (19/12 ~21h50, API 34):** APK de venda (topo) e Play abrem sem travar; Play instalada por cima do
  APK aceita (mesma chave). Achado: quem ainda está no "Vamos preparar" não passa pela tela Hoje, então o alarme do
  atualizador herdado ficava armado até sair e voltar → a limpeza agora roda na abertura (AppEntry), teste com controle
  (falha sem a correção) e conferido no emulador (alarme cancelado 1 s após abrir). Ativação na Play: sem "Enviar pelo
  WhatsApp", texto com (34) 99958-8039; no APK de venda, o botão continua. Não testado: Android 16 (sem imagem API 36).
- **T2 — Comportamento `play`.** Atualizador desligado e linha "Atualizações" escondida; bateria abre a lista geral
  (sem pedido direto); tela de ativação `play`: sem botão do WhatsApp, texto sem link com o número
  (`PLAY_CONTACT_TEXT`, a definir pelo dono), botão "Copiar código do aparelho". Testes por flag.
- **T3 — Código do revisor (licença, risco alto → Opus).** Novo tipo de licença no gerador que vale em qualquer
  aparelho por 12 meses, aceito pelo `LicenseVerifier`; nunca aceito no `apk`? (decidir no desenho: aceitar nos
  dois é mais simples; o vazamento só dá robô grátis por ≤12 meses e o código-fonte já é público).
- **T4 — Android 16 (target 36) no `play`.** Ler mudanças de comportamento do Android 16 que afetam o app
  (edge-to-edge sem opt-out, voltar preditivo, alarmes, listener) e corrigir o que quebrar.
- **T5 — AAB.** `bundlePlayRelease` assinado com a chave atual (upload = mesma chave, PEPK é passo do dono).
  Conferir com `bundletool` que o manifesto do AAB não tem permissão proibida.
- **T6 — Conteúdo do app no Console** (passo do dono, guiado): política de privacidade (URL pública — publicar é
  decisão dele), Segurança dos dados, classificação, público-alvo, acesso do revisor (código do T3), países = Brasil.
- **T7 — `diretor`:** o conjunto ainda é o que o Gabriel pediu? O APK dos clientes ficou intacto?
