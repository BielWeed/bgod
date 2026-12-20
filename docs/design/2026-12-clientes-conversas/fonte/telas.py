# Telas "Clientes + Conversas" e "Trazer dos contatos" -- versao 2 (depois do critico).
# Elenco fixo (o mesmo em todas as telas; nomes inventados). Agora sao 09:10.
#   Andre Souza   (34) 99811-2020  cadastrado por voce, veio 28 nov, robo responde
#   Bruno Lima    (34) 99702-3344  Com voce (voce respondeu as 08:58) -> volta 09:58
#   Felipe Ramos  (34) 99540-1188  Pediu o barbeiro as 09:06 -> volta 10:06
#   Gustavo Reis  sem telefone     Cadastrado pelo robo, escreveu 5 dez, nunca teve horario (o import completa o telefone)
#   Renato Dias   (34) 99360-4410  voce corrigiu a conversa dele (link) -> so volta quando voce devolver
#   Joao Pedro    (34) 99123-4567  horario hoje 09:30
#   Lucas Andrade (34) 99450-7781  O robo nao entendeu (08:51) -> volta 09:51
#   Marcos Silva  (34) 99633-1290  2 conversas neste cliente
#   Rodrigo Alves (34) 99258-6610  Bloqueado, veio 14 out
#   Escreveram e nao sao clientes (3): "+55 34 99877-1203" (09:05), "Thiago" (08:40, Com voce, volta 09:40), "+55 34 99102-7744" (ontem)
#   Bloqueado sem cadastro: "+55 34 98811-0022"
# Contagens: 48 cadastrados, Com voce 6, Bloqueados 3, robo atendendo 5.
from lib import *
D = Doc()
COMVOCE, BLOQ = "6", "3"
def chips_principais(cv=COMVOCE, bl=BLOQ): return [("Todos", None), ("Com você", cv), ("Bloqueados", bl)]

# ---------------------------------------------------------------- componentes
def chips(s, y, items, active):
    """Filtros iguais aos da Agenda: 32 de altura, texto 13. A fileira ROLA de lado: pode passar da borda."""
    fs = s.fs; h = round(32 * fs); x = 24
    for i, (label, count) in enumerate(items):
        lw = tw(label, 13 * fs, 500); cw = tw(count, 13 * fs, 500) if count else 0
        w = round(14 * fs + lw + (6 * fs + cw if count else 0) + 14 * fs)
        on = i == active
        s.rect(x, y, w, h, INK if on else SURF, None if on else LINE, r=h / 2, name="filtro")
        ty = y + (h - 15.2 * fs) / 2
        s.text(x + 14 * fs, ty, label, 13, 500, SURF if on else INK, inside=(x + 6, x + w - 6), rola=True)
        if count:
            s.text(x + 14 * fs + lw + 6 * fs, ty, count, 13, 500, "#B9B4AC" if on else MUTED, inside=(x + 6, x + w - 6), rola=True)
        x += w + 8
    return x - 8

def chave(s, x, y, on, disabled=False):
    if disabled:
        s.rect(x, y, 52, 32, "#EDE9E2", None, r=16, name="chave-travada"); s.ellipse(x + 8, y + 8, 16, 16, "#B9B4AC")
    else:
        s.switch(x, y, on)

def robo_geral(s, y, state, reason=None, txt=None):
    """Cartao compacto do robo de todos (mesma familia da pilula da Hoje). Devolve o y de baixo."""
    fs = s.fs
    if state == "attention":
        h = 96
        s.rect(24, y, 312, h, AMBS, None, r=20, name="robo-geral")
        s.ellipse(40, y + 22, 8, 8, AMB)
        s.text(56, y + 15, reason, 15, 500, INK, w=150, lh=20, maxlines=2)
        bw = 104; bx = 320 - bw
        s.rect(bx, y + 16, bw, 40, SURF, AMBB, r=20, sw=1.5, name="btn-resolver")
        s.text(bx, y + 27, "Resolver", 14, 500, AMBT, w=bw, align="CENTER", maxlines=1)
        s.icon("power", 54, y + 64, 16, ACC, 1.8)
        s.text(76, y + 64, "Desligar o robô", 14, 500, ACC, maxw=200)
        return y + h
    txt = txt or {"on": "Robô ligado · atendendo 5 agora", "off": "Robô desligado para todos", "checking": "Conferindo…"}[state]
    bg, dot = {"on": (SURF, GREEN), "off": (ACCS, ACC), "checking": (SURF, "#B9B4AC")}[state]
    avail = 336 - 8 - 52 - 8 - 50
    n = nlines(txt, 14 * fs, avail, 500)
    h = max(56, round(n * 20 * fs + 28))
    s.rect(24, y, 312, h, bg, LINE if bg == SURF else None, r=min(28, h / 2), name="robo-geral")
    ty = y + (h - n * 20 * fs) / 2
    s.ellipse(38, ty + 10 * fs - 4, 8, 8, dot)  # alinhado com a 1a linha, mesmo com 2 linhas
    s.text(50, ty, txt, 14, 500, INK if state != "checking" else MUTED, w=avail, lh=20, maxlines=n)
    chave(s, 336 - 8 - 52, y + h / 2 - 16, state == "on", disabled=state == "checking")
    return y + h

AVT_TONES = {"n": (AV, AVT), "hoje": (ACCS, ACCD), "bloq": ("#EDE9E2", "#9C978F")}
def avatar(s, x, y, av):
    if av == "?":
        s.ellipse(x, y, 40, 40, AV); s.icon("user", x + 10, y + 10, 20, AVT, 1.7); return
    ini, tone = av if isinstance(av, tuple) else (av, "n")
    bg, fg = AVT_TONES[tone]
    s.ellipse(x, y, 40, 40, bg)
    s.text(x, y + 20 - 8.2 * s.fs, ini, 14, 700, fg, w=40, align="CENTER", maxlines=1)

SELOS = {  # tipo: (icone, cor do icone, cor do texto, peso)
    "barbeiro": ("hand", AMB, AMBT, 500), "naoentendeu": ("help", AMB, AMBT, 500), "duas": ("chats", AMB, AMBT, 500),
    "comvoce": ("clock", MUTED, INK, 500), "bloq": ("ban", MUTED, MUTED, 500), "ok": ("check", OK, OK, 500),
    "aviso": ("alert", AMB, AMBT, 500),
}
def selo_linhas(s, kind, txt, maxw):
    wgt = SELOS[kind][3] if kind in SELOS else 400
    return nlines(txt, 13 * s.fs, maxw - (20 * s.fs if kind in SELOS else 0), wgt)

def selo(s, x, y, kind, txt, maxw):
    if kind in SELOS:
        ic, ci, ct, wgt = SELOS[kind]
        s.icon(ic, x - 1, y - 0.5 + (s.fs - 1) * 2, round(16 * s.fs), ci, 1.8)
        n = selo_linhas(s, kind, txt, maxw)
        if n > 1:  # fonte grande: o selo quebra em 2 linhas e a linha cresce (nunca corta)
            s.text(x + 20 * s.fs, y, txt, 13, wgt, ct, w=round(maxw - 20 * s.fs), lh=17, maxlines=n)
        else:
            s.text(x + 20 * s.fs, y, txt, 13, wgt, ct, maxw=round(maxw - 20 * s.fs))
    else:
        s.text(x, y, txt, 13, 400, MUTED, maxw=round(maxw))

