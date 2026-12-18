# Pedido de barbeiro visível + aviso de horário agendado — plano

Approved by the owner (Gabriel) on 18/12/2026. His words, by voice:
- "tem que ter uma coisa mais visível que o cliente foi desativado do robô ... pro barbeiro que foi pedido um atendimento do barbeiro"
- "lá em clientes, tem que mostrar lá de cara que o cliente desativou ... já ter lá o botão de voltar o atendimento ao robô ... em vez de ter que entrar em instalação e em conversas"
- "também tem que ter notificação ... algum horário foi agendado ... aí o aplicativo notifica" / "na notificação ... que aparece do celular"

Mockup he approved: `docs/design/2026-12-18-pedido-barbeiro/desenho.png`. Open it and follow it.

## Today's behavior (measured)
- The customer picks "3 Falar com atendente" or types "atendente". `PersistentConversationCoordinator` moves the session to `Step.HUMAN`, the robot sends "Certo. Um atendente continuará por aqui." and goes silent for that conversation only.
- `conversationDisplayState` (messaging/RobotStatus.kt) gives `NEEDS_YOU`. The only places this shows up are a counter on Hoje (`HojeScreen` attentionCount, which opens Instalação > Conversas) and the Conversas list. That list has a "Devolver ao robô" button (conversas/ConversasComponents.kt:633). Trace its handler in OperationalConversationsPanel.kt; it ends up in `ConversationBindings.resume`.
- No phone notification for this, and none for bookings.
- Notifications that already exist: messaging/RobotAlerts.kt, update/UpdateNotification.kt, AlertsPermission.kt (POST_NOTIFICATIONS), and `res/drawable/ic_stat_robo.xml`. Copy their patterns: channel creation, a permission check that never crashes when the permission is denied, PendingIntent flags.
- IDs already used: notification IDs 7101–7104 and channels robo_parado, robo_pausa, robo_ligado, versao_nova.

## What to build

### A. Phone notification "X quer falar com o barbeiro"
- Trigger: only on the real robot (`operational`, never the simulator), and only on the transition `current.step != HUMAN && next.step == HUMAN`. Both branches of the coordinator have this transition (around lines 252 and 345). Fire after the DB transaction commits, never inside it. Suggestion: add a flag to `ProcessResult` and let the operational caller post the notification.
- The same event processed twice (retry, reconnect replay) must not create two notifications. Use `notify(tag = conversationId, id = 7105)` so a repeat replaces the first.
- New channel `pedido_barbeiro`, "Cliente pediu o barbeiro", IMPORTANCE_HIGH.
- Title: "<nome> quer falar com o barbeiro". For the name, use the linked client's name, else the binding's displayLabel.
- Body: "O robô parou de responder <primeiro nome>. Responda no WhatsApp e, quando terminar, devolva ao robô na tela Clientes."
- Tapping the notification opens the app on the Clientes screen.
- Action "Ver cliente": also opens Clientes.
- Action "Já atendi, devolver ao robô": a BroadcastReceiver with exported=false, using goAsync. It runs EXACTLY the same code path as the app's "Devolver ao robô" button (extract a shared function if needed; do not duplicate logic). Then it cancels the notification.
- Whenever a conversation is returned to the robot by any path (the app button, the Clientes card, the notification), cancel that conversation's notification.
- If the conversation is no longer NEEDS_YOU by the time the action runs (someone already returned it, or it was blocked), do nothing harmful. Never unpause a robot paused by the owner (global pause), and never unblock a blocked conversation.

### B. Clientes screen (screens/ClientesScreen.kt)
- At the top, before the search/list, a card "Esperando o barbeiro (N)" that appears only when N > 0. It lists every conversation in `NEEDS_YOU` caused by a HUMAN request.
  - Each row shows the name (client name, else displayLabel), "Pediu há X min/h", and a button "Devolver ao robô" that uses the same shared function as A.
  - Below the title, this help line: "Pediram para falar com uma pessoa. O robô não responde eles até você devolver."
  - Style per the mockup: warm amber/orange container with a light border, inside the existing theme (ui/theme). Use theme colors, not hard-coded ones, except where the theme lacks an amber; then follow the mockup.
- In the main client list, a client whose conversation is waiting shows the status line "Robô parado — esperando o barbeiro" in an amber/attention color. It replaces the usual status line.
- The data must update live (Flow) when a conversation changes state.
- The Hoje attention card now opens Clientes instead of Instalação > Conversas.
- Accessibility: buttons at least 48dp, and the text works with large font (the project has LargeFontNarrowScreen tests; keep those green).

### C. Phone notification for robot bookings
- Trigger: only on the real robot, when the robot confirms a booking (`Command.ConfirmBooking` reaching `Step.COMPLETE`). Also notify when the customer, through the robot, cancels (`Command.CancelBooking`) or reschedules (`Command.RescheduleBooking`) and the confirmation completes. The barber needs to know a slot opened.
- Fire after commit. Dedup with `tag = appointmentId`, id 7106. A replayed event must not notify twice; one notification per appointment state is fine.
- New channel `agenda_robo`, "Horários marcados pelo robô", IMPORTANCE_DEFAULT.
- Texts:
  - "Novo horário: <nome>" / "<dia da semana> <dd/MM> às <HH:mm> · <serviço> com <profissional>"
  - "Horário cancelado: <nome>" / "<dd/MM> às <HH:mm> ficou livre"
  - "Horário remarcado: <nome>" / "Agora <dd/MM> às <HH:mm>"
- Use the app's zone and existing date formatting helpers.
- Tapping opens the app on the agenda for that day, or Hoje if that is much simpler. Say which one you did.

## Rules
- Repo C:\Users\Gabriel\Documents\barber-flow, branch codex/jornada-navegacao. Never switch branch. Commit ONLY the files you touch, never `git add -A`, never touch `.galeria-suporte/` or `.zcode/`. Do NOT push.
- No DB schema change (DB stays v13). If you think you need one, stop and report.
- TDD: write each test first and watch it fail. Use Robolectric (ShadowNotificationManager) for the notifications: posted on HUMAN, not posted for the simulator, not duplicated on replay, cancelled on return, the receiver returns to the robot, the receiver does nothing when a global pause or block is active. Add compose tests for the Clientes card and badge, and a test for booking/cancel/reschedule notifications.
- Local tests: `JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"`, `JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=C:\\rt"`, `./gradlew :android-app:testDebugUnitTest --tests '<pattern>' -q`. Read counts from android-app/build/test-results/testDebugUnitTest/TEST-*.xml. Run only the affected classes plus messaging.*, conversation.*, ClientesScreen*, HojeScreen*, ShellInteractionTest and LargeFont*. The full suite runs in CI.
- Also run `./gradlew :android-app:lintDebug -q`.
- Shell: never `&&`. Kill processes only by PID, and only ones you started.
- Commit message: write it to a file and use `git commit -F`. End it with: Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
- Report: SHA(s), files, test counts (pasted), what you decided where the plan left a choice, and anything you could not do.
