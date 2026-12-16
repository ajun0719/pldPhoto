"""锐度对照实验：1:1 裁切，直接看像素级清晰度。

对比
  A 现状：534x720 单步双线性 + 无锐化 + div40 弥散 + 2px 颗粒
  B 改后：567x764 渐进降采样 + 输出锐化 + 紧弥散 + 细颗粒
"""
import numpy as np
from PIL import Image, ImageFilter

SRC = "C:/Users/AJun/Documents/leidian9/Pictures/CoolMarket/c2778a281d0cda7d0c21af17f47fa14d.jpeg"


def center_crop(im, w, h):
    sa, da = im.width / im.height, w / h
    if sa > da:
        ch, cw = im.height, int(im.height * da)
    else:
        cw, ch = im.width, int(im.width / da)
    left, top = (im.width - cw) // 2, (im.height - ch) // 2
    return im.crop((left, top, left + cw, top + ch))


def down_bilinear(im, w, h):
    return im.resize((w, h), Image.BILINEAR)


def down_progressive(im, w, h):
    cur = im
    while cur.width // 2 >= w and cur.height // 2 >= h:
        cur = cur.resize((max(1, cur.width // 2), max(1, cur.height // 2)), Image.BOX)
    return cur.resize((w, h), Image.BILINEAR)


def usm(im, amount, radius=1.0):
    """USM = 原图 + amount*(原图 - 模糊)"""
    blur = im.filter(ImageFilter.GaussianBlur(radius))
    a = np.asarray(im).astype(np.float32)
    b = np.asarray(blur).astype(np.float32)
    return Image.fromarray(np.clip(a + amount * (a - b), 0, 255).astype(np.uint8))


def grain(im, amount, block=2):
    a = np.asarray(im).astype(np.float32)
    h, w, _ = a.shape
    rnd = np.random.RandomState(20261211).uniform(-1, 1, (h // block + 2, w // block + 2)).astype(np.float32)
    tile = np.repeat(np.repeat(rnd, block, 0), block, 1)[:h, :w]
    lum = a @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32) / 255.0
    amp = tile[..., None] * amount * 0.16 * (1 - 0.55 * lum[..., None])
    return Image.fromarray(np.clip(a + amp * 255, 0, 255).astype(np.uint8))


def halation(im, amount, dn, df):
    a = np.asarray(im).astype(np.float32) / 255.0
    lum = a @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
    mask = np.clip((lum - 0.80) / 0.20, 0, 1)
    m8 = Image.fromarray((mask * 255).astype(np.uint8))
    near = np.asarray(m8.resize((max(1, im.width // dn), max(1, im.height // dn)), Image.BILINEAR)
                      .resize(im.size, Image.BILINEAR)).astype(np.float32) / 255
    far = np.asarray(m8.resize((max(1, im.width // df), max(1, im.height // df)), Image.BILINEAR)
                     .resize(im.size, Image.BILINEAR)).astype(np.float32) / 255
    m = near * 0.62 + far * 0.38
    out = a + m[..., None] * (np.array([1.0, 0.50, 0.26], np.float32) * amount * 0.55)
    return Image.fromarray((np.clip(out, 0, 1) * 255).astype(np.uint8))


def grad(im):
    a = np.asarray(im.convert("L")).astype(np.float32) / 255
    gx = np.zeros_like(a); gy = np.zeros_like(a)
    gx[:, 1:-1] = a[:, 2:] - a[:, :-2]
    gy[1:-1, :] = a[2:, :] - a[:-2, :]
    return float(np.sqrt(gx ** 2 + gy ** 2).mean())


src = Image.open(SRC).convert("RGB")

# A 现状
a = down_bilinear(center_crop(src, 534, 720), 534, 720)
a = halation(a, 0.34, 12, 40)
a = grain(a, 0.16, 2)

# B 改后
b = down_progressive(center_crop(src, 567, 764), 567, 764)
b = halation(b, 0.22, 10, 18)
b = usm(b, 0.55, 0.8)
b = grain(b, 0.07, 1)

print("grad  A(现状)=%.4f   B(改后)=%.4f   提升 %.0f%%" % (grad(a), grad(b), (grad(b) / grad(a) - 1) * 100))

# 取人脸区 1:1 对比（同一物理区域）
boxA = (150, 200, 470, 520)
boxB = (159, 212, 499, 552)  # 按比例换算到 567x764
ca = a.crop(boxA)
cb = b.crop(boxB).resize(ca.size, Image.LANCZOS)
sheet = Image.new("RGB", (ca.width * 2 + 12, ca.height), (18, 18, 20))
sheet.paste(ca, (0, 0))
sheet.paste(cb, (ca.width + 12, 0))
sheet.resize((sheet.width * 2, sheet.height * 2), Image.NEAREST).save("_sharp_face.png")

# 全图并排（各自 1:1）
full = Image.new("RGB", (a.width + b.width + 10, max(a.height, b.height)), (18, 18, 20))
full.paste(a, (0, 0)); full.paste(b, (a.width + 10, 0))
full.save("_sharp_full.png")
print("→ _sharp_face.png（左现状/右改后，2x 最近邻放大看像素）  _sharp_full.png")
