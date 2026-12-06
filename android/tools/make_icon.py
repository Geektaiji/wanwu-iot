#!/usr/bin/env python3
"""万物互联 · 科技感 IoT 图标生成器（纯 PIL，超采样 + 加色辉光）

产物：
  art_1024.png            方形主图（旧版 launcher / 商店图标）
  art_round_1024.png      圆形
  art_fg_1024.png         自适应图标前景（透明底，内容收进安全区）
  res/mipmap-*/ic_launcher.png / _round.png / _foreground.png
"""
import math
import os
from PIL import Image, ImageDraw, ImageFilter, ImageChops

S = 1024          # 逻辑尺寸
SS = 4            # 超采样倍数
W = S * SS

CYAN = (34, 211, 238)
BLUE = (59, 130, 246)
TEAL = (6, 182, 212)
PALE = (165, 243, 252)
WHITE = (236, 254, 255)
BG_TOP = (3, 7, 18)
BG_BOT = (8, 24, 46)


def sc(*v):
    return [x * SS for x in v]


def mix(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def radial_glow(size, cx, cy, radius, color, power=2.2, steps=40):
    """从中心向外衰减的辉光"""
    img = Image.new("RGB", size, (0, 0, 0))
    d = ImageDraw.Draw(img)
    for i in range(steps):
        t = i / steps                       # 0 = 外圈, 1 = 中心
        r = radius * (1 - t)
        a = (1 - t) ** power
        c = tuple(min(255, int(col * a)) for col in color)
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=c)
    return img.filter(ImageFilter.GaussianBlur(radius * 0.10))


def background():
    """深空蓝渐变 + 中心辉光 + 电路网格"""
    img = Image.new("RGB", (W, W), BG_TOP)
    d = ImageDraw.Draw(img)
    step = max(2, W // 512)
    for y in range(0, W, step):
        t = y / W
        d.rectangle([0, y, W, y + step], fill=mix(BG_TOP, BG_BOT, t ** 1.2))

    img = ImageChops.add(img, radial_glow((W, W), W * 0.5, W * 0.47, W * 0.52,
                                          (7, 40, 62), power=3.2))
    # 更紧的冷光核
    img = ImageChops.add(img, radial_glow((W, W), W * 0.5, W * 0.45, W * 0.24,
                                          (5, 30, 50), power=3.4))

    g = Image.new("RGB", (W, W), (0, 0, 0))
    gd = ImageDraw.Draw(g)
    n = 16
    for i in range(n + 1):
        p = W * i / n
        gd.line([(p, 0), (p, W)], fill=(6, 26, 42), width=max(1, int(1.2 * SS)))
        gd.line([(0, p), (W, p)], fill=(6, 26, 42), width=max(1, int(1.2 * SS)))
    # 网格只在中间亮一点，边缘压暗
    mask = radial_glow((W, W), W * 0.5, W * 0.5, W * 0.62, (255, 255, 255), power=1.6)
    mask = mask.convert("L").point(lambda v: int(v * 0.55))
    img = Image.composite(ImageChops.add(img, g), img, mask)
    return img


def glow_line(dst, pts, color, width, blur):
    """在独立图层画线，模糊后加色叠回"""
    layer = Image.new("RGB", (W, W), (0, 0, 0))
    ld = ImageDraw.Draw(layer)
    ld.line(pts, fill=color, width=int(width * SS), joint="curve")
    dst[:] = ImageChops.add(dst, layer.filter(ImageFilter.GaussianBlur(blur * SS)))


def draw_motif(img, s=1.0, hud=True, fg=False):
    """核心图案：中心芯片 + 6 个环绕节点 + 电路连线 + 外圈刻度
    走「细亮线 + 暗底 + 小辉光」的克制风格，避免糊成一团
    """
    cx = cy = W / 2
    ring = 286 * SS * s
    hub = 128 * SS * s
    node = 22 * SS * s

    d = ImageDraw.Draw(img)
    add = Image.new("RGB", (W, W), (0, 0, 0))
    lw = lambda v: max(1, int(v * SS * s))

    # 外圈六边形框（物联网/芯片感），只在顶点处断开
    hexr = 386 * SS * s
    hexpts = [(cx + hexr * math.cos(math.radians(-90 + i * 60)),
               cy + hexr * math.sin(math.radians(-90 + i * 60))) for i in range(6)]
    for i in range(6):
        a, b = hexpts[i], hexpts[(i + 1) % 6]
        d.line([a, b], fill=(16, 48, 68), width=lw(2.0))

    # 轨道圆（虚线感）+ 刻度
    for i in range(72):
        if i % 6 == 3:
            continue
        a0 = i * 5
        d.arc([cx - ring, cy - ring, cx + ring, cy + ring], a0, a0 + 3.4,
              fill=(22, 70, 96), width=lw(2.2))
    for i in range(24):
        a = math.radians(i * 15)
        r0 = ring * 1.06
        r1 = r0 + (14 * SS * s if i % 2 == 0 else 7 * SS * s)
        d.line([(cx + r0 * math.cos(a), cy + r0 * math.sin(a)),
                (cx + r1 * math.cos(a), cy + r1 * math.sin(a))],
               fill=(30, 92, 122) if i % 2 == 0 else (18, 54, 76), width=lw(1.8))

    # 6 个节点 + 连线
    for i in range(6):
        a = math.radians(-90 + i * 60)
        nx, ny = cx + ring * math.cos(a), cy + ring * math.sin(a)

        # 连线：中心亮 → 节点端暗
        seg = 20
        for k in range(seg):
            t0, t1 = k / seg, (k + 1) / seg
            c = mix((170, 250, 255), (22, 78, 108), t0 ** 0.75)
            d.line([(cx + (nx - cx) * t0, cy + (ny - cy) * t0),
                    (cx + (nx - cx) * t1, cy + (ny - cy) * t1)],
                   fill=c, width=lw(3.2))
        # 节点：双层环 + 中心点
        d.ellipse([nx - node, ny - node, nx + node, ny + node],
                  fill=(8, 26, 42), outline=(120, 246, 255), width=lw(3.0))
        d.ellipse([nx - node * 2.1, ny - node * 2.1, nx + node * 2.1, ny + node * 2.1],
                  outline=(40, 116, 150), width=lw(1.6))
        d.ellipse([nx - node * 0.42, ny - node * 0.42,
                   nx + node * 0.42, ny + node * 0.42], fill=WHITE)
        add = ImageChops.add(add, radial_glow((W, W), nx, ny, node * 2.6,
                                              (14, 74, 104), power=3.4))

    # 中心芯片
    rr = 32 * SS * s
    box = [cx - hub, cy - hub, cx + hub, cy + hub]
    d.rounded_rectangle(box, radius=rr, fill=(5, 14, 26))
    d.rounded_rectangle(box, radius=rr, outline=(90, 238, 255), width=lw(4.0))
    # 芯片内部：中心偏上的冷光，让符号浮起来
    add = ImageChops.add(add, radial_glow((W, W), cx, cy, hub * 0.95,
                                          (16, 78, 108), power=2.0))
    d.rounded_rectangle([box[0] + 10 * SS * s, box[1] + 10 * SS * s,
                         box[2] - 10 * SS * s, box[3] - 10 * SS * s],
                        radius=rr * 0.7, outline=(20, 62, 88), width=lw(1.4))
    add = ImageChops.add(add, radial_glow((W, W), cx, cy, hub * 1.5,
                                          (10, 62, 90), power=3.2))

    # 芯片内符号：三条臂汇到中心 + 三个端点（互联）
    arm = 46 * SS * s
    tips = [(cx, cy - arm * 1.18), (cx - arm * 1.02, cy + arm * 0.74),
            (cx + arm * 1.02, cy + arm * 0.74)]
    for p in tips:
        d.line([(cx, cy), p], fill=(96, 214, 240), width=lw(3.0))
    for a, b in ((tips[0], tips[1]), (tips[1], tips[2]), (tips[2], tips[0])):
        d.line([a, b], fill=(16, 58, 82), width=lw(1.6))
    d.ellipse([cx - 14 * SS * s, cy - 14 * SS * s,
               cx + 14 * SS * s, cy + 14 * SS * s], fill=WHITE)
    for p in tips:
        r = 10 * SS * s
        d.ellipse([p[0] - r, p[1] - r, p[0] + r, p[1] + r], fill=CYAN)

    img = ImageChops.add(img, add)
    return img


def squircle_mask(size, radius_ratio=0.215):
    m = Image.new("L", (size, size), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, size - 1, size - 1],
                                        radius=int(size * radius_ratio), fill=255)
    return m


