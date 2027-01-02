// Ponte entre o robo e o WhatsApp oficial instalado no Windows. Sem mouse e sem abrir o WhatsApp.
//
// QUEM ESCREVEU vem da lista oficial de avisos do Windows (UserNotificationListener): cada aviso tem numero unico,
// entao "1" mandado duas vezes sao duas mensagens. COMO RESPONDER e o campo do aviso que aparece na tela (UI Automation).
// A PROVA do envio e a lista oficial: o Windows tira dela o aviso respondido e mantem o que so venceu.
//
// Dois modos de conferencia, que nao vigiam aplicativo nenhum e nunca leem o texto de aviso de outro programa:
//   ponte.exe --testar-avisos        manda um aviso do proprio Barber Flow com um codigo sorteado, le ate achar esse aviso
//                                    e o apaga. Sem permissao, antes pede ao Windows.
//                                    sai {"t":"teste_avisos","resultado":"ok"|"nao_leu"|"nao_mandou"|"sem_permissao"}
//   ponte.exe --conferir-permissao   so pergunta ao Windows. sai {"t":"permissao","resultado":"permitido"|"sem_permissao"}
//   Codigo de saida: 0 deu certo, 3 sem permissao, 1 o aviso de teste nao foi nem voltou.
// A permissao e escolha da pessoa: nada aqui escreve nas chaves de consentimento do Windows.
//
// Uma linha de JSON por vez. Entrada padrao = pedidos do robo; saida padrao = acontecimentos.
// Uso: ponte.exe "<nome do aplicativo>" [--so "<contato de teste>"]. Um aplicativo so, sem padrao (senao "erro" e codigo 2).
//   Com --so, aviso de outro titulo nao existe para a ponte. Aplicativo com "whatsapp" no nome so roda com --so, menos na
//   ponte montada para venda (montar.ps1 -Forma venda), que atende todos. A trava e de compilacao: nada em execucao a abre.
//   sai   {"t":"pronto","app":"WhatsApp"}   {"t":"sem_permissao"} (e encerra com codigo 3; conferida tambem a cada 5 s,
//                                           porque sem ela o Windows devolve a lista vazia, sem erro)
//   sai   {"t":"msg","id":1,"win":812,"quando":1798600000000,"de":"Ana","texto":"oi","antiga":false}
//   sai   {"t":"apareceu","id":1}           o aviso esta na tela, com campo de resposta; uma vez por id
//   entra {"t":"resp","id":1,"texto":"Ola!"}   ou   {"t":"ignorar","id":1}
//         No texto de "resp" toda quebra de linha vira espacos largos (ver Linhas); o campo nunca recebe LF nem CR.
//   sai   {"t":"longo","id":1,"letras":912}  o texto, ja convertido, passa de 768: o WhatsApp pode mostrar "Ler mais".
//                                           Nada e cortado e o pedido segue normal
//   entra {"t":"cancelar","id":1}           desiste de um "resp": antes do aperto sai "nao_enviado" (motivo "cancelado");
//                                           depois do aperto nao faz nada e vale o resultado normal
//   sai   {"t":"enviado","id":1,"apertou":1798600001000}   saiu, com prova; "apertou" = hora do aperto, no relogio do "quando"
//         {"t":"nao_enviado","id":1,...}    GARANTE que nada saiu
//         {"t":"incerto","id":1,...}        o botao foi apertado (leva "apertou") e nao ha prova: nunca repetir sozinho.
//                                           Tambem quando o aviso sai tarde e ja havia mensagem mais nova da mesma pessoa
//         {"t":"sumiu","id":1}              aviso tirado da lista sem resposta nossa (lido ou respondido por alguem)
//         {"t":"erro",...}                  pedido invalido; nada foi feito
//         {"t":"ilegivel","win":812,"quando":1798600000000}   aviso do aplicativo que nao deu para ler (ou sem
//                                           exatamente dois textos): avisar o dono
// Limite conhecido: se outra pessoa tirar o aviso nos centesimos entre a ultima conferencia e o aperto, "enviado" pode errar.
// "antiga" so diz que o aviso ja existia ao ligar; mensagem que chega durante a primeira leitura tambem vem assim. Decidir por "quando".
// "win" + "quando" identificam o aviso mesmo se a ponte reiniciar (o Windows pode renumerar); "id" so vale nesta execucao.
// O texto do cliente so vai para a saida padrao: nunca para arquivo ou registro.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Automation;
using Windows.UI.Notifications;
using Windows.UI.Notifications.Management;

// Marca que o montar-instalador.ps1 confere dentro do ponte.exe: so a de venda atende o WhatsApp sem --so.
#if VENDA
[assembly: System.Reflection.AssemblyDescription("barberflow-ponte:venda")]
#else
[assembly: System.Reflection.AssemblyDescription("barberflow-ponte:travada")]
#endif

