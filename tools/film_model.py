"""
拍立得胶片色彩模型（参考实现）

与 App 内 Kotlin 版 (core/FilmStock.kt + PolaroidRenderer.kt) 数学完全一致，
用途：在电脑上快速试色、出对照图，改好再往 App 里搬。

真实一次成像胶片的三个关键特征（旧版做错的地方就在这里）：
  1. 亮部会"漂白"到纸白 —— 染料在高密度区饱和失效，所以高光是纯白，不是灰
  2. 中间调陡 —— 反差来自 S 曲线，不是拉黑位
  3. 色相是"扭"的 —— 绿往橄榄/黄跑、蓝往青跑、肤色往桃橙跑；
     饱和度随色相变化，而不是整体统一缩放

旧版把"低反差 + 抬黑位 + 降饱和"当拍立得，那是过期胶卷 / 旧扫描件的样子。
"""
import numpy as np
from PIL import Image, ImageFilter

# ---------------------------------------------------------------- 胶片型号

def stock(**kw):
    d = dict(
        wb=0.0,                 # 自动白平衡强度 0~1
        bp=0.02, wp=0.98,       # 黑位 / 白位（映射端点）
        gamma=1.12,             # 中间调 gamma
        scurve=0.20,            # S 曲线强度
        knee=0.80,              # 高光肩部起点
        peak=1.06,              # 到这个输入值时输出纯白（漂白）
        sat=1.15,               # 基础饱和度
        hue_knots=[0, 30, 60, 90, 120, 150, 180, 210, 240, 270, 300, 330, 360],
        sat_by_hue=None,
        rot_by_hue=None,        # 色相旋转（度，色相角坐标）
        rot_scale=1.0,          # 旋转强度系数
        sh_tint=(0, 0, 0),      # 阴影附加色
        hi_tint=(0, 0, 0),      # 高光附加色
        bleach=0.0,             # 高光去饱和量
        bleach_start=0.72,
        halation=0.0, hal_thresh=0.80, hal_warm=(1.0, 0.52, 0.28),
        grain=0.0, vig=0.0,
    )
    d.update(kw)
    if d["sat_by_hue"] is None:
        d["sat_by_hue"] = [1.0] * 13
    if d["rot_by_hue"] is None:
        d["rot_by_hue"] = [0.0] * 13
    return d


KNOTS = [0, 30, 60, 90, 120, 150, 180, 210, 240, 270, 300, 330, 360]

# 宝丽来 600 / i-Type：暖奶油高光、橄榄绿、青绿阴影、桃橙肤色
POLAROID = stock(
    wb=0.30,
    bp=0.032, wp=0.945, gamma=1.09, scurve=0.17, knee=0.80, peak=1.02,
    sat=0.98,
    sat_by_hue=[1.08, 1.12, 1.08, 1.02, 0.96, 0.90, 0.88, 0.90, 0.86, 0.92, 1.00, 1.06, 1.08],
    rot_by_hue=[8, 5, 0, -8, -15, -13, -6, -8, -15, -12, 0, 5, 8],
    sh_tint=(0.000, 0.006, 0.008),
    hi_tint=(0.016, 0.008, -0.018),
    bleach=0.40, bleach_start=0.58,
    halation=0.34, hal_thresh=0.80, hal_warm=(1.0, 0.50, 0.26),
    grain=16, vig=10,
)

# 富士 Instax mini：反差更高、更通透、亮部直接切白、肤色微品红
INSTAX = stock(
    wb=0.55,
    bp=0.012, wp=0.972, gamma=1.12, scurve=0.24, knee=0.84, peak=1.00,
    sat=1.08,
    sat_by_hue=[1.22, 1.26, 1.18, 1.10, 1.12, 1.06, 1.02, 1.02, 1.00, 1.04, 1.14, 1.20, 1.22],
    rot_by_hue=[-3, 0, 2, -4, -6, -5, 0, 0, -8, -6, 2, 0, -3],
    sh_tint=(0.000, 0.003, 0.007),
    hi_tint=(0.007, 0.004, -0.005),
    bleach=0.48, bleach_start=0.60,
    halation=0.20, hal_thresh=0.84, hal_warm=(1.0, 0.58, 0.36),
    grain=11, vig=7,
)

# 过期胶卷：低反差、抬黑位、黄绿交叉偏色、颗粒重
EXPIRED = stock(
    wb=0.15,
    bp=0.105, wp=0.905, gamma=0.94, scurve=-0.06, knee=0.74, peak=1.20,
    sat=0.86,
    sat_by_hue=[0.95, 1.00, 1.02, 1.00, 0.96, 0.88, 0.84, 0.86, 0.82, 0.86, 0.92, 0.94, 0.95],
    rot_by_hue=[4, 6, 4, -2, -8, -6, -2, -4, -6, -4, 2, 4, 4],
    sh_tint=(0.004, 0.016, -0.004),
    hi_tint=(0.014, 0.002, -0.010),
    bleach=0.30, bleach_start=0.55,
    halation=0.46, hal_thresh=0.74, hal_warm=(1.0, 0.54, 0.30),
    grain=34, vig=16,
)