def linha(s, y, av, name, line2, right=None, accent=False, first=False, chevron=True):
    """A linha unica de todas as listas de Clientes (medidas da tela 05 + setinha)."""
    fs = s.fs; end = 296 if chevron else 320
    big = fs >= 1.6 and right  # fonte muito grande: a data desce para uma linha so dela
    nsel = selo_linhas(s, line2[0], line2[1], end - 96)
    h = round(72 + (fs - 1) * 48 + (nsel - 1) * 17 * fs + (20 * fs if big else 0))
    if not first: s.rect(96, y, 240, 1, DIV, name="divisoria")
    avatar(s, 40, y + h / 2 - 20, av)
    rw = tw(right, 13 * fs, 500 if accent else 400) if right and not big else 0
    s.text(96, y + 15 * fs, name, 16, 500, INK, maxw=round(end - 96 - (rw + 12 if rw else 0)))
    selo(s, 96, y + 15 * fs + 23 * fs, line2[0], line2[1], end - 96)
    if big:
        s.text(96, y + 15 * fs + 23 * fs + nsel * 17 * fs + 3 * fs, right, 13, 500 if accent else 400, ACC if accent else MUTED, maxw=end - 96)
    elif right:  # a data sobe para a linha do nome: o selo da 2a linha fica com a largura toda
        s.text(end - 140, y + 17 * fs, right, 13, 500 if accent else 400, ACC if accent else MUTED, w=140, align="RIGHT", maxlines=1)
    if chevron: s.icon("chev", 304, y + h / 2 - 9, 18, FAINT, 1.8)
    return y + h

def linha_cv(s, y, av, name, badge, estado, right, first=False):
    """Linha de Com voce: a mesma linha de sempre + 3a linha com o estado proprio (ate quando)."""
    h = 80
    if not first: s.rect(96, y, 240, 1, DIV, name="divisoria")
    avatar(s, 40, y + h / 2 - 20, av)
    rw = tw(right, 13, 400)
    s.text(96, y + 12, name, 16, 500, INK, maxw=round(296 - 96 - rw - 12))
    s.text(296 - 140, y + 14, right, 13, 400, MUTED, w=140, align="RIGHT", maxlines=1)
    selo(s, 96, y + 35, badge[0], badge[1], 200)
    s.text(96, y + 55, estado, 13, 400, MUTED if not estado.startswith("Só") else INK, maxw=200)
    s.icon("chev", 304, y + h / 2 - 9, 18, FAINT, 1.8)
    return y + h

def fab05(s):
    """Identico a 05-clientes: x152 y648 184x56 r16."""
    s.rect(152, 648, 184, 56, ACC, r=16, name="fab-novo-cliente",
           effects=[{"type": "DROP_SHADOW", "color": col("#7A341633"), "offset": {"x": 0, "y": 4}, "radius": 12, "visible": True}])
    s.icon("plus", 172, 667, 18, SURF, 2.2)
    s.text(204, 666, "Novo cliente", 16, 500, SURF, maxw=120)

def link_contatos(s, y, label="Trazer dos contatos"):
    w = tw(label, 14, 500) + 26
    s.icon("contacts", 336 - w, y - 1, 18, ACC, 1.8)
    s.text(336 - w + 26, y, label, 14, 500, ACC)

def aviso_baixo(s, y, msg, acao=None):
    aw = tw(acao, 14, 500) if acao else 0
    mw = round(280 - (aw + 20 if acao else 0)); n = nlines(msg, 14, mw)
    s.rect(24, y, 312, 52 + 20 * (n - 1), INK, r=12, name="aviso-retorno")
    s.text(40, y + 17, msg, 14, 400, SURF, w=mw, lh=20, maxlines=n)
    if acao: s.text(320 - aw, y + 17, acao, 14, 500, "#F7E7DE")

def botao(s, x, y, w, label, style, h=48, icon=None):
    fill, stroke, tc = {"filled": (ACC, None, SURF), "outline": (SURF, LINE, INK), "soft": (ACCS, None, ACCD),
                        "red": (SURF, RED, RED), "disabled": ("#EDE9E2", None, "#9C978F"), "redfill": (RED, None, SURF)}[style]
    s.rect(x, y, w, h, fill, stroke, r=h / 2 if h <= 48 else 16, sw=1.5 if style == "red" else 1, name="botao-" + style)
    if icon:
        lw = tw(label, 15, 500) + 26; x0 = x + (w - lw) / 2
        s.icon(icon, x0, y + (h - 18) / 2, 18, tc, 1.9)
        s.text(x0 + 26, y + (h - 17.5) / 2, label, 15, 500, tc, inside=(x + 4, x + w - 4))
    else:
        s.text(x, y + (h - 17.5) / 2, label, 15, 500, tc, w=w, align="CENTER", maxlines=1)

def topo_clientes(s, robot="on", chip=0, reason=None, cv=COMVOCE, bl=BLOQ, busca=None, placeholder="Buscar por nome ou telefone", com_link=True):
    s.statusbar(); s.tabheader("48 CADASTRADOS", "Clientes")
    y = robo_geral(s, 120, robot, reason) + 12
    s.search(y, value=busca, placeholder=placeholder); y += 60
    chips(s, y, chips_principais(cv, bl), chip); y += 44
    if com_link: link_contatos(s, y); y += 24
    return y

def lista_todos(s, y, rows):
    s.card(y, 72 * len(rows) + 0)
    for i, r in enumerate(rows):
        linha(s, y + 72 * i, *r, first=(i == 0)) if not isinstance(r, dict) else None
    return y + 72 * len(rows)

ROW = {
    "novo": ("?", "+55 34 99877-1203", ("plain", "Escreveu há 5 min · não é cliente"), "09:05"),
    "thiago": ("?", "Thiago", ("comvoce", "Com você · volta 09:40"), "08:40"),
    "desc3": ("?", "+55 34 99102-7744", ("plain", "Escreveu ontem · não é cliente")),
    "andre": ("AS", "André Souza", ("plain", "(34) 99811-2020"), "Veio 28 nov"),
    "bruno": ("BL", "Bruno Lima", ("comvoce", "Com você · volta 09:58"), "Veio 3 dez"),
    "felipe": ("FR", "Felipe Ramos", ("barbeiro", "Pediu o barbeiro"), "Veio 21 nov"),
    "gustavo": ("GR", "Gustavo Reis", ("plain", "Cadastrado pelo robô"), "Escreveu 5 dez"),
    "joao": (("JP", "hoje"), "João Pedro", ("plain", "(34) 99123-4567"), "Hoje, 09:30", True),
    "lucas": ("LA", "Lucas Andrade", ("naoentendeu", "O robô não entendeu"), "08:51"),
    "marcos": ("MS", "Marcos Silva", ("duas", "2 conversas neste cliente"), "Ontem"),
    "rodrigo": (("RA", "bloq"), "Rodrigo Alves", ("bloq", "Bloqueado"), "Veio 14 out"),
}
def rows(*keys): return [ROW[k] for k in keys]