static class Ponte
{
    const int PASSO_MS = 80;            // intervalo entre leituras da tela
    const int PROVA_MS = 3000;          // quanto espera a lista oficial provar o envio
    const int ESCRITA_MS = 4000;        // quanto tenta deixar o aviso pronto para apertar
    const int NA_FILA_MS = 15000;       // quanto uma resposta espera o aviso aparecer: o 5o de uma fila chega uns 8 s depois
    const int ASSENTA_MS = 1200;        // aviso respondido ainda pode estar saindo da tela
    const int VELHO_MS = 10000;         // um aviso fica uns 6 s na tela
    const int PERMISSAO_MS = 5000;      // de quanto em quanto confere se ainda pode ler os avisos
    const int FALTAS = 3;               // leituras limpas sem o aviso para dizer que ele saiu da tela
    // A lista inteira e lida a cada 0,3 s so no comeco (ate a vigia se achar, no maximo 30 s) e logo depois de chegar mensagem;
    // fora disso, a cada 3 s: parado, o computador nao fica lendo a lista sem parar.
    const int COMECO_MS = 30000;
    const int DEPOIS_DA_MENSAGEM_MS = 10000;
    const int LISTA_ASSENTA_MS = 1000;  // o aviso recem-visto pela vigia tem este tempo para entrar na lista antes de faltar nela
    // Com mensagem mais nova, o WhatsApp tira o aviso antigo sozinho, 2 a 4 s depois da nova: a saida so prova o envio se veio
    // logo apos o aperto. Medido com os avisos de mentira (27 envios): o Windows tira o respondido em 0,4 a 1,8 s.
    const int LOGO_MS = 2000;

    enum Fase { SemResposta, ComResposta, Escrita, Apertada, Fim }

    sealed class Mensagem
    {
        public int Id; public uint Win; public string De, Texto, Resposta; public Fase Fase;
        public bool Apareceu, SaiuDaTela, Avisou; public int Faltas; public ValuePattern Campo;
        public long Quando, Nasceu, Pediu, Comecou, Apertou, ApertouAs; public HashSet<uint> Iguais; public string Aviso;
        public bool Mesma(string de, string texto) { return De == de && Texto == texto; }
    }
    sealed class Oficial { public uint Win; public long Quando; public string De, Texto; }
    sealed class NaTela { public AutomationElement No; public string Rid, De, Texto; public Rect Onde; }
    sealed class Usado { public string De, Texto; public long Liberado; }