# 冷调（夜间 / 室内冷光）
COOL = stock(
    wb=0.45,
    bp=0.020, wp=0.975, gamma=1.12, scurve=0.20, knee=0.84, peak=1.02,
    sat=0.98,
    sat_by_hue=[1.02, 1.04, 0.98, 0.94, 0.94, 0.94, 0.98, 1.04, 1.12, 1.10, 1.00, 0.98, 1.02],
    rot_by_hue=[-2, 0, 0, -4, -8, -6, 0, 0, -6, -4, 0, 0, -2],
    sh_tint=(-0.004, 0.004, 0.018),
    hi_tint=(0.000, 0.006, 0.010),
    bleach=0.40, bleach_start=0.60,
    halation=0.22, hal_thresh=0.82, hal_warm=(0.9, 0.60, 0.45),
    grain=18, vig=20,
)

# 黑白（暖调银盐）
MONO = stock(
    wb=0.20,
    bp=0.020, wp=0.975, gamma=1.16, scurve=0.30, knee=0.86, peak=1.02,
    sat=0.0,
    sh_tint=(0.006, 0.004, 0.000),
    hi_tint=(0.010, 0.006, -0.002),
    bleach=0.0,
    halation=0.26, hal_thresh=0.80, hal_warm=(1.0, 0.72, 0.52),
    grain=30, vig=18,
)

STOCKS = {"宝丽来": POLAROID, "富士": INSTAX, "过期": EXPIRED, "冷调": COOL, "黑白": MONO}

# ---------------------------------------------------------------- 渲染

_HN = None


def _hue(r, g, b, mx, mn, c):
    """标准色相角 0~360"""
    h = np.zeros_like(r)
    safe = np.maximum(c, 1e-6)
    m = c > 1e-6
    isr = m & (mx == r)
    isg = m & (mx == g) & ~isr
    isb = m & (mx == b) & ~isr & ~isg
    h = np.where(isr, 60 * (((g - b) / safe) % 6), h)
    h = np.where(isg, 60 * (((b - r) / safe) + 2), h)
    h = np.where(isb, 60 * (((r - g) / safe) + 4), h)
    return h


def auto_white_balance(a, strength):
    """灰世界白平衡：用低饱和中间调像素估计光源色偏"""
    if strength <= 0:
        return a
    lum = a[..., 0] * 0.299 + a[..., 1] * 0.587 + a[..., 2] * 0.114
    mx = a.max(2)
    mn = a.min(2)
    sat = np.where(mx > 1e-4, (mx - mn) / np.maximum(mx, 1e-4), 0)
    m = (sat < 0.12) & (lum > 0.18) & (lum < 0.88)
    if m.sum() < 200:
        return a
    mean = a[m].reshape(-1, 3).mean(0)
    mean = np.maximum(mean, 1e-3)
    gain = mean.mean() / mean
    gain = 1.0 + (gain - 1.0) * strength
    return np.clip(a * gain, 0, 1)


def tone_curve(a, s):
    """胶片传递函数：黑位→gamma→S曲线→柔性肩部漂白"""
    x = (a - s["bp"]) / max(1e-4, s["wp"] - s["bp"])
    x = np.clip(x, 0, s["peak"])
    y = x ** s["gamma"]
    y = 0.5 + (y - 0.5) * (1.0 + s["scurve"])
    # 肩部：knee 以上平滑压到 1.0（到 peak 时完全纯白）
    knee = s["knee"]
    over = (y - knee) / max(1e-4, s["peak"] - knee)
    over = np.clip(over, 0, 1)
    shoulder = knee + (1.0 - knee) * (over * over * (3 - 2 * over))
    y = np.where(y > knee, shoulder, y)
    return np.clip(y, 0, 1)


def color_grade(a, s):
    """色相旋转 + 色相相关饱和 + 分离色调 + 高光漂白"""
    y = a[..., 0] * 0.2126 + a[..., 1] * 0.7152 + a[..., 2] * 0.0722
    cr = a[..., 0] - y
    cb = a[..., 2] - y

    sat_mul = np.interp(_hue(a[..., 0], a[..., 1], a[..., 2],
                             a.max(2), a.min(2), a.max(2) - a.min(2)),
                        KNOTS, s["sat_by_hue"]) * s["sat"]
    # 注意：在 (Cr,Cb) 平面里正向旋转是往洋红走，所以这里取负号，
    # 让"正角度 = 色相角增大 = 红→橙→黄→绿→青→蓝"符合直觉
    rot = -np.radians(np.interp(_hue(a[..., 0], a[..., 1], a[..., 2],
                                     a.max(2), a.min(2), a.max(2) - a.min(2)),
                                KNOTS, s["rot_by_hue"]) * s["rot_scale"])

    # 高光漂白：越亮越去饱和（染料饱和失效）
    bl = np.clip((y - s["bleach_start"]) / max(1e-4, 1.0 - s["bleach_start"]), 0, 1)
    sat_mul = sat_mul * (1.0 - s["bleach"] * bl ** 1.25)

    c, si = np.cos(rot), np.sin(rot)
    cr2 = (cr * c - cb * si) * sat_mul
    cb2 = (cr * si + cb * c) * sat_mul
    g2 = y - 0.2973 * cr2 - 0.1010 * cb2
    out = np.stack([y + cr2, g2, y + cb2], axis=-1)

    # 分离色调
    hi = np.clip((y - 0.55) / 0.45, 0, 1) ** 1.5
    sh = np.clip((0.45 - y) / 0.42, 0, 1) ** 1.5
    out += hi[..., None] * np.array(s["hi_tint"])
    out += sh[..., None] * np.array(s["sh_tint"])
    return np.clip(out, 0, 1)