FOLGA_FAB = 640  # a lista desenhada termina antes do botao Novo cliente (648): folga no fim da lista
def tela_lista(name, c, r, robot="on", reason=None, keys=("novo", "andre", "bruno", "felipe", "gustavo", "joao"), ver_todos=(1, 3), cv=COMVOCE, bl=BLOQ, troca=None, sem_fab=False):
    s = Screen(D, name, c, r)
    y = topo_clientes(s, robot, reason=reason, cv=cv, bl=bl)
    caber = (FOLGA_FAB - y - (48 if ver_todos else 0)) // 72
    keys = list(keys)[:max(ver_todos[0] if ver_todos else 0, int(caber))]
    if troca: keys = [troca.get(k, k) for k in keys]
    if ver_todos:
        n_new = ver_todos[0]
        s.card(y, 72 * len(keys) + 48)
        for i, k in enumerate(keys[:n_new]): linha(s, y + 72 * i, *(ROW[k] if isinstance(k, str) else k), first=(i == 0))
        yv = y + 72 * n_new
        s.rect(96, yv, 240, 1, DIV)
        s.text(96, yv + 15, f"Ver todos que escreveram ({ver_todos[1]})", 14, 500, ACC, maxw=200)
        s.icon("chev", 304, yv + 15, 18, ACC, 1.8)
        y2 = yv + 48
        for i, k in enumerate(keys[n_new:]): linha(s, y2 + 72 * i, *(ROW[k] if isinstance(k, str) else k), first=(i == 0))
    else:
        lista_todos(s, y, [ROW[k] if isinstance(k, str) else k for k in keys])
    if not sem_fab: fab05(s)
    s.nav()
    return s

# ---------------------------------------------------------------- linha 0: Clientes (Todos)
tela_lista("01-clientes", 0, 0)
tela_lista("01b-clientes-robo-desligado", 1, 0, robot="off")
tela_lista("01c-clientes-robo-falta-passo", 2, 0, robot="attention", reason="Falta liberar as notificações")
tela_lista("01d-clientes-robo-conferindo", 3, 0, robot="checking")

s = Screen(D, "01e-clientes-vazio", 4, 0)
s.statusbar(); s.tabheader("NENHUM CADASTRADO", "Clientes")
robo_geral(s, 120, "on", txt="Robô ligado")
chips(s, 188, [("Todos", None), ("Com você", None), ("Bloqueados", "2")], 0)  # filtros ficam: ha 2 bloqueados
s.ellipse(148, 260, 64, 64, ACCS); s.icon("contacts", 164, 276, 32, ACCD, 1.8)
s.text(24, 344, "Nenhum cliente ainda", 20, 700, INK, w=312, align="CENTER", maxlines=1)
s.text(40, 378, "Traga os clientes dos contatos do celular. Quem escrever no WhatsApp, o robô cadastra sozinho.", 15, 400, MUTED, w=280, align="CENTER", lh=22, maxlines=3)
s.rect(24, 464, 312, 56, ACC, r=16, name="botao-principal")
s.icon("contacts", 104, 483, 18, SURF, 1.9); s.text(130, 482, "Trazer dos contatos", 16, 500, SURF, maxw=170)
botao(s, 24, 532, 312, "Cadastrar à mão", "outline", icon="plus")
s.nav()

# ---------------------------------------------------------------- linha 1: Com voce / Bloqueados / estados
s = Screen(D, "02-clientes-com-voce", 0, 1)
y = topo_clientes(s, chip=1, placeholder="Buscar em Com você", com_link=False)
# ordem: pediu o barbeiro; depois quem NAO volta sozinho; depois quem volta mais cedo (Lucas 09:51 e Bruno 09:58 vem ao rolar)
CV = [("FR", "Felipe Ramos", ("barbeiro", "Pediu o barbeiro"), "Volta sozinho às 10:06", "09:06"),
      ("MS", "Marcos Silva", ("duas", "2 conversas neste cliente"), "Resolva em Corrigir", "Ontem"),
      ("RD", "Renato Dias", ("comvoce", "Você corrigiu a conversa"), "Só volta quando você devolver", "08:20"),
      ("?", "Thiago", ("comvoce", "Você respondeu"), "Volta sozinho às 09:40", "08:40")]
s.card(y, 80 * len(CV))
for i, r in enumerate(CV): linha_cv(s, y + 80 * i, *r, first=(i == 0))
fab05(s); s.nav()

s = Screen(D, "02b-clientes-esperando-barbeiro", 1, 1)
s.statusbar(); s.tabheader("48 CADASTRADOS", "Clientes")
robo_geral(s, 120, "on")
s.rect(24, 188, 312, 168, AMBS, AMBB, r=16, sw=1.5, name="esperando-barbeiro")
s.icon("hand", 40, 203, 20, AMBT, 1.9)
s.text(68, 204, "Esperando o barbeiro (1)", 17, 700, ACCD, maxw=250)
s.text(40, 232, "Pediram para falar com uma pessoa. Sem resposta, o robô volta sozinho em 1 hora.", 13, 400, "#5A4A3A", w=280, lh=18, maxlines=2)
s.rect(40, 280, 280, 64, SURF, r=12)
s.text(56, 291, "Felipe Ramos", 16, 500, INK, maxw=120)
s.text(56, 314, "Pediu às 09:06", 13, 400, MUTED, maxw=120)
x0 = 304 - 140; botao(s, x0, 292, 140, "Devolver ao robô", "soft", h=40)
s.search(372)
chips(s, 432, chips_principais(), 0)
link_contatos(s, 476)
s.card(500, 144)
linha(s, 500, *ROW["novo"], first=True); linha(s, 572, *ROW["andre"])
fab05(s); s.nav()

s = Screen(D, "02c-com-voce-vazio", 2, 1)
y = topo_clientes(s, chip=1, cv=None, placeholder="Buscar em Com você", com_link=False)
s.icon("check", 156, y + 40, 48, OK, 2.2)
s.text(24, y + 108, "Ninguém esperando você", 18, 700, INK, w=312, align="CENTER", maxlines=1)
s.text(48, y + 138, "O robô está cuidando de todas as conversas.", 14, 400, MUTED, w=264, align="CENTER", lh=20, maxlines=2)
fab05(s); s.nav()

s = Screen(D, "02d-erro-ao-carregar", 3, 1)
y = topo_clientes(s, com_link=False, cv=None, bl=None)
s.card(y, 176)
s.icon("alert", 40, y + 22, 22, AMB, 1.9)
s.text(72, y + 22, "Não deu para carregar agora", 16, 500, INK, maxw=248)
s.text(72, y + 48, "Nada foi apagado. Seus clientes continuam guardados.", 14, 400, MUTED, w=248, lh=20, maxlines=2)
botao(s, 72, y + 104, 180, "Tentar de novo", "outline", icon="refresh")
fab05(s); s.nav()

s = Screen(D, "03-clientes-bloqueados", 4, 1)
y = topo_clientes(s, chip=2, placeholder="Buscar em Bloqueados", com_link=False)
s.text(24, y - 2, "O robô não responde estas pessoas.", 13, 400, MUTED, maxw=312)
y += 26
s.card(y, 216)
linha(s, y, ("DG", "bloq"), "Distribuidora Gelo", ("plain", "Trazido dos contatos"), first=True)
linha(s, y + 72, ("RA", "bloq"), "Rodrigo Alves", ("plain", "(34) 99258-6610"), "Veio 14 out")
linha(s, y + 144, "?", "+55 34 98811-0022", ("plain", "Escreveu ontem · não é cliente"))
link_contatos(s, y + 232, "Bloquear dos contatos")
fab05(s); s.nav()

