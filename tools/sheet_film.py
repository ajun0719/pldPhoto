"""生成胶片型号对照图"""
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, "tools")
import film_model as fm

W, H = 626, 938
IW, IH = 534, 720


def old_classic(img):
    """旧版"经典"滤镜的等效实现，用于新旧对比"""
    a = np.asarray(fm.center_crop(img, IW, IH).convert("RGB")).astype(np.float32) / 255.0
    # 曝光 +6 → gain, 对比 -16, 褪色 20, 饱和 -6, 色温 +10
    gain = 2 ** (6 / 100 * 0.9)
    t = 10 / 100
    rg, bg = 1 + 0.20 * t, 1 - 0.20 * t
    c = 1 + (-16) / 100 * 0.55
    fade = 20 / 100 * 0.92
    for i, ch in enumerate([rg, 1.0, bg]):
        v = a[..., i] * gain * ch
        v = (v - 0.46) * c + 0.46
        v = np.clip(v, 0, 1.4)
        v -= 0.115 * v ** 4
        v = v * (1 - fade) + fade * (0.085 + v * 0.86)
        a[..., i] = np.clip(v, 0, 1)
    lum = a[..., 0] * 0.2126 + a[..., 1] * 0.7152 + a[..., 2] * 0.0722
    sat = 1 + (-6) / 100 * 0.85
    a = np.clip(lum[..., None] + (a - lum[..., None]) * sat, 0, 1)
    hi = np.clip((lum - 0.55) / 0.45, 0, 1)
    sh = 1 - np.clip((lum - 0.04) / 0.44, 0, 1)
    hw, sc = 0.026 + 0.030 * (10 / 100), 0.020 - 0.014 * (10 / 100)
    a[..., 0] += hi * hw - sh * sc * 0.45
    a[..., 1] += hi * hw * 0.32 + sh * sc * 0.55
    a[..., 2] += -hi * hw * 0.85 + sh * sc
    a = np.clip(a, 0, 1)
    return fm.grain_vig(a, dict(vig=14, grain=22), np.random.RandomState(7))


def tile(img, label, date="2026.12.11"):
    return fm.compose(img, date, frame="polaroid") if img.size == (IW, IH) else img


def label(img, text):
    out = img.copy()
    d = ImageDraw.Draw(out)
    try:
        f = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 30)
    except Exception:
        f = ImageFont.load_default()
    d.text((16, 10), text, fill=(255, 80, 60), font=f)
    return out


def main():
    src = sys.argv[1] if len(sys.argv) > 1 else \
        "C:/Users/AJun/Documents/leidian9/Pictures/CoolMarket/c2778a281d0cda7d0c21af17f47fa14d.jpeg"
    out = sys.argv[2] if len(sys.argv) > 2 else "_sheet_film.png"
    im = Image.open(src)

    tiles = [("原片", fm.compose(fm.center_crop(im, IW, IH), "2026.12.11"))]

    # 旧版经典
    old = old_classic(im)
    c = Image.new("RGB", (W, H), (255, 255, 255))
    c.paste(Image.fromarray((old * 255 + .5).astype(np.uint8)), (46, 46))
    tiles.append(("旧·经典", fm.compose(Image.fromarray((old * 255 + .5).astype(np.uint8)), "2026.12.11")))

    for name, s in fm.STOCKS.items():
        tiles.append((name, fm.compose(fm.render(im, s, (IW, IH)), "2026.12.11")))

    cols = 4
    rows = (len(tiles) + cols - 1) // cols
    sheet = Image.new("RGB", (W * cols, H * rows), (18, 18, 20))
    for i, (name, t) in enumerate(tiles):
        x, y = (i % cols) * W, (i // cols) * H
        sheet.paste(label(t, name), (x, y))
    sheet.save(out)
    print("saved", out, sheet.size)


if __name__ == "__main__":
    main()