def halation(a, s):
    """高光溢出（乳剂层内散射）：亮部向外渗暖色光晕"""
    if s["halation"] <= 0:
        return a
    lum = a[..., 0] * 0.2126 + a[..., 1] * 0.7152 + a[..., 2] * 0.0722
    mask = np.clip((lum - s["hal_thresh"]) / max(1e-4, 1 - s["hal_thresh"]), 0, 1)
    img = Image.fromarray((mask * 255).astype(np.uint8))
    r1 = max(1, int(a.shape[1] * 0.010))
    m = np.asarray(img.filter(ImageFilter.GaussianBlur(r1))).astype(np.float32) / 255.0
    m2 = np.asarray(img.filter(ImageFilter.GaussianBlur(r1 * 3))).astype(np.float32) / 255.0
    m = m * 0.62 + m2 * 0.38
    tint = np.array(s["hal_warm"])
    return np.clip(a + (m * s["halation"])[..., None] * tint[None, None, :] * 0.55, 0, 1)


def grain_vig(a, s, rng):
    h, w, _ = a.shape
    if s["vig"] > 0:
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        cx, cy = w / 2, h / 2
        d = np.sqrt(((xx - cx) / math_hypot(cx, cy)) ** 2 + ((yy - cy) / math_hypot(cx, cy)) ** 2)
        t = np.clip((d - 0.40) / 0.64, 0, 1)
        f = t * t * (3 - 2 * t)
        a = a * (1 - f[..., None] * s["vig"] / 100.0 * 0.62)
    if s["grain"] > 0:
        n = rng.uniform(-1, 1, (h // 2 + 1, w // 2 + 1)).astype(np.float32)
        n = np.repeat(np.repeat(n, 2, 0), 2, 1)[:h, :w]
        lum = a[..., 0] * 0.2126 + a[..., 1] * 0.7152 + a[..., 2] * 0.0722
        amp = n[..., None] * (s["grain"] / 100.0) * 0.16 * (1 - 0.55 * lum[..., None])
        a = a + amp
    return np.clip(a, 0, 1)


def math_hypot(x, y):
    return float(np.hypot(x, y))


def render(img, s, size=None, seed=7):
    """img: PIL.Image → PIL.Image"""
    if size:
        img = center_crop(img, *size)
    a = np.asarray(img.convert("RGB")).astype(np.float32) / 255.0
    a = auto_white_balance(a, s["wb"])
    a = tone_curve(a, s)
    a = color_grade(a, s)
    a = halation(a, s)
    a = grain_vig(a, s, np.random.RandomState(seed))
    return Image.fromarray((a * 255 + 0.5).astype(np.uint8))


def center_crop(img, w, h):
    iw, ih = img.size
    ta, da = iw / ih, w / h
    if ta > da:
        ch, cw = ih, int(ih * da)
    else:
        cw, ch = iw, int(iw / da)
    l, t = (iw - cw) // 2, (ih - ch) // 2
    return img.crop((l, t, l + cw, t + ch)).resize((w, h), Image.LANCZOS)


def compose(img_small, date=None, w=626, h=938, frame="polaroid"):
    """合成白框相纸"""
    canvas = Image.new("RGB", (w, h), (255, 255, 255))
    if frame == "polaroid":
        px, py, pw, ph = 46, 46, 534, 720
    elif frame == "square":
        px, py, pw, ph = 34, 56, 558, 558
    elif frame == "thin":
        px, py, pw, ph = 22, 22, 582, 894
    else:
        px, py, pw, ph = 0, 0, w, h
    canvas.paste(img_small.resize((pw, ph), Image.LANCZOS), (px, py))
    if date:
        from PIL import ImageDraw, ImageFont
        d = ImageDraw.Draw(canvas)
        try:
            f = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 26)
        except Exception:
            f = ImageFont.load_default()
        tw = d.textlength(date, font=f)
        d.text(((w - tw) / 2, py + ph + (h - py - ph) * 0.42), date, fill=(154, 138, 116), font=f)
    return canvas
