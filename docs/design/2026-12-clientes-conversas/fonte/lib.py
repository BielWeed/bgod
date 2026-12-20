import json, re, math
from PIL import ImageFont
_F = ImageFont.truetype("C:/Windows/Fonts/Roboto-Regular.ttf", 100)
def tw(s, size, weight=400):
    k = 1.0 if weight < 500 else (1.035 if weight < 700 else 1.07)
    return _F.getlength(s) * size / 100 * k

BG="#F7F5F1"; SURF="#FFFFFF"; LINE="#E9E4DC"; DIV="#EFEAE2"; INK="#16181B"; MUTED="#6B6760"
FAINT="#9C978F"; ACC="#B4532A"; ACCS="#F7E7DE"; ACCD="#7A3416"; GREEN="#2E8B57"; OK="#1E6B47"
AMB="#B26A00"; AMBT="#A35F00"; AMBS="#FFF4E5"; AMBB="#E8A23A"; RED="#B3261E"; AV="#EFEAE2"; AVT="#4A463F"
OFF="#6B6760"

def col(h):
    h = h.lstrip('#'); a = 1.0
    if len(h) == 8: a = int(h[6:8], 16) / 255
    return {"r": int(h[0:2], 16)/255, "g": int(h[2:4], 16)/255, "b": int(h[4:6], 16)/255, "a": a}
def solid(h): return [{"type": "SOLID", "color": col(h)}]

# ---------- icones (grade 24, so comandos absolutos M L C A Z) ----------
def _circle(cx, cy, r):
    return f"M{cx+r} {cy} A{r} {r} 0 1 1 {cx-r} {cy} A{r} {r} 0 1 1 {cx+r} {cy} Z"
def _gear():
    pts = []
    for k in range(8):
        b = k * 45
        for ang, r in ((b-11, 9.6), (b+11, 9.6), (b+15, 7.3), (b+30, 7.3)):
            a = math.radians(ang - 90)
            pts.append((12 + r*math.cos(a), 12 + r*math.sin(a)))
    d = "M" + " L".join(f"{x:.2f} {y:.2f}" for x, y in pts) + " Z "
    return d + _circle(12, 12, 3.2)
def _rrect(x, y, w, h, r):
    return (f"M{x+r} {y} L{x+w-r} {y} C{x+w-r*0.45} {y} {x+w} {y+r*0.45} {x+w} {y+r} L{x+w} {y+h-r} "
            f"C{x+w} {y+h-r*0.45} {x+w-r*0.45} {y+h} {x+w-r} {y+h} L{x+r} {y+h} C{x+r*0.45} {y+h} {x} {y+h-r*0.45} {x} {y+h-r} "
            f"L{x} {y+r} C{x} {y+r*0.45} {x+r*0.45} {y} {x+r} {y} Z")