# ---------------------------------------------------------------- linha 2: mais estados da lista
s = Screen(D, "03b-bloqueados-vazio", 0, 2)
y = topo_clientes(s, chip=2, bl=None, placeholder="Buscar em Bloqueados", com_link=False)
s.icon("ban", 156, y + 34, 48, FAINT, 1.6)
s.text(24, y + 102, "Ninguém bloqueado", 18, 700, INK, w=312, align="CENTER", maxlines=1)
s.text(48, y + 132, "Bloqueie quem não é cliente, como fornecedor ou família. O robô não responde essas pessoas.", 14, 400, MUTED, w=264, align="CENTER", lh=20, maxlines=3)
botao(s, 64, y + 212, 232, "Bloquear dos contatos", "outline", icon="contacts")
fab05(s); s.nav()

s = Screen(D, "03c-busca-em-todos", 1, 2)
y = topo_clientes(s, busca="Ro", com_link=False)
s.text(24, y - 2, "2 resultados em Todos", 13, 400, MUTED, maxw=312)
y += 24
s.card(y, 144)
linha(s, y, *ROW["rodrigo"], first=True)
linha(s, y + 72, "RN", "Rogério Nunes", ("plain", "(34) 99317-5520"), "Veio 2 dez")
fab05(s); s.nav()

s = tela_lista("03d-aviso-depois-de-bloquear", 2, 2, cv="5", bl="4", troca={"bruno": (("BL", "bloq"), "Bruno Lima", ("bloq", "Bloqueado"), "Veio 3 dez")}, sem_fab=True)
aviso_baixo(s, 652, "Bruno Lima bloqueado.", "Desfazer")

# ---------------------------------------------------------------- detalhe (folha sobre a lista)
STATUS = {
    "comvoce": ("clock", MUTED, "Com você — robô pausado", "Você respondeu no WhatsApp, então o robô parou. Ele volta sozinho às 09:58."),
    "barbeiro": ("hand", AMB, "Pediu o barbeiro", "O robô parou e espera você. Se ninguém responder, ele volta sozinho às 10:06."),
    "responde": ("dot", GREEN, "Respondendo", "O robô responde esta pessoa sozinho."),
    "responde_novo": ("dot", GREEN, "Respondendo", "Na próxima mensagem, o robô pergunta o nome e cadastra."),
    "espera": ("dot", FAINT, "Ainda não escreveu", "O robô responde quando ele escrever pela primeira vez."),
    "bloq": ("ban", MUTED, "Bloqueado", "O robô não responde esta pessoa. Se desbloquear, ele volta a responder na próxima mensagem."),
    "off": ("dot", OFF, "Robô desligado para todos", "Ligue no topo de Clientes. Enquanto estiver desligado, ninguém recebe resposta."),
    "duas": ("chats", AMB, "2 conversas neste cliente", "Para ninguém ver o horário de outra pessoa, o robô parou nas duas. Toque em Corrigir na conversa que não é dele."),
    "comvoce_novo": ("clock", MUTED, "Com você — robô pausado", "Você respondeu no WhatsApp. O robô volta sozinho às 09:40."),
}

def detalhe_conteudo(s, ys, d):
    s.text(24, ys + 36, d["name"], 24, 700, INK, maxw=196 if d.get("editar", True) else 312)
    if d.get("editar", True):
        s.rect(236, ys + 32, 100, 40, SURF, LINE, r=20, name="btn-editar")
        s.icon("pencil", 254, ys + 43, 18, INK, 1.8); s.text(278, ys + 43, "Editar", 14, 500, INK, inside=(236, 336))
    y = ys + 74
    for ln in d["sub"]:
        s.text(24, y, ln, 14, 400, MUTED, maxw=312); y += 22
    y += 14; s.rect(24, y, 312, 1, DIV); y += 20
    s.text(24, y, "ROBÔ PARA ESTA PESSOA", 12, 500, MUTED, ls=1); y += 26
    ic, c, title, desc = STATUS[d["status"]]
    if ic == "dot": s.ellipse(28, y + 5, 9, 9, c)
    else: s.icon(ic, 23, y, 19, c, 1.9)
    s.text(52, y, title, 16, 500, INK, maxw=284); y += 26
    if desc:
        n = nlines(desc, 14, 284)
        s.text(52, y, desc, 14, 400, MUTED, w=284, lh=20, maxlines=n); y += 20 * n
    y += 16
    for label, style, icon in d.get("botoes", []):
        botao(s, 24, y, 312, label, style, icon=icon); y += 60
    wa = d.get("wa")
    if wa:
        y += 4; s.rect(24, y, 312, 1, DIV); y += 20
        s.text(24, y, "NO WHATSAPP", 12, 500, MUTED, ls=1); y += 24
        if wa[0] == "duas":
            for nome in wa[1]:
                s.text(24, y, f"Aparece como “{nome}”", 15, 400, INK, maxw=220)
                s.text(256, y, "Corrigir", 15, 500, ACC, w=80, align="RIGHT", maxlines=1); y += 32
            y -= 8
        elif wa[0] == "visto":
            s.text(24, y, f"Aparece como “{wa[1]}”", 15, 400, INK, maxw=220)
            s.text(256, y, "Corrigir", 15, 500, ACC, w=80, align="RIGHT", maxlines=1); y += 24
        else:  # ainda nao escreveu: nome no app x nome no WhatsApp
            for lab, val in (("Nome no app", wa[1]), ("Nome no WhatsApp", wa[2])):
                s.text(24, y, lab, 13, 400, MUTED, maxw=120)
                s.text(150, y - 1, val, 15, 500, INK, w=186, align="RIGHT", maxlines=1); y += 28
            n = nlines(wa[3], 13, 312)
            s.text(24, y + 2, wa[3], 13, 400, MUTED, w=312, lh=18, maxlines=n); y += 18 * n + 4
    return y

def detalhe(name, c, r, d, fundo="on", fundo_keys=None):
    tmp = Screen(Doc(), "tmp", 0)
    end = detalhe_conteudo(tmp, 0, d)
    ys = round(800 - end - 32)
    assert ys >= 60, (name, ys)
    s = tela_lista(name, c, r, robot=fundo) if fundo_keys is None else tela_lista(name, c, r, robot=fundo, keys=fundo_keys)
    s.scrim(); s.sheet(ys)
    detalhe_conteudo(s, ys, d)
    return s, ys

DEV = ("Devolver ao robô", "soft", "refresh"); BLQ = ("Bloquear", "red", "ban"); DESB = ("Desbloquear", "outline", None)
detalhe("04-detalhe-com-voce", 3, 2, dict(name="Bruno Lima", sub=["(34) 99702-3344 · Cadastrado por você", "Última visita 3 dez"],
        status="comvoce", botoes=[DEV, BLQ], wa=("visto", "Bruno Lima")))
detalhe("04b-detalhe-robo-responde", 4, 2, dict(name="André Souza", sub=["(34) 99811-2020 · Cadastrado por você", "Última visita 28 nov"],
        status="responde", botoes=[BLQ], wa=("visto", "André Souza")))
detalhe("04c-detalhe-ainda-nao-escreveu", 0, 3, dict(name="Diego Costa", sub=["(34) 99654-7788 · Trazido dos contatos", "Ainda não veio"],
        status="espera", botoes=[BLQ],
        wa=("espera", "Diego Costa", "Diego Costa", "O robô reconhece pelo nome dos contatos do celular. Mudou o nome de alguém nos contatos? Abra Clientes uma vez para o robô aprender o nome novo.")))
detalhe("04d-detalhe-bloqueado", 1, 3, dict(name="Rodrigo Alves", sub=["(34) 99258-6610 · Cadastrado por você", "Última visita 14 out"],
        status="bloq", botoes=[DESB], wa=("visto", "Rodrigo Alves")))
