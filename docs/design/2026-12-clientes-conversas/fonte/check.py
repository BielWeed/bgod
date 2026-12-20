import json, zipfile, re, sys
from lib import nlines
import os
arq = "telas.figcraft" if os.path.exists("telas.figcraft") else "clientes-conversas.figcraft"
d = json.loads(zipfile.ZipFile(arq).read("document.json"))
N = d["nodes"]; bad = 0; teste = {"textos": 0, "fora": 0}
def frame_of(n):
    while n.get("parent") and N[str(n["parent"])]["type"] != "page": n = N[str(n["parent"])]
    return n["name"]
frames = {}
for k, n in N.items():
    if n["type"] != "text": continue
    nm = n["name"]; w, h = n["width"], n["height"]; x = n["transform"][4]; fr = frame_of(n)
    frames[fr] = frames.get(fr, 0) + 1
    m = re.search(r"maxw=(\d+)", nm)
    if m and w > int(m.group(1)) + 0.5:
        bad += 1; print(f"LARGO  {fr:40} {w:6.1f}>{m.group(1):4} {n['characters'][:50]}")
    if n.get("auto_resize") == "height":  # re-mede a quebra de linha (o arquivo guarda a caixa, nao o texto quebrado)
        st = n["style"]; wgt = {"Regular": 400, "Medium": 500, "Bold": 700}.get(st["font_style"], 400)
        lh = (st.get("line_height") or {}).get("value") or st["font_size"] * 1.17
        h = nlines(n["characters"], st["font_size"], w, wgt) * lh
    m = re.search(r"maxh=(\d+)", nm)
    if m and h > int(m.group(1)) + 0.5:
        bad += 1; print(f"ALTO   {fr:40} {h:6.1f}>{m.group(1):4} {n['characters'][:50]}")
    m = re.search(r"dentro=([\d.]+),([\d.]+)", nm)
    if m:
        x0, x1 = float(m.group(1)), float(m.group(2))
        dentro = x >= x0 - 0.5 and x + w <= x1 + 0.5
        if fr.startswith("12-"): teste["textos"] += 1; teste["fora"] += (not dentro)
        if not dentro: bad += 1; print(f"VAZA   {fr:40} [{x:.1f},{x+w:.1f}] fora de [{x0},{x1}] {n['characters'][:40]}")
    if x + w > 337 and "|rola" not in nm and n["characters"] not in ("Barbearia",):
        bad += 1; print(f"BORDA  {fr:40} x+w={x+w:6.1f} {n['characters'][:50]}")
print(f"telas: {len(frames)}  textos conferidos: {sum(frames.values())}")
print(f"teste 2 digitos + fonte 1,3x (tela 12): {teste['textos']} textos de filtro/botao, {teste['fora']} vazando do proprio filtro")
print("problemas:", bad)
