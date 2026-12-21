"""Draws the launcher banner (320x180 @xhdpi) and icons for Fronts.co TV. Original artwork."""
import math, random, sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = sys.argv[1]
SERIF = "/usr/share/fonts/google-noto/NotoSerif-Bold.ttf"
SANS = "/usr/share/fonts/google-noto/NotoSans-SemiBold.ttf"
AMBER = (217, 179, 108)
EMBER = (232, 106, 64)

def gradient(w, h, top, bottom):
    im = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(im)
    for y in range(h):
        t = y / (h - 1)
        d.line([(0, y), (w, y)], fill=tuple(int(a + (b - a) * t) for a, b in zip(top, bottom)))
    return im

def contours(w, h, seed, alpha, scale):
    """Topographic-map contour lines from a smooth random field."""
    rnd = random.Random(seed)
    bumps = [(rnd.uniform(0, w), rnd.uniform(0, h), rnd.uniform(0.25, 0.6) * w, rnd.choice([-1, 1]) * rnd.uniform(0.6, 1.0)) for _ in range(7)]
    def f(x, y):
        return sum(a * math.exp(-((x - cx) ** 2 + (y - cy) ** 2) / (2 * (s * 0.45) ** 2)) for cx, cy, s, a in bumps)
    lay = Image.new("L", (w, h), 0)
    px = lay.load()
    step = 2
    for y in range(0, h, step):
        for x in range(0, w, step):
            v = f(x, y) * 9
            if abs(v - round(v)) < 0.06 * scale:
                for dy in range(step):
                    for dx in range(step):
                        if x + dx < w and y + dy < h:
                            px[x + dx, y + dy] = alpha
    return lay.filter(ImageFilter.GaussianBlur(0.8))

def front_line(d, c, r, width, color):
    """A smooth weather-map style front: a gentle S-curve with barbs on one side."""
    pts = []
    n = 120
    for i in range(n + 1):
        t = i / n
        x = c - r * 0.80 + t * r * 1.60
        y = c + r * (0.10 * math.sin(t * math.pi * 2.2 + 0.4) - 0.08 * (t - 0.5))
        pts.append((x, y))
    d.line(pts, fill=color, width=width, joint="curve")
    for k in range(5):
        i = int((k + 0.75) * n / 5.6)
        (x1, y1), (x2, y2) = pts[i - 3], pts[i + 3]
        ang = math.atan2(y2 - y1, x2 - x1)
        nx, ny = math.sin(ang), -math.cos(ang)
        mx, my = pts[i]
        s = width * 1.6
        tri = [(mx - math.cos(ang) * s, my - math.sin(ang) * s),
               (mx + math.cos(ang) * s, my + math.sin(ang) * s),
               (mx + nx * s * 1.7, my + ny * s * 1.7)]
        d.polygon(tri, fill=color)

def emblem(size, ss=4):
    S = size * ss
    im = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    r = S * 0.46
    c = S / 2
    d.ellipse([c - r, c - r, c + r, c + r], fill=(16, 24, 36, 255))
    # graticule, clipped to the disc
    g = Image.new("RGBA", (S, S), (0, 0, 0, 0)); gd = ImageDraw.Draw(g)
    for k in (-0.5, 0, 0.5):
        gd.line([(c - r, c + k * r), (c + r, c + k * r)], fill=(255, 255, 255, 34), width=int(S * 0.007))
        gd.line([(c + k * r, c - r), (c + k * r, c + r)], fill=(255, 255, 255, 34), width=int(S * 0.007))
    m = Image.new("L", (S, S), 0); ImageDraw.Draw(m).ellipse([c - r * 0.97, c - r * 0.97, c + r * 0.97, c + r * 0.97], fill=255)
    im.paste(g, (0, 0), Image.composite(g.getchannel("A"), Image.new("L", (S, S), 0), m))
    d = ImageDraw.Draw(im)
    front_line(d, c, r, int(S * 0.032), EMBER + (255,))
    d.ellipse([c - r, c - r, c + r, c + r], outline=AMBER + (255,), width=int(S * 0.028))
    return im.resize((size, size), Image.LANCZOS)

def banner(w=320, h=180, ss=4):
    W, H = w * ss, h * ss
    im = gradient(W, H, (18, 26, 40), (9, 12, 18)).convert("RGBA")
    topo = contours(W, H, 7, 70, 1.0)
    im.paste((120, 150, 180, 255), (0, 0), topo)
    # vignette
    vig = Image.new("L", (W, H), 0)
    ImageDraw.Draw(vig).ellipse([-W * 0.2, -H * 0.4, W * 1.2, H * 1.4], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(W * 0.08))
    dark = Image.new("RGBA", (W, H), (5, 7, 11, 255))
    im = Image.composite(im, dark, vig)
    e = emblem(int(H * 0.54), 1)
    im.alpha_composite(e, (int(W * 0.06), int((H - e.height) / 2)))
    d = ImageDraw.Draw(im)
    f1 = ImageFont.truetype(SERIF, int(H * 0.14))
    x = int(W * 0.06 + e.width + W * 0.045)
    word = "FRONTS.CO"
    # letter-spaced wordmark
    cx = x
    y = int(H * 0.33)
    for ch in word:
        d.text((cx, y), ch, font=f1, fill=(244, 241, 234, 255))
        cx += d.textlength(ch, font=f1) + H * 0.006
    f2 = ImageFont.truetype(SANS, int(H * 0.085))
    d.text((x + 2, int(H * 0.57)), "T V", font=f2, fill=AMBER + (255,))
    rule_y = int(H * 0.625)
    tv_w = d.textlength("T V", font=f2)
    d.line([(x + tv_w + H * 0.06, rule_y), (cx - H * 0.01, rule_y)], fill=AMBER + (140,), width=max(2, ss))
    return im.resize((w, h), Image.LANCZOS).convert("RGB")

def icon(px):
    im = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    bg = gradient(px, px, (20, 30, 46), (9, 12, 18)).convert("RGBA")
    mask = Image.new("L", (px, px), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, px - 1, px - 1], radius=px * 0.22, fill=255)
    im.paste(bg, (0, 0), mask)
    e = emblem(int(px * 0.8))
    im.alpha_composite(e, (int(px * 0.1), int(px * 0.1)))
    return im

banner(320, 180).save(f"{OUT}/drawable-xhdpi/banner.png")
banner(640, 360).save(f"{OUT}/../../../../art/banner-preview.png")
for d, px in [("mipmap-mdpi", 48), ("mipmap-hdpi", 72), ("mipmap-xhdpi", 96), ("mipmap-xxhdpi", 144), ("mipmap-xxxhdpi", 192)]:
    import os; os.makedirs(f"{OUT}/{d}", exist_ok=True)
    icon(px).save(f"{OUT}/{d}/ic_launcher.png")
print("ok")