detalhe("04e-detalhe-robo-desligado", 2, 3, dict(name="André Souza", sub=["(34) 99811-2020 · Cadastrado por você", "Última visita 28 nov"],
        status="off", botoes=[BLQ], wa=("visto", "André Souza")), fundo="off")
detalhe("04f-detalhe-pediu-barbeiro", 3, 3, dict(name="Felipe Ramos", sub=["(34) 99540-1188 · Cadastrado por você", "Última visita 21 nov"],
        status="barbeiro", botoes=[DEV, BLQ], wa=("visto", "Felipe Ramos")))

# 04g editar: fim do formulario com "Remover cliente" (so para quem NUNCA teve horario)
def editar(name, c, r, nome, tel, ys=300):
    s = tela_lista(name, c, r)
    s.scrim(); s.sheet(ys)
    s.text(24, ys + 36, "Editar cliente", 22, 700, INK, maxw=312)
    for i, (lab, val) in enumerate((("Nome", nome), ("Telefone", tel))):
        y = ys + 84 + i * 76
        s.rect(24, y, 312, 56, SURF, "#CFC7BA", r=12, name="campo")
        s.rect(36, y - 8, tw(lab, 12, 500) + 8, 14, SURF)
        s.text(40, y - 8, lab, 12, 500, MUTED)
        s.text(40, y + 18, val or "Sem telefone", 16, 400, INK if val else FAINT, maxw=280)
    y = ys + 244
    s.icon("info", 24, y, 18, MUTED, 1.8)
    s.text(52, y, f"No WhatsApp aparece como “{nome}”. Mudar o nome aqui não muda isso: o robô continua reconhecendo.", 13, 400, MUTED, w=284, lh=18, maxlines=3)
    s.rect(24, ys + 316, 312, 56, ACC, r=16); s.text(24, ys + 334, "Salvar cliente", 16, 500, SURF, w=312, align="CENTER", maxlines=1)
    s.textbutton(ys + 388, "Remover cliente", RED)
    s.text(24, ys + 438, "Só dá para remover quem nunca teve horário.", 12, 400, MUTED, w=312, align="CENTER", maxlines=1)
    return s
editar("04g-editar-remover-cliente", 4, 3, "Gustavo Reis", None)

# ---------------------------------------------------------------- linha 4: confirmacoes e correcoes
def dialogo(s, y, title, body, cancel, ok, ok_fill):
    s.scrim("8C")
    lines = nlines(body, 15, 272)
    tl = nlines(title, 20, 272, 700)
    h = 24 + 26 * tl + 12 + 22 * lines + 24 + 48 + 24
    s.rect(24, y, 312, h, SURF, r=24, name="dialogo")
    s.text(44, y + 24, title, 20, 700, INK, w=272, lh=26, maxlines=tl)
    s.text(44, y + 24 + 26 * tl + 12, body, 15, 400, MUTED, w=272, lh=22, maxlines=lines)
    by = y + 24 + 26 * tl + 12 + 22 * lines + 24
    if max(tw(cancel, 15, 500), tw(ok, 15, 500)) > 112:  # empilha: cada botao com a largura toda
        s.rect(24, y, 312, h + 60, SURF, r=24, name="dialogo")
        s.text(44, y + 24, title, 20, 700, INK, w=272, lh=26, maxlines=tl)
        s.text(44, y + 24 + 26 * tl + 12, body, 15, 400, MUTED, w=272, lh=22, maxlines=lines)
        s.rect(44, by, 272, 48, SURF, LINE, r=24); s.text(44, by + 15, cancel, 15, 500, INK, w=272, align="CENTER", maxlines=1)
        s.rect(44, by + 60, 272, 48, ok_fill, r=24); s.text(44, by + 75, ok, 15, 500, SURF, w=272, align="CENTER", maxlines=1)
        return
    s.rect(44, by, 130, 48, SURF, LINE, r=24); s.text(44, by + 15, cancel, 15, 500, INK, w=130, align="CENTER", maxlines=1)
    s.rect(186, by, 130, 48, ok_fill, r=24); s.text(186, by + 15, ok, 15, 500, SURF, w=130, align="CENTER", maxlines=1)

s, _ = detalhe("05-confirmar-bloquear", 0, 4, dict(name="Bruno Lima", sub=["(34) 99702-3344 · Cadastrado por você", "Última visita 3 dez"],
        status="comvoce", botoes=[DEV, BLQ], wa=("visto", "Bruno Lima")))
dialogo(s, 280, "Bloquear Bruno Lima?", "O robô não vai mais responder essa pessoa. Você pode desbloquear depois.", "Cancelar", "Bloquear", RED)

s = editar("04h-confirmar-remover", 0, 8, "Gustavo Reis", None)
dialogo(s, 250, "Remover Gustavo Reis?", "Ele sai de Clientes. Se escrever de novo, volta a aparecer como “não é cliente” e o robô pergunta o nome.", "Cancelar", "Remover", RED)
s = editar("04i-remover-recusado", 1, 8, "Bruno Lima", "(34) 99702-3344", ys=260)
aviso_baixo(s, 716, "Tem horários no histórico. Não dá para remover.")

s = tela_lista("05b-confirmar-desligar-robo", 1, 4)
dialogo(s, 270, "Desligar o robô para todos?", "Ninguém recebe resposta do robô até você ligar de novo. Para parar só uma pessoa, toque nela na lista.", "Cancelar", "Desligar", ACC)

detalhe("06-detalhe-nao-cadastrado", 2, 4, dict(name="+55 34 99877-1203", editar=False, sub=["Escreveu há 5 min · não é cliente"],
        status="responde_novo", botoes=[("É um cliente que já tenho", "outline", "user"), BLQ]))
detalhe("06c-detalhe-com-voce-nao-cliente", 4, 4, dict(name="Thiago", editar=False, sub=["Escreveu às 08:40 · não é cliente"],
        status="comvoce_novo", botoes=[DEV, ("É um cliente que já tenho", "outline", "user"), BLQ]))

detalhe("06a-detalhe-duas-conversas", 4, 7, dict(name="Marcos Silva", sub=["(34) 99633-1290 · Cadastrado por você", "Última visita 30 nov"],
        status="duas", botoes=[BLQ], wa=("duas", ["Marcos", "Marcos Silva"])))

# 06b corrigir: o MESMO painel troca de conteudo (nao abre outro por cima)
s = tela_lista("06b-corrigir-conversa", 3, 4)
s.scrim(); ys = 426; s.sheet(ys)
s.icon("back", 24, ys + 36, 24, INK, 2)
s.text(64, ys + 35, "Corrigir conversa", 20, 700, INK, maxw=272)
s.text(24, ys + 80, "Marcos Silva tem 2 conversas no WhatsApp. Para ninguém ver o horário de outra pessoa, o robô parou nas duas.", 14, 400, MUTED, w=312, lh=20, maxlines=3)
s.text(24, ys + 164, "ESTA CONVERSA APARECE COMO “MARCOS”", 12, 500, MUTED, ls=1, maxw=312)
for i, (ic, t1, t2) in enumerate([("swap", "É outro cliente", "Escolher o cliente certo"), ("unlink", "Separar de Marcos Silva", "O robô pergunta o nome de novo")]):
    y = ys + 186 + i * 76
    if i: s.rect(80, y, 256, 1, DIV)
    s.ellipse(24, y + 16, 44, 44, AV); s.icon(ic, 35, y + 27, 22, AVT, 1.9)
    s.text(84, y + 17, t1, 16, 500, INK, maxw=210); s.text(84, y + 40, t2, 13, 400, MUTED, maxw=210)
    s.icon("chev", 310, y + 29, 18, FAINT, 1.8)