ICONS = {
    "search": _circle(11, 11, 7) + " M16.2 16.2 L20.5 20.5",
    "gear": _gear(),
    "chev": "M9.5 6 L15.5 12 L9.5 18",
    "back": "M19 12 L5 12 M11 6 L5 12 L11 18",
    "plus": "M12 5 L12 19 M5 12 L19 12",
    "check": "M5 12.5 L10 17.5 L19 7.5",
    "ban": _circle(12, 12, 9) + " M5.65 5.65 L18.35 18.35",
    "x": "M6 6 L18 18 M18 6 L6 18",
    "contacts": _rrect(5, 3, 14, 18, 2.5) + " " + _circle(12, 10, 2.5) + " M8.5 17 C9 15.2 10.3 14.2 12 14.2 C13.7 14.2 15 15.2 15.5 17 M3 7.5 L5 7.5 M3 12 L5 12 M3 16.5 L5 16.5",
    "lock": _rrect(5, 11, 14, 10, 2) + " M8 11 L8 8 C8 5.8 9.8 4 12 4 C14.2 4 16 5.8 16 8 L16 11",
    "userplus": _circle(10, 8, 3.6) + " M3.5 20 C3.5 16.5 6.4 14.2 10 14.2 C11.5 14.2 12.8 14.6 13.8 15.2 M18 13 L18 19 M15 16 L21 16",
    "home": "M4 10.5 L12 4 L20 10.5 L20 19 C20 19.6 19.6 20 19 20 L5 20 C4.4 20 4 19.6 4 19 Z M10 20 L10 14.5 L14 14.5 L14 20",
    "cal": _rrect(4, 5.5, 16, 15, 2.5) + " M4 10 L20 10 M8.5 3.5 L8.5 7 M15.5 3.5 L15.5 7",
    "user": _circle(12, 8, 4) + " M4.5 20.5 C4.5 16.5 7.9 14 12 14 C16.1 14 19.5 16.5 19.5 20.5",
    "scissors": _circle(6.5, 17.5, 3) + " " + _circle(17.5, 17.5, 3) + " M8.6 15.4 L17.5 3.5 M15.4 15.4 L6.5 3.5",
    "pencil": "M4.5 19.5 L5.2 15.8 L16 5 C16.8 4.2 18 4.2 18.8 5 L19 5.2 C19.8 6 19.8 7.2 19 8 L8.2 18.8 Z M14 7 L17 10",
    "play": _circle(12, 12, 9) + " M10.2 8.6 L15.4 12 L10.2 15.4 Z",
    "pulse": "M3 12 L7 12 L10 6 L14 18 L17 12 L21 12",
    "refresh": "M19.5 12 A7.5 7.5 0 1 1 16.9 6.3 M17.4 2.8 L17.4 6.9 L13.3 6.9",
    "download": "M12 4 L12 15 M7.5 10.5 L12 15 L16.5 10.5 M5 20 L19 20",
    "list": "M9 6 L20 6 M9 12 L20 12 M9 18 L20 18 M4.6 6 L4.8 6 M4.6 12 L4.8 12 M4.6 18 L4.8 18",
    "info": _circle(12, 12, 9) + " M12 11 L12 16.5 M12 7.7 L12 7.9",
    "clock": _circle(12, 12, 9) + " M12 7 L12 12 L15.5 14",
    "alert": "M12 4 L21 19.5 L3 19.5 Z M12 10 L12 14 M12 16.9 L12 17.1",
    "swap": "M4 8 L18 8 M14.5 4.5 L18 8 L14.5 11.5 M20 16 L6 16 M9.5 12.5 L6 16 L9.5 19.5",
    "unlink": "M10.5 6.5 L12.4 4.6 C14.2 2.8 17.2 2.8 19 4.6 C20.8 6.4 20.8 9.4 19 11.2 L17.1 13.1 M13.5 17.5 L11.6 19.4 C9.8 21.2 6.8 21.2 5 19.4 C3.2 17.6 3.2 14.6 5 12.8 L6.9 10.9 M3.5 3.5 L6.5 6.5 M20.5 20.5 L17.5 17.5",
    "power": "M12 3.5 L12 11 M7.2 6.3 A7.5 7.5 0 1 0 16.8 6.3",
    "help": _circle(12, 12, 9) + " M9.6 9.4 C9.6 8 10.7 7 12 7 C13.4 7 14.4 8 14.4 9.3 C14.4 11 12 11.2 12 13.4 M12 16.6 L12 16.8",
    "chats": _rrect(3, 4, 12, 9, 2.5) + " M6 13 L6 16 L9 13 M17.5 8.5 L18.5 8.5 C19.9 8.5 21 9.6 21 11 L21 15 C21 16.4 19.9 17.5 18.5 17.5 L18 17.5 L18 20.5 L15 17.5 L11.5 17.5 C10.1 17.5 9 16.4 9 15.5",
    "hand": _circle(12, 7.5, 3.5) + " M5 20.5 C5 16.6 8.1 13.8 12 13.8 C15.9 13.8 19 16.6 19 20.5 M16.5 3.5 L18.5 2 M18.5 6 L21 6",
    "split": "M12 21 L12 13 L6 6 M12 13 L18 6 M6 10 L6 6 L10 6 M18 10 L18 6 L14 6",
}
_num = re.compile(r"[MLCAZ]|-?\d*\.?\d+")
def scale_path(d, s, ox, oy):
    toks = _num.findall(d); out = []; i = 0; cmd = None
    while i < len(toks):
        t = toks[i]
        if t in "MLCAZ":
            cmd = t; out.append(t); i += 1
            if t == "Z": continue
            continue
        if cmd == "A":
            rx, ry, rot, la, sw, x, y = toks[i:i+7]; i += 7
            out.append(f"{float(rx)*s:.3f} {float(ry)*s:.3f} {rot} {la} {sw} {float(x)*s+ox:.3f} {float(y)*s+oy:.3f}")
        else:
            x, y = toks[i:i+2]; i += 2
            out.append(f"{float(x)*s+ox:.3f} {float(y)*s+oy:.3f}")
    return " ".join(out)

class Doc:
    def __init__(self):
        self.screens = []; self.nid = 10
    def nextid(self):
        self.nid += 1; return f"1:{self.nid}"
    def save(self, path):
        doc = {"name": "Barber Flow - Clientes e Conversas", "document": {"id": "0:0", "type": "DOCUMENT", "children": [
            {"id": "0:1", "type": "CANVAS", "name": "Clientes e Conversas", "backgroundColor": col("#DDD8D0"),
             "children": [s.node() for s in self.screens]}]}}
        json.dump(doc, open(path, "w", encoding="utf-8"), ensure_ascii=False)

