"""清晰度实验台。

回答一个问题：为什么 626x938 的输出看起来糊？
拆成两个变量分别量化 —— 降采样算法、高光弥散半径。

指标：
  grad  = Sobel 梯度均值（局部对比度，人眼"锐"的直接来源）
  hf    = 频谱里 >0.20 cyc/px 的能量占比（细节保留率）
两者都以 LANCZOS 直接缩放为 100% 基准。
"""
import sys
import numpy as np
from PIL import Image

TARGET = (534, 720)  # 拍立得画框的画面区


def load(path):
    return Image.open(path).convert("RGB")


def center_crop(im, w, h):
    sa = im.width / im.height
    da = w / h
    if sa > da:
        ch, cw = im.height, int(im.height * da)
    else:
        cw, ch = im.width, int(im.width / da)
    left, top = (im.width - cw) // 2, (im.height - ch) // 2
    return im.crop((left, top, left + cw, top + ch))


def down_bilinear(im, w, h):
    """单步双线性 —— 等价于 Android Canvas.drawBitmap + FILTER_BITMAP_FLAG"""
    return im.resize((w, h), Image.BILINEAR)


def down_box(im, w, h):
    return im.resize((w, h), Image.BOX)


def down_progressive(im, w, h):
    """逐级减半（每次 box），到 2 倍目标尺寸内再收尾 —— 等价于 mipmap 金字塔"""
    cur = im
    while cur.width // 2 >= w and cur.height // 2 >= h:
        cur = cur.resize((max(1, cur.width // 2), max(1, cur.height // 2)), Image.BOX)
    return cur.resize((w, h), Image.BILINEAR)


def down_lanczos(im, w, h):
    return im.resize((w, h), Image.LANCZOS)


def grad_energy(im):
    a = np.asarray(im.convert("L")).astype(np.float32) / 255.0
    gx = np.zeros_like(a)
    gy = np.zeros_like(a)
    gx[:, 1:-1] = a[:, 2:] - a[:, :-2]
    gy[1:-1, :] = a[2:, :] - a[:-2, :]
    return float(np.sqrt(gx ** 2 + gy ** 2).mean())


def hf_ratio(im):
    a = np.asarray(im.convert("L")).astype(np.float32) / 255.0
    a = a - a.mean()
    f = np.abs(np.fft.rfft2(a)) ** 2
    h, w = a.shape
    fy = np.fft.fftfreq(h)[:, None]
    fx = np.fft.rfftfreq(w)[None, :]
    r = np.sqrt(fx ** 2 + fy ** 2)
    tot = f.sum() + 1e-9
    return float(f[r > 0.20].sum() / tot)


def halation(img, amount, div_near, div_far, mix_far=0.38, tint=(1.0, 0.50, 0.26)):
    """复刻 Kotlin 里的 halationPass，但可调半径"""
    a = np.asarray(img).astype(np.float32) / 255.0
    lum = a @ np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)
    thr = 0.80
    mask = np.clip((lum - thr) / (1 - thr), 0, 1)
    m8 = Image.fromarray((mask * 255).astype(np.uint8))
    near = np.asarray(m8.resize((max(1, img.width // div_near), max(1, img.height // div_near)), Image.BILINEAR)
                      .resize(img.size, Image.BILINEAR)).astype(np.float32) / 255.0
    far = np.asarray(m8.resize((max(1, img.width // div_far), max(1, img.height // div_far)), Image.BILINEAR)
                     .resize(img.size, Image.BILINEAR)).astype(np.float32) / 255.0
    m = near * (1 - mix_far) + far * mix_far
    k = amount * 0.55
    out = a + m[..., None] * (np.array(tint, dtype=np.float32) * k)
    return Image.fromarray((np.clip(out, 0, 1) * 255).astype(np.uint8))


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else \
        "C:/Users/AJun/Documents/leidian9/Pictures/CoolMarket/c2778a281d0cda7d0c21af17f47fa14d.jpeg"
    src = load(path)
    crop = center_crop(src, *TARGET)
    print(f"源图 {src.size}  →  裁切 {crop.size}  →  输出 {TARGET}\n")

    methods = [
        ("单步双线性(旧实现)", down_bilinear),
        ("面积平均 BOX", down_box),
        ("渐进减半(新)", down_progressive),
        ("LANCZOS(基准)", down_lanczos),
    ]
    ref_g = ref_h = None
    print(f"{'降采样方法':22s}{'grad':>9s}{'hf%':>8s}{'相对清晰度':>11s}")
    for name, fn in methods:
        im = fn(crop, *TARGET)
        g, h = grad_energy(im), hf_ratio(im) * 100
        if ref_g is None:
            ref_g, ref_h = g, h
        print(f"{name:22s}{g:9.4f}{h:8.2f}{(g / ref_g * 100):10.1f}%")

    print("\n高光弥散半径对清晰度的影响（基于渐进减半结果）：")
    base = down_progressive(crop, *TARGET)
    print(f"{'弥散配置':34s}{'grad':>9s}{'相对':>8s}")
    for label, amt, dn, df in [
        ("旧: div 12+40, amt .34", 0.34, 12, 40),
        ("收紧: div 12+22, amt .34", 0.34, 12, 22),
        ("收紧: div 10+18, amt .24", 0.24, 10, 18),
        ("极紧: div 8+14, amt .18", 0.18, 8, 14),
        ("无弥散", 0.0, 12, 40),
    ]:
        im = halation(base, amt, dn, df) if amt > 0 else base
        g = grad_energy(im)
        print(f"{label:34s}{g:9.4f}{(g / ref_g * 100):7.1f}%")

    # 出对照图看主观差异
    sheet = Image.new("RGB", (TARGET[0] * 3, TARGET[1]), (20, 20, 22))
    tiles = [
        ("旧 双线性+div40", halation(down_bilinear(crop, *TARGET), 0.34, 12, 40)),
        ("新 渐进+div22", halation(down_progressive(crop, *TARGET), 0.34, 12, 22)),
        ("新 渐进+紧弥散", halation(down_progressive(crop, *TARGET), 0.24, 10, 18)),
    ]
    for i, (_, t) in enumerate(tiles):
        sheet.paste(t, (i * TARGET[0], 0))
    sheet.save("_sharp_cmp.png")
    print("\n对照图 → _sharp_cmp.png（左：旧实现 / 中：仅换降采样 / 右：降采样+收紧弥散）")


if __name__ == "__main__":
    main()