# ---------------------------------------------------------------- linha 5: trazer dos contatos
def explicacao(name, c, r, titulo, sub, bullets):
    s = Screen(D, name, c, r); s.statusbar(); s.pushheader(None)
    tl = 1 if tw(titulo, 28, 700) <= 310 else 2
    s.text(24, 96, titulo, 28, 700, INK, w=312, lh=34, maxlines=tl)
    n = nlines(sub, 15, 312)
    ysub = 96 + 34 * tl + 14
    s.text(24, ysub, sub, 15, 400, MUTED, w=312, lh=22, maxlines=n)
    y = ysub + 22 * n + 36
    for ic, t1, t2 in bullets:
        s.ellipse(24, y, 44, 44, ACCS); s.icon(ic, 34, y + 10, 24, ACCD, 1.8)
        n1 = nlines(t1, 16, 252, 500)
        s.text(84, y + 2, t1, 16, 500, INK, w=252, lh=21, maxlines=n1)
        s.text(84, y + 4 + 21 * n1, t2, 14, 400, MUTED, w=252, lh=20, maxlines=2)
        y += 76 + (21 if n1 > 1 else 0)
    s.text(24, 628, "O Android vai perguntar. Toque em Permitir.", 13, 400, MUTED, w=312, align="CENTER", maxlines=1)
    s.bigbutton(656, "Continuar")
    s.textbutton(722, "Agora não")
B_ESC = ("userplus", "Você escolhe cada pessoa", "Nada entra sozinho.")
B_BLQ = ("ban", "Bloqueie antes de escreverem", "Fornecedor, família, amigos.")
B_GRD = ("lock", "Só quem você escolher fica guardado no app", "O resto continua só nos contatos do celular.")
explicacao("07-importar-explicacao", 0, 5, "Trazer clientes dos contatos", "Escolha quem vira cliente e quem o robô nunca responde.", [B_ESC, B_BLQ, B_GRD])
explicacao("07b-importar-explicacao-bloquear", 1, 5, "Bloquear contatos", "Marque quem o robô nunca deve responder, mesmo antes de escrever.", [B_BLQ, B_ESC, B_GRD])

s = Screen(D, "08-permissao-negada", 2, 5); s.statusbar(); s.pushheader(None)
s.ellipse(24, 96, 56, 56, AV); s.icon("contacts", 38, 110, 28, AVT, 1.8)
s.text(24, 176, "Sem acesso aos contatos", 28, 700, INK, w=312, lh=34, maxlines=2)
s.text(24, 258, "Tudo bem. Para escolher pelos contatos, o Android precisa da sua permissão. Ele ainda deixa perguntar de novo.", 15, 400, MUTED, w=312, lh=22, maxlines=3)
s.text(24, 342, "Prefere não liberar? Dá para cadastrar à mão em Novo cliente.", 15, 400, MUTED, w=312, lh=22, maxlines=2)
s.bigbutton(656, "Tentar de novo")
s.textbutton(722, "Agora não")

s = Screen(D, "08b-permissao-negada-de-vez", 3, 5); s.statusbar(); s.pushheader(None)
s.ellipse(24, 96, 56, 56, AV); s.icon("gear", 38, 110, 28, AVT, 1.6)
s.text(24, 176, "Libere nas configurações", 28, 700, INK, w=312, lh=34, maxlines=2)
s.text(24, 258, "O Android não pergunta mais. Faça assim:", 15, 400, MUTED, maxw=312)
for i, t in enumerate(["Toque em Abrir configurações", "Toque em Permissões", "Toque em Contatos", "Escolha Permitir"]):
    y = 298 + i * 52
    s.ellipse(24, y, 32, 32, ACCS); s.text(24, y + 7, str(i + 1), 15, 700, ACCD, w=32, align="CENTER", maxlines=1)
    s.text(72, y + 6, t, 16, 500, INK, maxw=264)
s.rect(24, 520, 312, 64, SURF, LINE, r=16)
s.icon("check", 40, 542, 20, OK, 2.2)
s.text(72, 532, "Ao voltar para o app, a lista de contatos abre sozinha.", 14, 400, INK, w=248, lh=20, maxlines=2)
s.bigbutton(656, "Abrir configurações")
s.textbutton(722, "Agora não")

def topo_importar(s, value=None, chips_items=None, active=0, sub="212 contatos. Escolha só quem importa."):
    s.statusbar(); s.pushheader("Contatos do celular")
    s.text(24, 88, sub, 13, 400, MUTED, maxw=312)
    s.search(112, value=value, placeholder="Buscar nos contatos")
    chips(s, 172, chips_items or [("Todos", "212"), ("Já conversaram", "14"), ("Escolhidos", "4")], active)

def fit(t, size, weight, maxw):
    if tw(t, size, weight) <= maxw * 0.97: return t
    while t and tw(t + "…", size, weight) > maxw * 0.97: t = t[:-1]
    return t.rstrip() + "…"

def segmentado(s, y, escolha, h=36):
    x = 184; w = 68
    for i, (lab, key) in enumerate((("Cliente", "c"), ("Bloquear", "b"))):
        xi = x + i * w; on = escolha == key
        radii = [h / 2, 0, 0, h / 2] if i == 0 else [0, h / 2, h / 2, 0]
        if key == "b" and escolha == "c-only": fill, stroke, tc = "#F1EDE6", "#E9E4DC", "#B9B4AC"
        elif on and key == "c": fill, stroke, tc = INK, INK, SURF
        elif on and key == "b": fill, stroke, tc = "#F9DEDC", RED, RED
        else: fill, stroke, tc = SURF, "#CFC7BA", MUTED
        s.rect(xi, y, w, h, fill, stroke, r=0, radii=radii, sw=1.5 if on and key == "b" else 1, name="seg-" + key)
        s.text(xi, y + (h - 15.2) / 2, lab, 13, 500, tc, w=w, align="CENTER", maxlines=1)

def linha_contato(s, y, name, line2, escolha=None, first=False, right=None):
    if not first: s.rect(24, y, 312, 1, DIV)
    mw = {None: 132, "ja": 150, "zap": 280}[right]
    s.text(40, y + 15, fit(name, 16, 500, mw), 16, 500, INK if escolha != "ja" else MUTED, maxw=mw)
    selo(s, 40, y + 38, line2[0], line2[1], mw)
    if right == "ja":
        s.text(196, y + 28, "Já é cliente", 13, 500, MUTED, w=124, align="RIGHT", maxlines=1)
    elif right is None:
        segmentado(s, y + 18, escolha)

def rodape_importar(s, txt, style):
    s.rect(0, 656, 360, 144, SURF); s.rect(0, 656, 360, 1, LINE)
    s.text(24, 674, txt, 14, 500, INK if style != "disabled" else MUTED, maxw=312)
    s.bigbutton(708, "Salvar escolhas", style)

s = Screen(D, "09-importar-lista", 4, 5); topo_importar(s)
s.card(216, 432)
linha_contato(s, 216, "André Souza", ("plain", "(34) 99811-2020"), "ja", first=True, right="ja")
linha_contato(s, 288, "Carlos Mendes", ("plain", "(34) 99321-4455"), "c")
linha_contato(s, 360, "Distribuidora Gelo", ("plain", "(34) 3232-1100"), "b")
linha_contato(s, 432, "Gustavo Reis", ("ok", "Já é cliente (pelo WhatsApp)"), "ja", right="zap")
linha_contato(s, 504, "Paulo Freitas", ("plain", "2 números"), None)
linha_contato(s, 576, "Rafael", ("aviso", "2 com este nome"), "c-only")
s.rect(0, 648, 360, 8, SURF)
rodape_importar(s, "2 clientes · 2 bloqueados", "filled")

