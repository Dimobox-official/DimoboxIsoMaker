"""Рисует иконку Dimobox ISO Maker в PNG (повторяет drawable/ic_logo.xml).
Запуск: python render_icon.py out.png [размер]"""
import sys
from PIL import Image, ImageDraw

out = sys.argv[1]
size = int(sys.argv[2]) if len(sys.argv) > 2 else 512
SS = 4
W = size * SS
k = W / 108


def T(x, y, s=1.35):
    """Координаты из viewport 108 с групповым масштабом вокруг центра."""
    return ((54 + (x - 54) * s) * k, (54 + (y - 54) * s) * k)


def circ(d, cx, cy, r, fill, s=1.35):
    x, y = T(cx, cy, s)
    rr = r * s * k
    d.ellipse([x - rr, y - rr, x + rr, y + rr], fill=fill)


def rrect(d, x0, y0, x1, y1, r, fill):
    a, b = T(x0, y0)
    c, e = T(x1, y1)
    d.rounded_rectangle([a, b, c, e], radius=r * 1.35 * k, fill=fill)


def hexa(c, a=255):
    c = c.lstrip("#")
    return tuple(int(c[i:i + 2], 16) for i in (0, 2, 4)) + (a,)


img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
circ(d, 54, 54, 54, hexa("1E1B4B"), s=1)
circ(d, 54, 54, 46, hexa("2D2A6E"), s=1)

circ(d, 51, 51, 24, (0, 0, 0, 0x33))
circ(d, 50, 49, 24, hexa("AEB9D3"))
circ(d, 50, 49, 22.5, hexa("E6EBF5"))

over = Image.new("RGBA", (W, W), (0, 0, 0, 0))
od = ImageDraw.Draw(over)
cx, cy = T(50, 49)
r = 22 * 1.35 * k
box = [cx - r, cy - r, cx + r, cy + r]
od.pieslice(box, -70, -25, fill=hexa("4FD6FF", 191))
od.pieslice(box, -25, -10, fill=hexa("8B6CFF", 140))
od.pieslice(box, 110, 155, fill=hexa("B98BFF", 191))
od.pieslice(box, 155, 170, fill=hexa("FF8AD8", 140))
img = Image.alpha_composite(img, over)
d = ImageDraw.Draw(img)

circ(d, 50, 49, 8, hexa("9AA6C2"))
circ(d, 50, 49, 6.5, hexa("C9D1E3"))
circ(d, 50, 49, 3.5, hexa("2D2A6E"))

# папка
rrect(d, 56.5, 62, 76.5, 76, 1.5, hexa("E39400"))
rrect(d, 56.5, 60, 65, 64, 1.5, hexa("E39400"))
d.polygon([T(63, 60), T(64, 60), T(66, 62), T(63, 62)], fill=hexa("E39400"))
rrect(d, 56.5, 65.5, 76.5, 76, 1.5, hexa("FFC23D"))
over = Image.new("RGBA", (W, W), (0, 0, 0, 0))
ImageDraw.Draw(over).rectangle([*T(60, 69.5), *T(73, 71.1)], fill=(255, 255, 255, 153))
img = Image.alpha_composite(img, over)

img.resize((size, size), Image.LANCZOS).save(out)
print("saved", out)