def circle_mask(size, inset=0):
    m = Image.new("L", (size, size), 0)
    ImageDraw.Draw(m).ellipse([inset, inset, size - 1 - inset, size - 1 - inset], fill=255)
    return m


def main():
    out = os.path.dirname(os.path.abspath(__file__))
    res = os.path.join(os.path.dirname(out), "app/src/main/res")

    # ---- ① 背景层（渐变 + 光晕 + 网格，无图案）----
    bg = background().resize((S, S), Image.LANCZOS)
    bg.save(os.path.join(out, "art_bg_1024.png"))

    # ---- ② 主图 = 背景 + 图案（旧版 launcher / 商店图）----
    tmp = background()
    art = draw_motif(tmp, 1.0).resize((S, S), Image.LANCZOS)
    art.save(os.path.join(out, "art_1024.png"))

    sq = art.convert("RGBA")
    sq.putalpha(squircle_mask(S))
    ImageDraw.Draw(sq).rounded_rectangle([1, 1, S - 2, S - 2], radius=int(S * 0.215),
                                        outline=(40, 120, 160, 100), width=3)
    sq.save(os.path.join(out, "art_square_1024.png"))

    rnd = art.convert("RGBA")
    rnd.putalpha(circle_mask(S))
    rnd.save(os.path.join(out, "art_round_1024.png"))

    # ---- ③ 前景层（透明底，只留图案；自适应图标用）----
    fg = Image.new("RGB", (W, W), (0, 0, 0))
    fg = draw_motif(fg, 0.86, hud=True)
    fg_img = fg.resize((S, S), Image.LANCZOS).convert("RGBA")
    lum = fg_img.convert("L")
    # 暗处透明、亮处实心；留一点柔边给辉光
    alpha = lum.point(lambda v: 0 if v < 6 else min(255, int(v * 3.4 + 24)))
    fg_img.putalpha(alpha)
    fg_img.save(os.path.join(out, "art_fg_1024.png"))

    # ---- ④ 各密度 ----
    legacy = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    fgsz = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
    for d, size in legacy.items():
        dd = os.path.join(res, "mipmap-" + d)
        os.makedirs(dd, exist_ok=True)
        sq.resize((size, size), Image.LANCZOS).save(os.path.join(dd, "ic_launcher.png"))
        rnd.resize((size, size), Image.LANCZOS).save(os.path.join(dd, "ic_launcher_round.png"))
        bg.resize((fgsz[d], fgsz[d]), Image.LANCZOS).save(
            os.path.join(dd, "ic_launcher_background.png"))
        fg_img.resize((fgsz[d], fgsz[d]), Image.LANCZOS).save(
            os.path.join(dd, "ic_launcher_foreground.png"))

    art.resize((512, 512), Image.LANCZOS).save(os.path.join(out, "store_512.png"))
    print("生成完成")


if __name__ == "__main__":
    main()