# ---------------------------------------------------------------- linha 6: estados da importacao
s = Screen(D, "09b-importar-busca-vazia", 0, 6); topo_importar(s, value="Zezinho", chips_items=[("Todos", "0"), ("Já conversaram", "0"), ("Escolhidos", "4")])
s.icon("search", 156, 268, 48, FAINT, 1.6)
s.text(24, 336, "Nenhum contato com “Zezinho”", 18, 700, INK, w=312, align="CENTER", maxlines=1)
s.text(24, 366, "Confira o nome ou busque pelo número.", 14, 400, MUTED, w=312, align="CENTER", maxlines=1)
botao(s, 110, 404, 140, "Limpar busca", "outline")
rodape_importar(s, "2 clientes · 2 bloqueados", "filled")

s = Screen(D, "09c-marcar-os-da-busca", 1, 6); topo_importar(s, active=1, sub="14 já conversaram com você no WhatsApp.")
s.card(216, 72); botao(s, 40, 228, 280, "Marcar os 14 como cliente", "outline", icon="check")
s.card(300, 216)
linha_contato(s, 300, "Carlos Mendes", ("plain", "(34) 99321-4455"), "c", first=True)
linha_contato(s, 372, "Eduardo Prado", ("plain", "(34) 99204-8811"), None)
linha_contato(s, 444, "Fábio Moura", ("plain", "(34) 99118-3030"), None)
rodape_importar(s, "2 clientes · 2 bloqueados", "filled")
dialogo(s, 260, "Marcar os 14 como cliente?", "Todos já conversaram com você no WhatsApp. Quem já é cliente fica como está. Dá para desmarcar um por um antes de salvar.", "Cancelar", "Marcar", ACC)

s = Screen(D, "09d-importar-carregando", 2, 6); topo_importar(s, sub="Lendo os contatos do celular…", chips_items=[("Todos", None), ("Já conversaram", None), ("Escolhidos", None)])
s.card(216, 360)
for i in range(5):
    y = 216 + i * 72
    if i: s.rect(24, y, 312, 1, DIV)
    s.rect(40, y + 18, [112, 92, 124, 80, 104][i], 14, "#EFEAE2", r=7)
    s.rect(40, y + 42, 92, 10, "#F1EDE6", r=5)
    s.rect(184, y + 18, 136, 36, "#F1EDE6", r=18)
rodape_importar(s, "Nada escolhido ainda", "disabled")

s = Screen(D, "09e-sair-sem-salvar", 3, 6); topo_importar(s)
s.card(216, 432)
linha_contato(s, 216, "André Souza", ("plain", "(34) 99811-2020"), "ja", first=True, right="ja")
linha_contato(s, 288, "Carlos Mendes", ("plain", "(34) 99321-4455"), "c")
linha_contato(s, 360, "Distribuidora Gelo", ("plain", "(34) 3232-1100"), "b")
linha_contato(s, 432, "Gustavo Reis", ("ok", "Já é cliente (pelo WhatsApp)"), "ja", right="zap")
rodape_importar(s, "2 clientes · 2 bloqueados", "filled")
dialogo(s, 280, "Sair sem salvar?", "Você escolheu 4 contatos. Se sair agora, nenhum é guardado.", "Continuar escolhendo", "Sair sem salvar", RED)

s = Screen(D, "09f-nome-repetido", 3, 7); topo_importar(s, value="Rafael", chips_items=[("Todos", "2"), ("Já conversaram", "1"), ("Escolhidos", "4")])
s.rect(24, 216, 312, 128, AMBS, AMBB, r=16, sw=1.2)
s.icon("alert", 40, 232, 20, AMB, 1.9)
s.text(70, 232, "2 contatos com este nome", 15, 700, AMBT, maxw=250)
s.text(70, 256, "No WhatsApp os dois aparecem como “Rafael”, e o robô não sabe qual escreveu. Mude um dos nomes nos contatos para escolher Bloquear.", 13, 400, "#5A4A3A", w=250, lh=18, maxlines=4)
s.card(356, 144)
linha_contato(s, 356, "Rafael", ("plain", "(34) 99771-0045"), "c-only", first=True)
linha_contato(s, 428, "Rafael", ("plain", "(34) 99602-3318"), "c-only")
s.text(24, 512, "Cliente continua liberado: pelo telefone, o app sabe quem é.", 13, 400, MUTED, w=312, lh=18, maxlines=2)
rodape_importar(s, "2 clientes · 2 bloqueados", "filled")

s = Screen(D, "09g-qual-numero", 3, 8); topo_importar(s)
s.card(216, 432)
linha_contato(s, 216, "André Souza", ("plain", "(34) 99811-2020"), "ja", first=True, right="ja")
linha_contato(s, 288, "Carlos Mendes", ("plain", "(34) 99321-4455"), "c")
s.scrim(); ys = 400; s.sheet(ys)
s.text(24, ys + 36, "Qual número é o do WhatsApp?", 20, 700, INK, maxw=312)
s.text(24, ys + 72, "Paulo Freitas tem 2 números nos contatos. O robô precisa saber qual é o do WhatsApp.", 14, 400, MUTED, w=312, lh=20, maxlines=2)
for i, (num, tipo) in enumerate((("(34) 99876-1122", "Celular"), ("(34) 3214-5566", "Trabalho"))):
    y = ys + 128 + i * 64
    on = i == 0
    s.rect(24, y, 312, 56, SURF, INK if on else LINE, r=16, sw=1.5 if on else 1, name="opcao")
    s.ellipse(40, y + 18, 20, 20, SURF, INK if on else "#B9B4AC", sw=2)
    if on: s.ellipse(45, y + 23, 10, 10, INK)
    s.text(76, y + 9, num, 16, 500, INK, maxw=180); s.text(76, y + 31, tipo, 13, 400, MUTED, maxw=180)
s.bigbutton(ys + 268, "Usar este número")
s.textbutton(ys + 332, "Cancelar")

s = Screen(D, "10-importar-resultado", 4, 6); s.statusbar(); s.pushheader(None, icon="x")
s.ellipse(24, 88, 48, 48, "#DFF0E6"); s.icon("check", 36, 100, 24, OK, 2.4)
s.text(24, 148, "Pronto", 28, 700, INK)
s.text(24, 188, "2 clientes novos, 1 telefone completado e 2 bloqueados.", 15, 400, MUTED, w=312, lh=22, maxlines=2)
s.card(244, 300)
res = [("Carlos Mendes", ("plain", "Cliente novo"), ("plain", "Ainda não escreveu")),
       ("Diego Costa", ("plain", "Cliente novo"), ("plain", "Ainda não escreveu")),
       ("Gustavo Reis", ("ok", "Telefone completado no cliente"), None),
       ("Distribuidora Gelo", ("bloq", "Bloqueado"), None),
       ("Mãe", ("bloq", "Bloqueado"), None)]