    [DllImport("user32.dll")] static extern IntPtr FindWindowEx(IntPtr pai, IntPtr depois, string classe, string nome);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);

    static string app, somente;          // somente = contato de teste
    static StreamWriter saida;
    static readonly object trava = new object();
    static readonly JavaScriptSerializer json = new JavaScriptSerializer();
    static readonly Stopwatch relogio = Stopwatch.StartNew();
    static readonly Queue<Dictionary<string, object>> entrada = new Queue<Dictionary<string, object>>();
    static volatile bool acabou;
    static readonly List<Mensagem> mensagens = new List<Mensagem>();
    static readonly HashSet<string> conhecidas = new HashSet<string>();
    static readonly Dictionary<string, Usado> usados = new Dictionary<string, Usado>();
    static readonly Dictionary<string, Rect> ondeEstava = new Dictionary<string, Rect>();
    static int ultimoId;

    static void Diz(params object[] kv)
    {
        var d = new Dictionary<string, object>();
        for (int i = 0; i < kv.Length; i += 2) d[(string)kv[i]] = kv[i + 1];
        lock (trava) { saida.WriteLine(new JavaScriptSerializer().Serialize(d)); saida.Flush(); }
    }
    static void Termina(Mensagem m, string resultado, string motivo)
    {
        m.Fase = Fase.Fim;
        if (m.ApertouAs == 0) Diz("t", resultado, "id", m.Id, "motivo", motivo);
        else Diz("t", resultado, "id", m.Id, "motivo", motivo, "apertou", m.ApertouAs);
    }
    // O campo do aviso troca LF por CR, e o celular nao quebra linha em CR nem em outro caractere de quebra. No lugar de
    // cada quebra vao espacos largos (U+3000): o Android descarta o espaco que sobra no fim da linha, e o que vem depois
    // comeca embaixo. Linha em branco e um espaco duro sozinho. Acima de TETO letras, menos espacos; o texto nao se corta.
    const int LARGOS = 40, LARGOS_CURTOS = 32, TETO = 768;
    static string Linhas(string s)
    {
        var partes = s.Replace("\r\n", "\n").Replace('\r', '\n').Replace('\u2028', '\n').Replace('\u2029', '\n')
            .TrimEnd().TrimStart('\n').Split('\n').Select(x => x.Trim() == "" ? "\u00A0" : x).ToArray();
        var cheio = string.Join(new string('\u3000', LARGOS), partes);
        return cheio.Length <= TETO ? cheio : string.Join(new string('\u3000', LARGOS_CURTOS), partes);
    }

    // ---------- lista oficial ----------
    // Ler a lista inteira leva segundos quando a Central esta cheia; consultar UM aviso pelo numero leva centesimos.
    // Vigia: olha os proximos numeros (os avisos sao numerados em ordem) e os que esperam prova. E o caminho rapido.
    // Fotografa: le a lista inteira sem parar. E a rede de seguranca para numero pulado e para aviso retirado.
    const int ADIANTE = 8;
    sealed class Foto { public List<Oficial> Lista; public long Inicio; }
    static volatile Foto foto;
    static volatile uint[] conferir = new uint[0];
    static readonly object vigia = new object();        // protege tudo o que segue
    static readonly Dictionary<uint, int> deOutros = new Dictionary<uint, int>();       // falhas de leitura; 3 = nao e nosso
    static readonly Dictionary<uint, Oficial> nossos = new Dictionary<uint, Oficial>();
    static readonly Queue<Oficial> chegaram = new Queue<Oficial>();
    static readonly Dictionary<uint, long> sairam = new Dictionary<uint, long>();       // numero -> quando comecou a consulta
    static readonly Dictionary<uint, long> continuam = new Dictionary<uint, long>();
    static readonly Dictionary<uint, long> saiuEm = new Dictionary<uint, long>();       // a primeira consulta que ja nao achou
    static uint proximo;
    static volatile bool sincronizada;                  // a vigia ja achou um aviso novo: sabe em que numero o Windows esta
    static long rapidaAte;                              // relogio: ate quando ler a lista depressa por causa de mensagem

    // null = nao e do aplicativo, ou nao deu para ler agora.
    static Oficial LeAviso(UserNotification n)
    {
        lock (vigia)
        {
            uint win = n.Id; int falhas; Oficial o;
            if (deOutros.TryGetValue(win, out falhas) && falhas >= 3) return null;
            if (nossos.TryGetValue(win, out o) && o.Quando == n.CreationTime.ToUnixTimeMilliseconds()) return o;
            bool nosso = false; long quando = 0;
            try
            {
                if (n.AppInfo.DisplayInfo.DisplayName != app) { deOutros[win] = 3; return null; }
                nosso = true; quando = n.CreationTime.ToUnixTimeMilliseconds();
                var visual = n.Notification.Visual.GetBinding(KnownNotificationBindings.ToastGeneric);
                var textos = visual == null ? null : visual.GetTextElements();
                // Com --so, le primeiro so o titulo: o texto de outra pessoa nem e lido.
                if (somente != null && textos != null)
                {
                    var titulo = textos.FirstOrDefault();
                    if (titulo != null && titulo.Text.Trim() != somente) { deOutros[win] = 3; return null; }
                }
                var t = textos == null ? new string[0] : textos.Select(x => x.Text.Trim()).ToArray();
                if (t.Length > 0 && t[0] == MARCA) { deOutros[win] = 3; return null; }
                if (t.Length > 2) { Desiste(win, 3, true, quando); return null; }      // nao e falha passageira: avisa ja
                if (t.Length < 2 || t[0] == "" || t[1] == "") { Desiste(win, falhas + 1, true, quando); return null; }
                o = new Oficial { Win = win, Quando = n.CreationTime.ToUnixTimeMilliseconds(), De = t[0], Texto = t[1] };
                nossos[win] = o;
                rapidaAte = relogio.ElapsedMilliseconds + DEPOIS_DA_MENSAGEM_MS;
                return o;
            }
            catch (Exception) { Desiste(win, falhas + 1, nosso, quando); return null; }
        }
    }
    static void Desiste(uint win, int falhas, bool nosso, long quando)
    {
        deOutros[win] = falhas;
        if (falhas == 3 && nosso) Diz("t", "ilegivel", "win", (long)win, "quando", quando);
    }
    // Ao ligar, o maior numero guardado pode estar bem atras do numero atual (avisos ja apagados), e a primeira mensagem
    // seria percebida segundos depois. Um aviso nosso, silencioso e fora da tela, mostra o numero atual e e retirado em seguida.
    const string MARCA = "robo-ponte-partida";
    const string QUEM_AVISA = "{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\\WindowsPowerShell\\v1.0\\powershell.exe";   // o instalador troca pela nossa
    static ToastNotification PoeMarca()
    {
        try
        {
            var x = new Windows.Data.Xml.Dom.XmlDocument();
            x.LoadXml("<toast><visual><binding template='ToastGeneric'><text>" + MARCA + "</text><text>-</text></binding></visual><audio silent='true'/></toast>");
            var t = new ToastNotification(x) { SuppressPopup = true, ExpirationTime = DateTimeOffset.Now.AddMinutes(1) };
            ToastNotificationManager.CreateToastNotifier(QUEM_AVISA).Show(t);
            return t;
        }
        catch (Exception) { return null; }                  // sem a marca funciona igual, so percebe a primeira mensagem mais tarde
    }
    static void TiraMarca(ToastNotification t) { try { if (t != null) ToastNotificationManager.CreateToastNotifier(QUEM_AVISA).Hide(t); } catch (Exception) { } }
    static void Fotografa()
    {
        var marca = PoeMarca();
        while (!acabou)
        {
            try
            {
                long inicio = relogio.ElapsedMilliseconds;
                var op = UserNotificationListener.Current.GetNotificationsAsync(NotificationKinds.Toast);
                while (op.Status == Windows.Foundation.AsyncStatus.Started && relogio.ElapsedMilliseconds - inicio < 30000) Thread.Sleep(10);
                if (op.Status == Windows.Foundation.AsyncStatus.Completed)
                {
                    var lista = new List<Oficial>(); uint maior = 0; var todos = new HashSet<uint>();
                    foreach (var n in op.GetResults())
                    {
                        todos.Add(n.Id); if (n.Id > maior) maior = n.Id;
                        var o = LeAviso(n); if (o != null) lista.Add(o);
                    }
                    lock (vigia)
                    {
                        if (maior + 1 > proximo) proximo = maior + 1;
                        // Texto de cliente nao fica na memoria depois que o aviso saiu da lista.
                        foreach (uint w in nossos.Keys.Where(x => x <= maior && !todos.Contains(x)).ToList()) nossos.Remove(w);
                        foreach (uint w in deOutros.Keys.Where(x => x <= maior && !todos.Contains(x)).ToList()) deOutros.Remove(w);
                    }
                    foto = new Foto { Lista = lista, Inicio = inicio };
                    if (marca != null) { TiraMarca(marca); marca = null; }
                }
            }
            catch (Exception) { }
            // Mensagem que chega no meio da espera corta a espera.
            for (int i = 0; i < 30 && !acabou && !(i >= 3 && LerDepressa()); i++) Thread.Sleep(100);
        }
    }
    static bool LerDepressa()
    {
        lock (vigia)
        {
            long agora = relogio.ElapsedMilliseconds;
            return (!sincronizada && agora < COMECO_MS) || agora < rapidaAte;
        }
    }
    // falhou = true quando nao deu para saber.
    static bool Existe(uint win, out bool falhou)
    {
        falhou = false;
        try { return UserNotificationListener.Current.GetNotification(win) != null; } catch (Exception) { falhou = true; return true; }
    }
    static void Vigia()
    {
        var pulados = new Dictionary<uint, long>();         // o Windows as vezes mostra um numero antes do anterior: voltar neles
        for (int volta = 0; !acabou; volta++)
        {
            foreach (uint w in pulados.Keys.ToList())
                try
                {
                    var n = UserNotificationListener.Current.GetNotification(w);
                    if (n != null) { var o = LeAviso(n); if (o != null) lock (vigia) chegaram.Enqueue(o); pulados.Remove(w); }
                    else if (relogio.ElapsedMilliseconds > pulados[w]) pulados.Remove(w);
                }
                catch (Exception) { }
            uint p; lock (vigia) p = proximo;
            var achados = new HashSet<uint>();
            int longe = volta % 8 == 0 ? ADIANTE : 2;       // quase sempre o aviso novo e o proximo numero
            for (uint k = 0; p > 0 && k < longe; k++)
                try
                {
                    var n = UserNotificationListener.Current.GetNotification(p + k);
                    if (n == null) continue;
                    achados.Add(p + k);
                    var o = LeAviso(n);
                    lock (vigia) { if (o != null) chegaram.Enqueue(o); if (p + k + 1 > proximo) proximo = p + k + 1; }
                    for (uint w = p; w < p + k; w++) if (!achados.Contains(w)) pulados[w] = relogio.ElapsedMilliseconds + 5000;
                    sincronizada = true;
                }
                catch (Exception) { }
            var agora = conferir;
            foreach (uint w in agora)
            {
                long inicio = relogio.ElapsedMilliseconds; bool falhou;
                bool existe = Existe(w, out falhou);
                if (!falhou) lock (vigia)                                               // falha nao vale como prova
                {
                    (existe ? continuam : sairam)[w] = inicio;
                    if (!existe && !saiuEm.ContainsKey(w)) saiuEm[w] = inicio;
                }
            }
            if (agora.Length == 0) lock (vigia) { sairam.Clear(); continuam.Clear(); saiuEm.Clear(); }
            Thread.Sleep(agora.Length > 0 ? 40 : 150);
        }
    }
    static void Chegou(Oficial o, bool antiga)
    {
        if (!conhecidas.Add(o.Win + "|" + o.Quando)) return;
        // Aviso que ja existia quando a ponte ligou pode nao aparecer mais na tela: o robo decide pelo "quando".
        var m = new Mensagem { Id = ++ultimoId, Win = o.Win, Quando = o.Quando, De = o.De, Texto = o.Texto, Nasceu = relogio.ElapsedMilliseconds };
        // Aviso velho ao ligar ja passou pela tela; sem isto ele tomaria o lugar de um novo igual.
        m.SaiuDaTela = antiga && DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - o.Quando > VELHO_MS;
        mensagens.Add(m);
        Diz("t", "msg", "id", m.Id, "win", (long)o.Win, "quando", o.Quando, "de", o.De, "texto", o.Texto, "antiga", antiga);
    }
    static void SegueLista(Foto f, bool primeira)
    {
        foreach (var o in f.Lista.OrderBy(x => x.Quando).ThenBy(x => x.Win)) Chegou(o, primeira);
        var ainda = new HashSet<uint>(f.Lista.Select(x => x.Win));
        // So vale a ausencia numa foto que comecou depois de a mensagem chegar.
        // e, enquanto uma igual espera a prova, o numero que saiu pode ser o dela.
        var esperando = new HashSet<uint>(mensagens.Where(x => x.Fase == Fase.Apertada).SelectMany(x => x.Iguais));
        foreach (var m in mensagens.Where(x => x.Fase < Fase.Apertada && f.Inicio > x.Nasceu + LISTA_ASSENTA_MS && !ainda.Contains(x.Win) && !esperando.Contains(x.Win)).ToList())
        {
            if (m.Fase == Fase.SemResposta) { m.Fase = Fase.Fim; Diz("t", "sumiu", "id", m.Id); }
            else Termina(m, "nao_enviado", "o aviso saiu da lista antes da resposta");
        }
        mensagens.RemoveAll(x => x.Fase == Fase.Fim && f.Inicio > x.Nasceu + LISTA_ASSENTA_MS && !ainda.Contains(x.Win));
    }
    static bool SaidaProva(long aposAperto, bool haMaisNova) { return !haMaisNova || aposAperto <= LOGO_MS; }
    // "Mais nova" num lugar so: pelo numero do Windows, nunca pela ordem de leitura (Id), porque o Windows as vezes mostra um
    // numero antes do anterior. So e certamente mais velha a de numero menor E hora nao posterior; na duvida (numero zero ou
    // repetido, ou numero e hora discordando) conta como mais nova, e a saida tardia vira "incerto". Mesma regra do robo.
    static bool HaMaisNova(Mensagem m, IEnumerable<Mensagem> todas)
    {
        return todas.Any(x => x != m && x.De == m.De && !(x.Win > 0 && m.Win > 0 && x.Win < m.Win && x.Quando <= m.Quando));
    }
