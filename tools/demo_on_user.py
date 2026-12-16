"""在用户那张已导出的图上做公平对比。

用户手上只有"旧版经典"的导出图，原片在手机相册里。
这里先按旧版经典的数学把它反解回近似原片（旧版的变换基本可逆），
再用新模型重跑 —— 这样对比的是同一张内容，只是调色模型不同。

反解误差集中在被裁剪到 0/1 的像素，用户这张 p99.9 只有 0.89，基本没裁到，可放心用。
"""
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, "tools")
import film_model as fm

W, H = 626, 938
INK = "C:/Users/AJun/.workbuddy/clipboard-images/clipboard-2026-12-11T09-36-04-768Z-cfe158c2.jpg"

# 旧版"经典"的固定参数
GAIN = 2 ** (6 / 100 * 0.9)
RG, BG = 1 + 0.20 * 0.10, 1 - 0.20 * 0.10
CON = 1 + (-16) / 100 * 0.55
FADE = 20 / 100 * 0.92
SAT = 1 + (-6) / 100 * 0.85


def _invert_lut(ch_gain):
    grid = np.linspace(0, 1.4, 6000)
    roll = grid - 0.115 * grid ** 4
    lut = np.zeros(256, np.float32)
    for i in range(256):
        v = i / 255.0
        # 1. 反褪色（线性）
        v = (v - FADE * 0.085) / (1 - FADE + FADE * 0.86)
        # 2. 反高光滚降（v - 0.115v^4 单调，查表反解）
        v = np.interp(v, roll, grid)
        # 3. 反对比
        v = (v - 0.46) / CON + 0.46
        # 4. 反增益
        v = v / (GAIN * ch_gain)
        lut[i] = v
    return lut


LR, LG, LB = _invert_lut(RG), _invert_lut(1.0), _invert_lut(BG)


def recover(path):
    """反解出近似原片"""
    a = np.asarray(Image.open(path).convert("RGB")).astype(np.float32) / 255.0
    out = np.empty_like(a)
    for i, lut in enumerate([LR, LG, LB]):
        idx = np.clip((a[..., i] * 255).astype(np.int32), 0, 255)
        out[..., i] = lut[idx]
    out = np.clip(out, 0, 1)

    lum = out @ np.array([0.2126, 0.7152, 0.0722], np.float32)
    # 反淡化色调（旧版 hi/shad 附加量）
    hw, sc = 0.026 + 0.030 * 0.10, 0.020 - 0.014 * 0.10
    hi = np.clip((lum - 0.55) / 0.45, 0, 1)
    sh = 1 - np.clip((lum - 0.04) / 0.44, 0, 1)
    out[..., 0] -= hi * hw - sh * sc * 0.45
    out[..., 1] -= hi * hw * 0.32 + sh * sc * 0.55
    out[..., 2] -= -hi * hw * 0.85 + sh * sc
    # 反饱和度
    lum = out @ np.array([0.2126, 0.7152, 0.0722], np.float32)
    out = lum[..., None] + (out - lum[..., None]) / SAT
    return Image.fromarray((np.clip(out, 0, 1) * 255 + 0.5).astype(np.uint8))


def label(img, text):
    out = img.copy()
    d = ImageDraw.Draw(out)
    try:
        f = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 26)
    except Exception:
        f = ImageFont.load_default()
    tw = d.textlength(text, font=f)
    d.rectangle([0, 0, tw + 24, 38], fill=(0, 0, 0))
    d.text((12, 4), text, fill=(255, 235, 120), font=f)
    return out


def main():
    src = sys.argv[1] if len(sys.argv) > 1 else INK
    out = sys.argv[2] if len(sys.argv) > 2 else "_user_cmp.png"
    src_img = Image.open(src).convert("RGB")
    rec = recover(src)

    tiles = [("你的导出（旧·经典）", src_img), ("反解的原片", rec)]
    for name in ["宝丽来", "富士"]:
        tiles.append((name, fm.render(rec, fm.STOCKS[name], (W, H))))

    sheet = Image.new("RGB", (W * len(tiles), H), (18, 18, 20))
    for i, (n, t) in enumerate(tiles):
        sheet.paste(label(t.resize((W, H), Image.LANCZOS), n), (i * W, 0))
    sheet.save(out)
    print("saved", out, sheet.size)


if __name__ == "__main__":
    main()
