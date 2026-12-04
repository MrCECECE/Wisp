"""Генератор легаси-иконок Wisp (WebP для API 24-25).

Повторяет геометрию adaptive icon: плита с радиальным градиентом,
блик и W со штрихом 10 и градиентом палитры.
Запуск:  python docs/logo/generate_icons.py
"""

import math
import os

from PIL import Image, ImageDraw

SS = 4  # суперсэмплинг

PLATE_CENTER = (28.08, 17.28)
PLATE_RADIUS = 105.84
PLATE_STOPS = [
    (0.00, (0x4A, 0x22, 0x60)),
    (0.55, (0x25, 0x12, 0x2F)),
    (1.00, (0x12, 0x09, 0x17)),
]

SHEEN_END = (59.4, 64.8)
SHEEN_ALPHA = 0.07
SHEEN_SPAN = 0.45

W_POINTS = [(32.5, 40), (43.5, 68), (54, 49), (64.5, 68), (75.5, 40)]
W_STROKE = 10
W_STOPS = [
    (0.00, (0xFF, 0xD9, 0xF3)),
    (0.55, (0xFF, 0x9C, 0xE9)),
    (1.00, (0xB5, 0x65, 0xD9)),
]

SIZES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RES = os.path.join(ROOT, "app", "src", "main", "res")


def stop_color(stops, t):
    t = min(max(t, 0.0), 1.0)
    for (o1, c1), (o2, c2) in zip(stops, stops[1:]):
        if t <= o2:
            k = 0.0 if o2 == o1 else (t - o1) / (o2 - o1)
            return tuple(round(a + (b - a) * k) for a, b in zip(c1, c2))
    return stops[-1][1]


def build_plate():
    side = 108 * SS
    img = Image.new("RGB", (side, side))
    px = img.load()
    sx, sy = SHEEN_END
    sden = sx * sx + sy * sy

    for y in range(side):
        v = (y + 0.5) / SS
        for x in range(side):
            u = (x + 0.5) / SS
            dist = math.hypot(u - PLATE_CENTER[0], v - PLATE_CENTER[1]) / PLATE_RADIUS
            r, g, b = stop_color(PLATE_STOPS, dist)

            p = (u * sx + v * sy) / sden
            if p < SHEEN_SPAN:
                a = SHEEN_ALPHA * (1.0 - p / SHEEN_SPAN)
                r += (255 - r) * a
                g += (255 - g) * a
                b += (255 - b) * a

            px[x, y] = (round(r), round(g), round(b))
    return img


def build_w():
    side = 108 * SS
    points = [(x * SS, y * SS) for x, y in W_POINTS]

    mask = Image.new("L", (side, side), 0)
    draw = ImageDraw.Draw(mask)
    draw.line(points, fill=255, width=round(W_STROKE * SS), joint="curve")
    radius = W_STROKE * SS / 2
    for x, y in (points[0], points[-1]):
        draw.ellipse([x - radius, y - radius, x + radius, y + radius], fill=255)

    grad = Image.new("RGB", (side, side))
    gpx = grad.load()
    x0, y0 = W_POINTS[0]
    x1, y1 = W_POINTS[-1]
    vx, vy = x1 - x0, y1 - y0
    den = vx * vx + vy * vy

    for y in range(side):
        v = (y + 0.5) / SS
        for x in range(side):
            u = (x + 0.5) / SS
            t = ((u - x0) * vx + (v - y0) * vy) / den
            gpx[x, y] = stop_color(W_STOPS, t)

    layer = Image.new("RGBA", (side, side))
    layer.paste(grad, (0, 0), mask)
    return layer


def corner_mask(size, round_icon):
    big = size * SS
    mask = Image.new("L", (big, big), 0)
    draw = ImageDraw.Draw(mask)
    if round_icon:
        draw.ellipse([0, 0, big - 1, big - 1], fill=255)
    else:
        radius = round(big * 0.26)
        draw.rounded_rectangle([0, 0, big - 1, big - 1], radius=radius, fill=255)
    return mask.resize((size, size), Image.LANCZOS)


def main():
    plate = build_plate().convert("RGBA")
    plate.alpha_composite(build_w())

    for density, size in SIZES.items():
        folder = os.path.join(RES, f"mipmap-{density}")
        os.makedirs(folder, exist_ok=True)
        scaled = plate.resize((size, size), Image.LANCZOS)
        for name, round_icon in (("ic_launcher", False), ("ic_launcher_round", True)):
            icon = Image.new("RGBA", (size, size), (0, 0, 0, 0))
            icon.paste(scaled, (0, 0), corner_mask(size, round_icon))
            icon.save(
                os.path.join(folder, f"{name}.webp"),
                "WEBP",
                lossless=True,
                quality=100,
                method=6,
            )
        print(f"{density}: {size}px")


if __name__ == "__main__":
    main()