for i, (n, l2, rt) in enumerate(res):
    y = 244 + i * 60
    if i: s.rect(40, y, 296, 1, DIV)
    rw = (tw(rt[1], 13, 400) + 4) if rt else 0
    s.text(40, y + 10, n, 16, 500, INK, maxw=round(280 - rw - 12))
    selo(s, 40, y + 32, l2[0], l2[1], 280 - rw - 12)
    if rt: selo(s, 320 - rw, y + 22, rt[0], rt[1], rw + 1)
s.icon("info", 24, 561, 18, MUTED, 1.8)
s.text(52, 560, "Mudou o nome de alguém nos contatos? Abra Clientes uma vez para o robô aprender o nome novo.", 13, 400, MUTED, w=284, lh=18, maxlines=3)
s.text(24, 626, "Dá para desfazer só até você sair desta tela.", 13, 400, MUTED, w=312, align="CENTER", maxlines=1)
s.bigbutton(656, "Ver clientes")
s.textbutton(722, "Desfazer esta importação")

# ---------------------------------------------------------------- linha 7: desfazer, Instalacao, teste dos filtros
s = Screen(D, "10b-desfazer-confirmar", 0, 7); s.statusbar(); s.pushheader(None, icon="x")
s.ellipse(24, 88, 48, 48, "#DFF0E6"); s.icon("check", 36, 100, 24, OK, 2.4)
s.text(24, 148, "Pronto", 28, 700, INK)
s.bigbutton(656, "Ver clientes"); s.textbutton(722, "Desfazer esta importação")
dialogo(s, 236, "Desfazer a importação?", "Saem 2 clientes e 2 contatos são desbloqueados. Carlos Mendes e Diego Costa saem de Clientes. Distribuidora Gelo e Mãe voltam a receber resposta do robô. Quem já tem horário ou conversa fica: Gustavo Reis continua cliente e só perde o telefone trazido.", "Cancelar", "Desfazer", ACC)

s = Screen(D, "11-instalacao-sem-conversas", 1, 7); s.statusbar(); s.pushheader("Instalação")
s.rect(264, 40, 72, 40, SURF, LINE, r=20); s.text(264, 52, "Ajuda", 13, 500, INK, w=72, align="CENTER", maxlines=1)
s.text(24, 96, "O que é técnico fica aqui. É feito uma vez só.", 13, 400, MUTED, maxw=312)
s.card(124, 212)
s.text(40, 142, "Para o robô funcionar", 16, 700, INK)
chk = [("Aparelho ativado", "Código de ativação aceito"), ("Notificações liberadas", "O robô consegue ver o WhatsApp"), ("Robô ligado", "Responde quem escrever")]
for i, (t1, t2) in enumerate(chk):
    y = 178 + i * 52
    if i: s.rect(76, y - 6, 260, 1, DIV)
    s.ellipse(40, y + 8, 24, 24, GREEN); s.icon("check", 44, y + 12, 16, SURF, 2.4)
    s.text(76, y, t1, 15, 500, INK, maxw=180); s.text(76, y + 20, t2, 12, 400, MUTED, maxw=190)
    if i < 2: s.icon("chev", 302, y + 10, 18, FAINT, 1.8)
s.switch(268, 286, True)
s.overline(360, "ROBÔ DO WHATSAPP")
s.card(380, 104)
for i, (ic, t, r) in enumerate([("pencil", "Mensagens do robô", None), ("play", "Testar o robô", "sem WhatsApp")]):
    y = 380 + i * 52
    if i: s.rect(76, y, 260, 1, DIV)
    s.icon(ic, 40, y + 15, 22, AVT, 1.7); s.text(76, y + 17, t, 15, 500, INK)
    if r: s.text(180, y + 18, r, 13, 400, MUTED, w=116, align="RIGHT", maxlines=1)
    s.icon("chev", 302, y + 17, 18, FAINT, 1.8)
# dica com 62 de respiro e tocavel
s.rect(24, 500, 312, 62, SURF, LINE, r=16, name="dica-abrir-clientes")
s.icon("user", 40, 521, 20, AVT, 1.8)
s.text(72, 511, "Conversas agora ficam em Clientes.", 13, 400, MUTED, maxw=240)
s.text(72, 533, "Abrir Clientes", 13, 500, ACC, maxw=120)
s.icon("chev", 304, 522, 18, FAINT, 1.8)
s.overline(586, "ESTE APARELHO")
s.card(606, 208)
for i, (ic, t, r) in enumerate([("pulse", "Funcionamento", "Tudo certo"), ("refresh", "Atualizações", None), ("download", "Cópia de segurança", None), ("list", "Histórico e lembretes", None)]):
    y = 606 + i * 52
    if i: s.rect(76, y, 260, 1, DIV)
    s.icon(ic, 40, y + 15, 22, AVT, 1.7); s.text(76, y + 17, t, 15, 500, INK)
    if r: s.text(180, y + 18, r, 13, 500, OK, w=116, align="RIGHT", maxlines=1)
    s.icon("chev", 302, y + 17, 18, FAINT, 1.8)

# 12: teste dos filtros -- numeros de 2 digitos e fonte grande (1,3x)
s = Screen(D, "12-teste-filtros-2-digitos-fonte-grande", 2, 7)
s.text(24, 24, "TESTE: FILTROS COM 2 DÍGITOS E FONTE GRANDE", 12, 500, MUTED, ls=1, maxw=312)
s.text(24, 52, "Fonte normal, números 4 e 3", 13, 400, MUTED); chips(s, 72, chips_principais("4", "3"), 0)
s.text(24, 124, "Fonte normal, números 12 e 25", 13, 400, MUTED); chips(s, 144, chips_principais("12", "25"), 1)
s.text(24, 196, "Fonte grande (1,3x), 12 e 25 — a fileira rola de lado", 13, 400, MUTED, maxw=312)
s.fs = 1.3; chips(s, 216, chips_principais("12", "25"), 2); s.fs = 1.0
s.text(24, 280, "Contatos do celular, fonte grande (1,3x)", 13, 400, MUTED)
s.fs = 1.3; chips(s, 300, [("Todos", "212"), ("Já conversaram", "14"), ("Escolhidos", "4")], 1); s.fs = 1.0
s.text(24, 364, "Cartão do robô e linhas, fonte grande (1,3x)", 13, 400, MUTED, maxw=312)
s.fs = 1.3
yb = robo_geral(s, 388, "on")
tmp = Screen(Doc(), "tmp", 0); tmp.fs = 1.3
alt = linha(tmp, 0, *ROW["bruno"], first=True); alt = linha(tmp, alt, *ROW["marcos"])
s.card(yb + 12, alt)
y2 = linha(s, yb + 12, *ROW["bruno"], first=True); linha(s, y2, *ROW["marcos"])
s.fs = 1.0

# 12b: amostra em fonte 2x (o maior tamanho do Android)
s = Screen(D, "12b-teste-fonte-2x", 2, 8)
s.text(24, 24, "TESTE: FONTE 2X (A MAIOR DO ANDROID)", 12, 500, MUTED, ls=1, maxw=312)
s.fs = 2.0
yb = robo_geral(s, 52, "on")
chips(s, yb + 12, chips_principais(), 1)
yl = yb + 12 + 64 + 12
tmp = Screen(Doc(), "tmp", 0); tmp.fs = 2.0
alt = linha(tmp, 0, *ROW["felipe"], first=True); alt = linha(tmp, alt, *ROW["bruno"])
s.card(yl, alt)
y2 = linha(s, yl, *ROW["felipe"], first=True); linha(s, y2, *ROW["bruno"])
s.fs = 1.0

D.save("telas.json"); print(len(D.screens), "telas")