class Screen:
    W, H = 360, 800
    def __init__(self, doc, name, col_i, row_i=0, bg=BG):
        self.doc = doc; self.name = name; self.ox = col_i * 440; self.oy = row_i * 900; self.kids = []; self.bg = bg; self.fs = 1.0
        doc.screens.append(self)
    def node(self):
        return {"id": self.doc.nextid(), "type": "FRAME", "name": self.name,
                "absoluteBoundingBox": {"x": self.ox, "y": self.oy, "width": self.W, "height": self.H},
                "fills": solid(self.bg), "clipsContent": True, "children": self.kids}
    def _bb(self, x, y, w, h): return {"x": self.ox + x, "y": self.oy + y, "width": w, "height": h}
    def rect(self, x, y, w, h, fill=None, stroke=None, r=0, name="rect", sw=1, radii=None, effects=None):
        n = {"id": self.doc.nextid(), "type": "RECTANGLE", "name": name, "absoluteBoundingBox": self._bb(x, y, w, h),
             "fills": solid(fill) if fill else [], "strokes": solid(stroke) if stroke else [], "strokeWeight": sw,
             "strokeAlign": "INSIDE", "cornerRadius": r}
        if radii: n["rectangleCornerRadii"] = radii
        if effects: n["effects"] = effects
        self.kids.append(n); return n
    def ellipse(self, x, y, w, h, fill=None, stroke=None, sw=1, name="ellipse"):
        self.kids.append({"id": self.doc.nextid(), "type": "ELLIPSE", "name": name, "absoluteBoundingBox": self._bb(x, y, w, h),
                          "fills": solid(fill) if fill else [], "strokes": solid(stroke) if stroke else [], "strokeWeight": sw, "strokeAlign": "INSIDE"})
    def icon(self, key, x, y, size=24, color=INK, sw=1.8):
        s = size / 24
        d = scale_path(ICONS[key], s, 0, 0)
        self.kids.append({"id": self.doc.nextid(), "type": "VECTOR", "name": "ic-" + key,
                          "absoluteBoundingBox": self._bb(x, y, size, size), "fills": [], "strokes": solid(color),
                          "strokeWeight": sw, "strokeCap": "ROUND", "strokeJoin": "ROUND",
                          "fillGeometry": [{"path": d, "windingRule": "NONZERO"}], "strokeGeometry": []})
    def text(self, x, y, s, size=14, weight=400, color=INK, w=None, align="LEFT", lh=None, maxw=None, maxlines=None, ls=0, name=None, inside=None, rola=False):
        size = size * self.fs
        if lh: lh = lh * self.fs
        style = {"fontFamily": "Roboto", "fontWeight": weight, "fontSize": size, "textAlignHorizontal": align,
                 "textAutoResize": "HEIGHT" if w else "WIDTH_AND_HEIGHT", "letterSpacing": ls}
        if lh: style["lineHeightPx"] = lh; style["lineHeightUnit"] = "PIXELS"
        tag = ""
        if maxw: tag += f"|maxw={maxw}"
        if w and maxlines: tag += f"|maxh={(lh or size*1.17)*maxlines+1:.0f}"
        if w and not maxlines: tag += f"|maxh={(lh or size*1.17)*1+1:.0f}"
        if inside: tag += f"|dentro={inside[0]:.1f},{inside[1]:.1f}"
        if rola: tag += "|rola"
        width = w if w else max(1, tw(s, size, weight))
        self.kids.append({"id": self.doc.nextid(), "type": "TEXT", "name": (name or s[:40]) + tag,
                          "absoluteBoundingBox": self._bb(x, y, width, (lh or size*1.2)),
                          "fills": solid(color), "characters": s, "style": style})

    # ---------- componentes ----------
    def statusbar(self, dark=False):
        c = INK
        self.text(24, 10, "09:10", 13, 500, c)
        self.rect(314, 13, 20, 10, stroke=c, r=3, sw=1.2)
        self.rect(316, 15, 13, 6, fill=c, r=1)
    def tabheader(self, overline, title):
        self.text(24, 54, overline, 12, 500, MUTED, ls=1)
        self.text(24, 72, title, 28, 700, INK)
        self.rect(220, 56, 116, 40, SURF, LINE, r=20, name="btn-instalacao")
        self.icon("gear", 234, 66, 20, INK, 1.6)
        self.text(262, 68, "Instalação", 13, 500, INK, maxw=66)
    def pushheader(self, title, icon="back"):
        self.icon(icon, 24, 48, 24, INK, 2)
        if title: self.text(64, 47, title, 20, 700, INK, maxw=272)
    def robotcard(self, y, state="on"):
        if state == "on":
            self.rect(24, y, 312, 52, SURF, LINE, r=16, name="robo-geral")
            self.ellipse(40, y+22, 8, 8, GREEN)
            self.text(56, y+16, "Robô respondendo todos", 15, 500, INK, maxw=200)
            self.switch(268, y+10, True)
        elif state == "paused":
            self.rect(24, y, 312, 52, ACCS, r=16, name="robo-geral")
            self.ellipse(40, y+22, 8, 8, ACC)
            self.text(56, y+16, "Robô pausado para todos", 15, 500, INK, maxw=200)
            self.switch(268, y+10, False)
        else:
            self.rect(24, y, 312, 52, AMBS, r=16, name="robo-geral")
            self.ellipse(40, y+22, 8, 8, AMB)
            self.text(56, y+16, "Falta um passo", 15, 500, INK, maxw=140)
            self.pill(y+8, "Ligar o robô", "filled", right=328, h=36)
    def switch(self, x, y, on):
        if on:
            self.rect(x, y, 52, 32, ACC, r=16, name="chave")
            self.ellipse(x+24, y+4, 24, 24, SURF)
        else:
            self.rect(x, y, 52, 32, SURF, OFF, r=16, sw=2, name="chave")
            self.ellipse(x+8, y+8, 16, 16, OFF)
    def search(self, y, value=None, placeholder="Buscar por nome ou telefone"):
        self.rect(24, y, 312, 48, SURF, LINE, r=24, name="busca")
        self.icon("search", 42, y+14, 20, MUTED, 1.8)
        if value:
            self.text(74, y+15, value, 15, 400, INK, maxw=210)
            self.icon("x", 300, y+14, 20, MUTED, 1.8)
        else:
            self.text(74, y+15, placeholder, 15, 400, MUTED, maxw=240)
    def chips(self, y, items, active):
        x = 24
        for i, (label, count) in enumerate(items):
            w = 14 + tw(label, 14, 500) + (6 + tw(count, 14, 500) if count else 0) + 14
            w = round(w)
            on = (i == active)
            self.rect(x, y, w, 40, INK if on else SURF, None if on else LINE, r=20, name="chip")
            self.text(x+14, y+11, label, 14, 500, SURF if on else INK)
            if count:
                self.text(x+14+tw(label, 14, 500)+6, y+11, count, 14, 500, "#B9B4AC" if on else MUTED)
            x += w + 8
        assert x - 8 <= 336, ("chips largos", x)
    def overline(self, y, s, link=None):
        self.text(24, y, s, 12, 500, MUTED, ls=1, maxw=200 if link else 312)
        if link: self.text(196, y-2, link, 14, 500, ACC, w=140, align="RIGHT")
    def card(self, y, h, fill=SURF, stroke=LINE, r=16):
        self.rect(24, y, 312, h, fill, stroke, r=r, name="cartao")
    def divider(self, y, x0=40):
        self.rect(x0, y, 336 - x0, 1, DIV, name="divisoria")
    def selo(self, x, y, kind, s):
        if kind == "amber":
            self.ellipse(x, y+4, 8, 8, AMB); self.text(x+14, y, s, 13, 500, AMBT)
        elif kind == "green":
            self.ellipse(x, y+4, 8, 8, GREEN); self.text(x+14, y, s, 13, 500, OK)
        elif kind == "blocked":
            self.icon("ban", x-1, y, 15, MUTED, 1.7); self.text(x+18, y, s, 13, 500, MUTED)
        elif kind == "ok":
            self.icon("check", x-2, y-1, 16, OK, 2.2); self.text(x+18, y, s, 13, 500, OK)
        elif kind == "wait":
            self.icon("clock", x-1, y, 15, FAINT, 1.7); self.text(x+18, y, s, 13, 400, MUTED)
        elif kind == "plain":
            self.text(x, y, s, 13, 400, MUTED)
    def selo_w(self, kind, s):
        return (14 if kind in ("amber", "green") else 18 if kind != "plain" else 0) + tw(s, 13, 500)
    def pill(self, y, label, style="outline", right=320, h=40, icon=None):
        w = round(tw(label, 14, 500) + 32 + (22 if icon else 0)); x = right - w
        fill, stroke, tc = {"outline": (SURF, LINE, INK), "soft": (ACCS, None, ACCD), "filled": (ACC, None, SURF),
                            "danger": (SURF, LINE, RED), "red": (SURF, RED, RED), "dark": (INK, None, SURF)}[style]
        self.rect(x, y, w, h, fill, stroke, r=h/2, name="pill")
        if icon:
            self.icon(icon, x+14, y+(h-18)/2, 18, tc, 1.8)
            self.text(x+36, y+(h-17)/2, label, 14, 500, tc)
        else:
            self.text(x, y+(h-17)/2, label, 14, 500, tc, w=w, align="CENTER")
        return x
    def dirrow(self, y, initials, name, line2, right, today=False, first=False, x0=96):
        if not first: self.divider(y, 96)
        self.ellipse(40, y+12, 40, 40, ACCS if today else AV)
        self.text(40, y+24, initials, 14, 700, ACCD if today else AVT, w=40, align="CENTER")
        rw = tw(right, 13, 500) if right else 0
        self.text(96, y+11, name, 16, 500, INK, maxw=round(320 - 96 - rw - 12))
        kind, s = line2
        self.selo(96, y+34, kind, s)
        if right: self.text(196, y+24, right, 13, 500 if today else 400, ACC if today else MUTED, w=124, align="RIGHT")
    def actrow(self, y, name, line2, pill=None, first=False, right_text=None):
        if not first: self.divider(y, 40)
        px = 320
        if pill:
            label, style = pill
            px = self.pill(y+12, label, style)
        if right_text:
            kind, s = right_text
            sw_ = self.selo_w(kind, s); px = 320 - sw_
            self.selo(px, y+24, kind, s)
        self.text(40, y+11, name, 16, 500, INK, maxw=round(px - 40 - 12))
        kind, s = line2
        self.selo(40, y+34, kind, s)
    def fab(self, label="Novo cliente"):
        w = round(20 + 18 + 10 + tw(label, 16, 500) + 24); x = 336 - w
        self.rect(x, 648, w, 56, ACC, r=16, name="fab", effects=[{"type": "DROP_SHADOW", "color": col("#7A341633"), "offset": {"x": 0, "y": 4}, "radius": 12, "visible": True}])
        self.icon("plus", x+20, 667, 18, SURF, 2.2)
        self.text(x+48, 666, label, 16, 500, SURF)
    def nav(self, active=2):
        self.rect(0, 720, 360, 80, SURF, name="barra-inferior")
        self.rect(0, 720, 360, 1, LINE)
        items = [("home", "Hoje"), ("cal", "Agenda"), ("user", "Clientes"), ("scissors", "Barbearia")]
        for i, (ic, lb) in enumerate(items):
            cx = 45 + 90*i; on = i == active
            if on: self.rect(cx-32, 732, 64, 32, ACCS, r=16)
            self.icon(ic, cx-11, 737, 22, ACCD if on else MUTED, 1.7)
            self.text(cx-45, 770, lb, 12, 700 if on else 500, INK if on else MUTED, w=90, align="CENTER")
    def scrim(self, a="73"):
        self.rect(0, 0, 360, 800, "#16181B" + a, name="fundo-escurecido")
    def sheet(self, ys):
        self.rect(0, ys, 360, 800-ys, SURF, radii=[24, 24, 0, 0], name="folha")
        self.rect(164, ys+12, 32, 4, "#D9D2C6", r=2)
    def bigbutton(self, y, label, style="filled", h=56, icon=None):
        fill, stroke, tc = {"filled": (ACC, None, SURF), "outline": (SURF, LINE, INK), "danger": (SURF, LINE, RED),
                            "disabled": ("#EDE9E2", None, "#9C978F"), "dark": (INK, None, SURF), "red": (SURF, RED, RED), "soft": (ACCS, None, ACCD)}[style]
        self.rect(24, y, 312, h, fill, stroke, r=16, name="botao")
        if icon:
            lw = tw(label, 16, 500) + 28; x0 = 24 + (312 - lw)/2
            self.icon(icon, x0, y+(h-20)/2, 20, tc, 1.8)
            self.text(x0+28, y+(h-19)/2, label, 16, 500, tc)
        else:
            self.text(24, y+(h-19)/2, label, 16, 500, tc, w=312, align="CENTER")
    def textbutton(self, y, label, color=INK, h=48):
        self.text(24, y+(h-18)/2, label, 15, 500, color, w=312, align="CENTER")

def nlines(s, size, width, weight=400):
    words = s.split(" "); lines = 1; cur = ""
    for w in words:
        t = (cur + " " + w).strip()
        if tw(t, size, weight) > width * 0.97 and cur:
            lines += 1; cur = w
        else:
            cur = t
    return lines
