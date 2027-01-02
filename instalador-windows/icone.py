"""Gera barberflow.ico: o mesmo quadrado verde com a tesoura da janela do programa. Precisa de Pillow.

Uso: python icone.py   (grava barberflow.ico ao lado deste arquivo; o .ico fica no repositorio)
"""
import pathlib
import re

from PIL import Image, ImageChops, ImageDraw

VERDE = (0x00, 0x69, 0x5C, 255)
# Material Icons "content_cut" (Google, Apache-2.0), grade de 24x24.
TESOURA = (
    "M9.64 7.64c.23-.5.36-1.05.36-1.64 0-2.21-1.79-4-4-4S2 3.79 2 6s1.79 4 4 4c.59 0 1.14-.13 1.64-.36L10 12l-2.36 2.36"
    "C7.14 14.13 6.59 14 6 14c-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4c0-.59-.13-1.14-.36-1.64L12 14l7 7h3v-1L9.64 7.64z"
    "M6 8c-1.1 0-2-.89-2-2s.9-2 2-2 2 .89 2 2-.9 2-2 2z"
    "m0 12c-1.1 0-2-.89-2-2s.9-2 2-2 2 .89 2 2-.9 2-2 2z"
    "m6-7.5c-.28 0-.5-.22-.5-.5s.22-.5.5-.5.5.22.5.5-.22.5-.5.5z"
    "M19 3l-6 6 2 2 7-7V3z"
)
TAMANHOS = (16, 20, 24, 32, 40, 48, 64, 128, 256)


def contornos(caminho):
    """So os comandos que o desenho usa: M L H V C S Z, absolutos e relativos."""
    partes = re.findall(r"[MmLlHhVvCcSsZz]|-?(?:\d*\.\d+|\d+)", caminho)
    i, comando = 0, None
    x = y = 0.0
    inicio = (0.0, 0.0)
    controle = None
    atual, todos = [], []

    def numero():
        nonlocal i
        i += 1
        return float(partes[i - 1])

    while i < len(partes):
        if partes[i].isalpha():
            comando = partes[i]
            i += 1
        relativo, letra = comando.islower(), comando.upper()
        ox, oy = (x, y) if relativo else (0.0, 0.0)
        if letra == "Z":
            x, y = inicio
            todos.append(atual)
            atual, controle = [], None
            continue
        if letra == "M":
            x, y = numero() + ox, numero() + oy
            inicio, atual, controle = (x, y), [(x, y)], None
            comando = "l" if relativo else "L"
        elif letra in "LHV":
            if letra == "L":
                x, y = numero() + ox, numero() + oy
            elif letra == "H":
                x = numero() + ox
            else:
                y = numero() + oy
            atual.append((x, y))
            controle = None
        else:
            if letra == "C":
                c1 = (numero() + ox, numero() + oy)
            else:
                c1 = (2 * x - controle[0], 2 * y - controle[1]) if controle else (x, y)
            c2 = (numero() + ox, numero() + oy)
            fim = (numero() + ox, numero() + oy)
            for passo in range(1, 21):
                t = passo / 20
                u = 1 - t
                atual.append(tuple(
                    u ** 3 * p0 + 3 * u * u * t * p1 + 3 * u * t * t * p2 + t ** 3 * p3
                    for p0, p1, p2, p3 in zip((x, y), c1, c2, fim)
                ))
            (x, y), controle = fim, c2
    return todos


def desenhar(lado, folga=4):
    grande = lado * folga
    fundo = Image.new("RGBA", (grande, grande), (0, 0, 0, 0))
    ImageDraw.Draw(fundo).rounded_rectangle((0, 0, grande - 1, grande - 1), radius=grande // 5, fill=VERDE)
    tesoura = grande * 0.6
    margem = (grande - tesoura) / 2
    mascara = Image.new("1", (grande, grande), 0)
    for pontos in contornos(TESOURA):
        forma = Image.new("1", (grande, grande), 0)
        ImageDraw.Draw(forma).polygon([(margem + px * tesoura / 24, margem + py * tesoura / 24) for px, py in pontos], fill=1)
        mascara = ImageChops.logical_xor(mascara, forma)  # o que fica dentro de outro contorno e furo
    fundo.paste((255, 255, 255, 255), (0, 0), mascara)
    return fundo.resize((lado, lado), Image.LANCZOS)


if __name__ == "__main__":
    destino = pathlib.Path(__file__).with_name("barberflow.ico")
    imagens = [desenhar(lado) for lado in TAMANHOS]
    imagens[-1].save(destino, format="ICO", sizes=[(n, n) for n in TAMANHOS], append_images=imagens[:-1])
    print(destino, destino.stat().st_size, "bytes")