#if VENDA
    static bool FaltaContato(string aplicativo, string contato) { return false; }
#else
    static bool FaltaContato(string aplicativo, string contato) { return contato == null && aplicativo.IndexOf("whatsapp", StringComparison.OrdinalIgnoreCase) >= 0; }
#endif
    static void SegueProvas()
    {
        long agora = relogio.ElapsedMilliseconds;
        foreach (var m in mensagens.Where(x => x.Fase == Fase.Apertada).ToList())
        {
            uint saiu = 0; bool aindaLa = false; long aposAperto = 0;
            lock (vigia)
                foreach (uint w in m.Iguais.OrderBy(x => x == m.Win ? 0 : 1))
                {
                    long q;
                    if (saiu == 0 && sairam.TryGetValue(w, out q) && q > m.Apertou)
                    {
                        saiu = w; long primeira;
                        aposAperto = (saiuEm.TryGetValue(w, out primeira) && primeira > m.Apertou ? primeira : q) - m.Apertou;
                    }
                    if (continuam.TryGetValue(w, out q) && q > m.Apertou + PROVA_MS) aindaLa = true;
                }
            // Avisos iguais da mesma pessoa: qualquer um deles que sair prova que ESTA resposta saiu.
            if (saiu != 0 && !SaidaProva(aposAperto, HaMaisNova(m, mensagens)))
                Termina(m, "incerto", "o aviso saiu da lista tarde e ja havia mensagem mais nova");
            else if (saiu != 0)
            {
                var outra = mensagens.FirstOrDefault(x => x != m && x.Win == saiu && x.Fase != Fase.Fim);
                if (outra != null) { uint w = outra.Win; long q = outra.Quando; outra.Win = m.Win; outra.Quando = m.Quando; m.Win = w; m.Quando = q; }    // a irma igual fica com o aviso que sobrou
                Libera(m); Termina(m, "enviado", "");
            }
            else if (aindaLa) Termina(m, "incerto", "o aviso continua na lista do Windows");
            else if (agora - m.Apertou > 4 * PROVA_MS) Termina(m, "incerto", "o Windows nao respondeu");
        }
        var apertados = new HashSet<uint>(mensagens.Where(x => x.Fase == Fase.Apertada).SelectMany(x => x.Iguais));
        foreach (var m in mensagens.Where(x => (x.Fase == Fase.ComResposta || x.Fase == Fase.Escrita) && !apertados.Contains(x.Win)).ToList())
        {
            bool saiu; long q;
            lock (vigia) saiu = sairam.TryGetValue(m.Win, out q) && q > m.Pediu;
            if (saiu) Termina(m, "nao_enviado", "o aviso saiu da lista antes da resposta");
        }
        conferir = apertados.Union(mensagens.Where(x => x.Fase == Fase.ComResposta || x.Fase == Fase.Escrita).Select(x => x.Win)).ToArray();
    }
    static void Libera(Mensagem m) { Usado u; if (m.Aviso != null && usados.TryGetValue(m.Aviso, out u)) u.Liberado = relogio.ElapsedMilliseconds + ASSENTA_MS; }

    // ---------- tela ----------
    static AutomationElement Peca(AutomationElement n, string id) { return n.FindFirst(TreeScope.Descendants, new PropertyCondition(AutomationElement.AutomationIdProperty, id)); }
    static string Texto(AutomationElement n, string id) { var e = Peca(n, id); return e == null ? "" : e.Current.Name.Trim(); }
    // O titulo do aviso na tela se chama "Title" no Windows 11 e "TitleText" no Windows 10; os outros nomes sao os mesmos.
    // Vem de medicao de terceiro (Windows 10 19045): arkenoi/qubes-win-idd-driver, docs/ADR-toasts.md.
    static string Titulo(AutomationElement n) { var t = Texto(n, "Title"); return t != "" ? t : Texto(n, "TitleText"); }
    // limpa = false quando alguma leitura falhou: a ausencia de um aviso nessa volta nao vale.
    static List<NaTela> Avisos(out bool limpa)
    {
        limpa = true;
        var lista = new List<NaTela>();
        IntPtr h = IntPtr.Zero;
        while ((h = FindWindowEx(IntPtr.Zero, h, "Windows.UI.Core.CoreWindow", null)) != IntPtr.Zero)
        {
            if (!IsWindowVisible(h)) continue;
            AutomationElementCollection nos;
            try { nos = AutomationElement.FromHandle(h).FindAll(TreeScope.Descendants, new PropertyCondition(AutomationElement.AutomationIdProperty, "NormalToastView")); }
            catch (Exception) { limpa = false; continue; }
            foreach (AutomationElement n in nos)
                try
                {
                    if (Texto(n, "SenderName") != app) continue;
                    // Com --so, o aviso de outra pessoa para no titulo: o texto dela nem e lido.
                    if (somente != null && Titulo(n) != somente) continue;
                    lista.Add(new NaTela { No = n, Rid = string.Join(".", n.GetRuntimeId()), De = Titulo(n), Texto = Texto(n, "MessageText"), Onde = n.Current.BoundingRectangle });
                }
                catch (Exception) { limpa = false; }
        }
        return lista;
    }
    static void SegueTela(List<NaTela> tela, bool limpa)
    {
        long agora = relogio.ElapsedMilliseconds;
        foreach (var rid in usados.Keys.ToList())
        {
            var u = usados[rid]; var a = tela.FirstOrDefault(x => x.Rid == rid);
            bool outroAviso = a != null && a.De != "" && a.Texto != "" && (a.De != u.De || a.Texto != u.Texto);
            if ((a == null && limpa) || outroAviso || (u.Liberado > 0 && agora > u.Liberado)) usados.Remove(rid);
        }
        var donos = new HashSet<Mensagem>();
        foreach (var a in tela)
        {
            if (usados.ContainsKey(a.Rid)) continue;
            // Entre iguais, o aviso na tela e da mais antiga que ainda nao passou por ela.
            // Quem ja comecou a escrever termina; depois quem ja tem resposta: e a mesma pessoa e o mesmo texto, e a troca de numero se acerta na prova.
            var m = mensagens.Where(x => x.Fase < Fase.Apertada && !x.SaiuDaTela && x.Mesma(a.De, a.Texto) && !donos.Contains(x)).OrderByDescending(x => (int)x.Fase).FirstOrDefault();
            if (m == null) continue;
            if (!m.Apareceu)
            {
                // Se este aviso ja tinha contado para uma igual, passa a contar para esta: a outra ainda espera a vez dela.
                var igual = mensagens.FirstOrDefault(x => x != m && x.Fase < Fase.Apertada && !x.SaiuDaTela && x.Apareceu && x.Mesma(m.De, m.Texto) && !donos.Contains(x));
                if (igual != null) { igual.Apareceu = false; igual.Faltas = 0; }
            }
            donos.Add(m); m.Apareceu = true; m.Faltas = 0;
            if (!m.Avisou && PodeResponder(a)) { m.Avisou = true; Diz("t", "apareceu", "id", m.Id); }
            if (m.Fase == Fase.ComResposta || m.Fase == Fase.Escrita) Avanca(m, a, agora);
        }
        foreach (var rid in ondeEstava.Keys.ToList()) if (!tela.Any(x => x.Rid == rid)) ondeEstava.Remove(rid);
        foreach (var a in tela) ondeEstava[a.Rid] = a.Onde;
        foreach (var m in mensagens.Where(x => x.Fase < Fase.Apertada).ToList())
        {
            if (limpa && m.Apareceu && !donos.Contains(m) && ++m.Faltas >= FALTAS) m.SaiuDaTela = true;
            if (m.Fase == Fase.SemResposta) continue;
            if (m.SaiuDaTela) Termina(m, "nao_enviado", "o aviso saiu da tela antes da resposta");
            else if (!m.Apareceu && agora - m.Pediu > NA_FILA_MS) Termina(m, "nao_enviado", "o aviso nao apareceu na tela");
        }
    }
    static bool PodeResponder(NaTela a)
    {
        try { return Peca(a.No, "Edit") != null && Peca(a.No, "BuddyButton") != null; }
        catch (Exception) { return false; }                 // leitura falhou: a proxima volta tenta
    }
    // Um passo por volta, para a ponte nunca parar de ler enquanto responde. O botao e apertado UMA vez.
    static void Avanca(Mensagem m, NaTela a, long agora)
    {
        try
        {
            if (m.Comecou == 0) m.Comecou = agora;
            bool passou = agora - m.Comecou > ESCRITA_MS;
            var campoNo = Peca(a.No, "Edit"); var botao = Peca(a.No, "BuddyButton");
            if (campoNo == null || botao == null) { if (passou) Termina(m, "nao_enviado", "o aviso nao tem campo de resposta"); return; }
            var campo = (ValuePattern)campoNo.GetCurrentPattern(ValuePattern.Pattern);
            string tem = campo.Current.Value;
            if (passou) { if (tem == m.Resposta) campo.SetValue(""); Termina(m, "nao_enviado", "o aviso nao ficou pronto"); return; }
            if (tem != m.Resposta)
            {
                if (tem != "" && m.Fase == Fase.ComResposta) { Termina(m, "nao_enviado", "alguem esta escrevendo no aviso"); return; }
                campo.SetValue(m.Resposta); m.Campo = campo; m.Fase = Fase.Escrita; return;
            }
            Rect antes;
            bool parado = ondeEstava.TryGetValue(a.Rid, out antes) && antes == a.Onde;
            if (!parado || botao.Current.IsOffscreen || !botao.Current.IsEnabled) return;
            // Uma igual ainda espera a prova dela: o mesmo numero nao pode provar as duas.
            if (mensagens.Any(x => x.Fase == Fase.Apertada && x.Mesma(m.De, m.Texto))) return;
            // So serve de prova quem ESTA na lista agora. Quem ja teve o botao apertado pode sair por causa daquele aperto.
            bool falhou;
            if (!Existe(m.Win, out falhou)) { campo.SetValue(""); Termina(m, "nao_enviado", "o aviso saiu da lista antes da resposta"); return; }
            if (falhou) return;
            var iguais = new HashSet<uint> { m.Win };
            foreach (var x in mensagens.Where(x => x != m && x.Apertou == 0 && x.Mesma(m.De, m.Texto)).ToList())
            {
                bool la = Existe(x.Win, out falhou);
                if (falhou) return;
                if (la) iguais.Add(x.Win);
            }
            var apertar = (InvokePattern)botao.GetCurrentPattern(InvokePattern.Pattern);
            // Ultima conferencia, colada no aperto: mesma pessoa, mesma mensagem, texto inteiro.
            if (campo.Current.Value != m.Resposta || Texto(a.No, "SenderName") != app || Texto(a.No, "MessageText") != m.Texto || Titulo(a.No) != m.De) return;
            m.Iguais = iguais; m.Aviso = a.Rid; m.Apertou = relogio.ElapsedMilliseconds; m.Fase = Fase.Apertada;
            m.ApertouAs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            usados[a.Rid] = new Usado { De = m.De, Texto = m.Texto };
            try { apertar.Invoke(); }                       // daqui em diante so a lista oficial decide
            catch (Exception) { Termina(m, "incerto", "o Windows recusou o aperto"); }
        }
        catch (Exception) { }                               // leitura falhou: a proxima volta tenta, ou o prazo encerra
    }

    // ---------- pedidos do robo ----------
    static void Le()
    {
        var r = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false));
        string linha;
        while ((linha = r.ReadLine()) != null)
        {
            Dictionary<string, object> d = null;
            try { d = json.Deserialize<Dictionary<string, object>>(linha); } catch (Exception) { }
            if (d == null) Diz("t", "erro", "motivo", "linha invalida");
            else lock (entrada) entrada.Enqueue(d);
        }
        acabou = true;
    }
    static void Atende(Dictionary<string, object> d)
    {
        object id, tipo, texto;
        if (!d.TryGetValue("id", out id) || !(id is int) || !d.TryGetValue("t", out tipo)) { Diz("t", "erro", "motivo", "pedido invalido"); return; }
        var m = mensagens.FirstOrDefault(x => x.Id == (int)id);
        // Nunca responde "erro": o robo ainda espera o resultado do "resp", e e ele que vale.
        if ("cancelar".Equals(tipo)) { Cancela(m); return; }
        if (m == null)
        {
            // Aviso que ja saiu da lista: nada sai por este pedido.
            if ((int)id > 0 && (int)id <= ultimoId && "resp".Equals(tipo)) Diz("t", "nao_enviado", "id", id, "motivo", "o aviso nao existe mais");
            else Diz("t", "erro", "id", id, "motivo", "id desconhecido");
            return;
        }
        if (m.Fase != Fase.SemResposta) { Diz("t", "erro", "id", m.Id, "motivo", "ja tratada"); return; }
        if ("ignorar".Equals(tipo)) { m.Fase = Fase.Fim; return; }
        if (!"resp".Equals(tipo) || !d.TryGetValue("texto", out texto) || !(texto is string) || ((string)texto).Trim() == "") { Diz("t", "erro", "id", m.Id, "motivo", "pedido invalido"); return; }
        m.Resposta = Linhas((string)texto); m.Pediu = relogio.ElapsedMilliseconds; m.Fase = Fase.ComResposta;
        if (m.Resposta.Length > TETO) Diz("t", "longo", "id", m.Id, "letras", m.Resposta.Length);
    }

    // Vale ate o aperto do botao. O texto ja escrito no aviso e apagado, para ninguem apertar sem querer.
    static void Cancela(Mensagem m)
    {
        if (m == null || (m.Fase != Fase.ComResposta && m.Fase != Fase.Escrita)) return;
        try { if (m.Campo != null && m.Campo.Current.Value == m.Resposta) m.Campo.SetValue(""); }
        catch (Exception) { }                               // o aviso ja saiu da tela
        Termina(m, "nao_enviado", "cancelado");
    }

    // ---------- teste dos avisos ----------
    // O programa solto so manda aviso com um nome registrado para o usuario (a mesma chave que o kit oficial de avisos usa).
    const string NOSSO_ID = "BarberFlow.Avisos", NOSSO_NOME = "Barber Flow";

    static bool Permitido()
    {
        try { return UserNotificationListener.Current.GetAccessStatus() == UserNotificationListenerAccessStatus.Allowed; }
        catch (Exception) { return false; }
    }

    // O Windows so aceita o pedido de uma linha STA com janela. Ele pode responder sem perguntar nada a pessoa.
    static void Pede()
    {
        var linha = new Thread(() =>
        {
            try
            {
                using (var janela = new System.Windows.Forms.Form())
                using (var passo = new System.Windows.Forms.Timer())
                {
                    janela.Text = NOSSO_NOME; janela.Width = 460; janela.Height = 160; janela.TopMost = true;
                    janela.StartPosition = System.Windows.Forms.FormStartPosition.CenterScreen;
                    janela.Controls.Add(new System.Windows.Forms.Label
                    {
                        Text = "Pedindo ao Windows para o Barber Flow ler os avisos.\nSe o Windows perguntar, responda Sim.",
                        Dock = System.Windows.Forms.DockStyle.Fill,
                        TextAlign = System.Drawing.ContentAlignment.MiddleCenter
                    });
                    Windows.Foundation.IAsyncOperation<UserNotificationListenerAccessStatus> pedido = null;
                    long inicio = 0;
                    janela.Shown += (a, b) =>
                    {
                        try { pedido = UserNotificationListener.Current.RequestAccessAsync(); inicio = relogio.ElapsedMilliseconds; passo.Start(); }
                        catch (Exception) { janela.Close(); }
                    };
                    passo.Interval = 200;
                    passo.Tick += (a, b) =>
                    {
                        if (pedido.Status == Windows.Foundation.AsyncStatus.Started && relogio.ElapsedMilliseconds - inicio < 45000) return;
                        passo.Stop(); janela.Close();
                    };
                    System.Windows.Forms.Application.Run(janela);
                }
            }
            catch (Exception) { }                           // sem janela nao ha pedido: a conferencia seguinte diz o que vale
        }) { IsBackground = true };
        linha.SetApartmentState(ApartmentState.STA);
        linha.Start();
        linha.Join(60000);
    }

    // So olha de quem e o aviso; o texto dos outros programas nunca e lido aqui.
    static bool ENosso(UserNotification n)
    {
        try { return n.AppInfo.AppUserModelId == NOSSO_ID || n.AppInfo.DisplayInfo.DisplayName == NOSSO_NOME; }
        catch (Exception) { return false; }
    }

    static bool ContemCodigo(UserNotification n, string codigo)
    {
        try
        {
            var visual = n.Notification.Visual.GetBinding(KnownNotificationBindings.ToastGeneric);
            return visual != null && visual.GetTextElements().Any(x => x.Text.Trim() == codigo);
        }
        catch (Exception) { return false; }
    }

    static bool LeuDeVolta(string codigo)
    {
        long fim = relogio.ElapsedMilliseconds + 10000;
        do
        {
            try
            {
                long inicio = relogio.ElapsedMilliseconds;
                var op = UserNotificationListener.Current.GetNotificationsAsync(NotificationKinds.Toast);
                while (op.Status == Windows.Foundation.AsyncStatus.Started && relogio.ElapsedMilliseconds - inicio < 5000) Thread.Sleep(20);
                if (op.Status == Windows.Foundation.AsyncStatus.Completed && op.GetResults().Any(n => ENosso(n) && ContemCodigo(n, codigo))) return true;
            }
            catch (Exception) { }
            Thread.Sleep(500);
        }
        while (relogio.ElapsedMilliseconds < fim);
        return false;
    }

    static int Resultado(string resultado, int saiCom) { Diz("t", "teste_avisos", "resultado", resultado); return saiCom; }

    static int TestarAvisos()
    {
        if (!Permitido()) Pede();
        if (!Permitido()) return Resultado("sem_permissao", 3);
        ToastNotifier quem = null; ToastNotification aviso = null;
        var codigo = Guid.NewGuid().ToString("N").Substring(0, 10);
        try
        {
            using (var chave = Microsoft.Win32.Registry.CurrentUser.CreateSubKey(@"Software\Classes\AppUserModelId\" + NOSSO_ID))
                chave.SetValue("DisplayName", NOSSO_NOME);
            var x = new Windows.Data.Xml.Dom.XmlDocument();
            x.LoadXml("<toast><visual><binding template='ToastGeneric'><text>Teste dos avisos</text><text>" + codigo +
                "</text></binding></visual><audio silent='true'/></toast>");
            aviso = new ToastNotification(x) { SuppressPopup = true, ExpirationTime = DateTimeOffset.Now.AddMinutes(2) };
            quem = ToastNotificationManager.CreateToastNotifier(NOSSO_ID);
            quem.Show(aviso);
        }
        catch (Exception) { return Resultado("nao_mandou", 1); }
        bool leu = LeuDeVolta(codigo);
        try { quem.Hide(aviso); } catch (Exception) { }
        try { ToastNotificationManager.History.Clear(NOSSO_ID); } catch (Exception) { }      // so os nossos
        return leu ? Resultado("ok", 0) : Resultado("nao_leu", 1);
    }

    static int ConferirPermissao()
    {
        bool pode = Permitido();
        Diz("t", "permissao", "resultado", pode ? "permitido" : "sem_permissao");
        return pode ? 0 : 3;
    }

    [MTAThread]
    static int Main(string[] args)
    {
        saida = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false));
        if (args.Length == 1 && args[0] == "--testar-avisos") return TestarAvisos();
        if (args.Length == 1 && args[0] == "--conferir-permissao") return ConferirPermissao();
        bool comContato = args.Length == 3 && args[1] == "--so" && args[2].Trim() != "";
        if ((args.Length != 1 && !comContato) || args[0].Trim() == "") { Diz("t", "erro", "motivo", "diga exatamente um nome de aplicativo"); return 2; }
        app = args[0]; somente = comContato ? args[2] : null;
        if (FaltaContato(app, somente)) { Diz("t", "erro", "motivo", "o WhatsApp so com --so <contato de teste>"); return 2; }
        if (UserNotificationListener.Current.GetAccessStatus() != UserNotificationListenerAccessStatus.Allowed) { Diz("t", "sem_permissao"); return 3; }
        new Thread(Le) { IsBackground = true }.Start();
        new Thread(Fotografa) { IsBackground = true }.Start();
        new Thread(Vigia) { IsBackground = true }.Start();
        Foto vista = null;
        long conferiu = relogio.ElapsedMilliseconds;
        while (!acabou)
        {
            if (relogio.ElapsedMilliseconds - conferiu >= PERMISSAO_MS)
            {
                conferiu = relogio.ElapsedMilliseconds;
                bool perdeu = false;
                try { perdeu = UserNotificationListener.Current.GetAccessStatus() != UserNotificationListenerAccessStatus.Allowed; }
                catch (Exception) { }                       // nao deu para perguntar agora: a proxima volta tenta
                if (perdeu) { Diz("t", "sem_permissao"); return 3; }
            }
            var f = foto;
            if (f != null && f != vista) { SegueLista(f, vista == null); if (vista == null) Diz("t", "pronto", "app", app); vista = f; }
            if (vista != null)
                for (; ; )
                {
                    Oficial o;
                    lock (vigia) { if (chegaram.Count == 0) break; o = chegaram.Dequeue(); }
                    Chegou(o, false);
                }
            SegueProvas();
            for (; ; )
            {
                Dictionary<string, object> d;
                lock (entrada) { if (entrada.Count == 0) break; d = entrada.Dequeue(); }
                Atende(d);
            }
            // Ler a tela gasta processador: so quando ha mensagem que ainda pode estar nela.
            if (usados.Count > 0 || mensagens.Any(x => x.Fase < Fase.Apertada && (!x.SaiuDaTela || x.Fase != Fase.SemResposta)))
            {
                bool limpa;
                var tela = Avisos(out limpa);
                SegueTela(tela, limpa);
            }
            Thread.Sleep(PASSO_MS);
        }
        return 0;
    }
}
