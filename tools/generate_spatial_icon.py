#!/usr/bin/env python3
"""Render BiliSpace launch assets. Run with Python 3, Pillow >= 10.1, NumPy and SciPy.

The preview uses Noto Sans CJK SC if installed, otherwise Pillow's default font.
All geometry and shading distances are in final image pixels.
"""
from pathlib import Path
from shutil import which
from subprocess import check_output

import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import distance_transform_edt

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
SIZE, SS = 1024, 3
PINK, BLUE = "FB7299", "00AEEC"


def rgb(hex_code):
    return np.array(list(bytes.fromhex(hex_code)), dtype=np.float32)


def mix(a, b, t):
    a = rgb(a) if isinstance(a, str) else a
    b = rgb(b) if isinstance(b, str) else b
    return a + (b - a) * np.clip(t, 0, 1)[..., None]


def ramp(t, stops):
    positions, colors = zip(*stops)
    channels = np.array([rgb(c) for c in colors]).T
    return np.stack([np.interp(t, positions, c) for c in channels], -1).astype('f')


def coverage(d):
    return np.clip(d + .5, 0, 1)


def bell(x, width):
    return np.exp(-0.5 * (x / width) ** 2)


def glow(x, y, cx, cy, w, h):
    return bell(x - cx, w) * bell(y - cy, h)


def over(canvas, color, alpha):
    """Accumulate premultiplied RGB so transparent edges downsample cleanly."""
    alpha = np.clip(alpha, 0, 1)[..., None]
    canvas *= 1 - alpha
    canvas[..., :3] += (rgb(color) if isinstance(color, str) else color) * alpha
    canvas[..., 3:] += 255 * alpha


def background(x, y):
    base = mix("101524", "1B233A", .12 + .9 * (x + y) / (2 * SIZE))
    base = mix(base, "7476B3", .13 * glow(x, y, 393, 260, 340, 190))
    base = mix(base, PINK, .14 * glow(x, y, 230, 768, 235, 155))
    return mix(base, BLUE, .19 * glow(x, y, 805, 757, 216, 180))


def antenna(canvas, x, y, side):
    # Polished capsules. The axial reflection runs under the top glass lip.
    u = (x - 512) * side - 177
    v = y - 217
    along = (v - u) / np.sqrt(2)
    cross = (u + v) / np.sqrt(2)
    end = along - np.clip(along, 0, 143)
    d = 31 - np.hypot(cross, end)
    tint, pale, dark = (PINK, "FFDFE8", "AB406E") if side < 0 else (BLUE, "C0F6FF", "1665B6")
    over(canvas, tint, .125 * bell(d, 22))
    c = ramp(cross, [(-31, dark), (-23, tint), (-10, pale), (8, tint),
                     (22, dark), (31, pale)])
    c = mix(c, pale, .68 * bell(along, 35))
    c = mix(c, dark, .64 * bell(d - 5, 3.6))
    c = mix(c, "FFFFFF", .93 * bell(d - 2, 1.6) + .75 * bell(d - 9, 3) * bell(along, 34))
    c = mix(c, "301E4A", .64 * bell(y - 325, 24))
    over(canvas, c, coverage(d) * .99 * np.clip((331 - y) / 13, 0, 1))


def tv_distance(x, y):
    # A slightly bowed glass shell with concentric fillets.
    u, v = abs(x - 512), abs(y - 562)
    a = u - 188 + 6 * (v / 245) ** 2
    b = v - 104 + 6 * (u / 329) ** 2
    return 141 - np.minimum(np.maximum(a, b), 0) - np.hypot(a.clip(0), b.clip(0))


def television(x, y):
    out = np.zeros((*x.shape, 4), 'f')
    d = tv_distance(x, y)
    over(out, "03051B", .48 * bell(tv_distance(x, y - 32).clip(max=0), 31))
    for side in (-1, 1):
        antenna(out, x, y, side)

    # Vary the bevel across the glass perimeter like a reflected softbox.
    diagonal = (x + y - 1074) / 510
    light = np.clip(.49 - .63 * diagonal, 0, 1)
    rose = glow(x, y, 240, 660, 163, 187) + .6 * glow(x, y, 390, 312, 82, 68)
    ice = glow(x, y, 772, 621, 174, 229) + .5 * glow(x, y, 641, 310, 85, 66)
    rim = ramp(d, [(0, "EFFBFF"), (3, "B6C7ED"), (9, "495688"), (14, "8D98C2"),
                   (27, "C3CFE9"), (43, "ADB9DD"), (51, "8995BE"), (58, "5A6791"),
                   (63, "C1D4F2"), (66, "697399")])
    rim = mix(rim, "F9FAFF", light * (.24 + .7 * bell(d - 27, 20)))
    rim = mix(rim, "464E89", (1 - light) * .46)
    rim = mix(rim, "FF9EBB", .65 * rose)
    rim = mix(rim, "56CDFF", .66 * ice)
    caustic = bell(x + .54 * y - 488, 68) + bell(x + .65 * y - 1212, 86)
    rim = mix(rim, "FFFFFF", .75 * caustic + .75 * bell(d - 14, 3) * (1 - light))
    rim = mix(rim, "FFFFFF", (.44 + .63 * light) * bell(d - 2, 1.35)
              + (.16 + .75 * (1 - light)) * bell(d - 62, 1.4))
    # Refraction darkens the outer wall opposite the light, leaving a thin glint.
    rim = mix(rim, "1C2359", (.73 - .52 * light) * bell(d - 7, 3.3)
              + .42 * bell(d - 53, 5) * light)
    rim = mix(rim, "FAFCFF", bell(d - 20, 2.6) * (.16 + .77 * caustic)
              + .78 * bell(d - 43, 8) * glow(x, y, 754, 724, 94, 97))
    rim = mix(rim, "FFFFFF", .87 * bell(d - 3, 1) * caustic
              + .6 * bell(d - 61, 1) * bell(x + .48 * y - 947, 75))
    over(out, rim, coverage(d) * (.74 + .16 * light + .28 * bell(d - 3, 3)))

    # Frosted inset, contact shadow along the inner edge and a broad sky reflection.
    inset = d - 65
    screen = mix("252D55", "586997", (y - 374) / 450)
    screen = mix(screen, "FA86AC", .49 * rose)
    screen = mix(screen, "24C5FF", .48 * ice)
    screen = mix(screen, "11152F", .62 * bell(inset, 17) * light)
    screen = mix(screen, "DAE8FF", .21 * light + .17 * bell(x + 1.85 * y - 1090, 202))
    screen = mix(screen, "D4EDFF", .57 * bell(inset, 4) * (1 - light))
    # Replace the interior so the panel remains translucent.
    sweep = 498 - .36 * (x - 512) + .00068 * (x - 512) ** 2 - y
    screen = mix(screen, "F9FCFF", .14 * light * np.clip(sweep / 2 + .5, 0, 1))
    out *= 1 - coverage(inset)[..., None]
    over(out, screen, coverage(inset) * .74)
    return out


def play_distance(x, y):
    # Round the triangle by offsetting the nearest of its three segments.
    u, v = x - 442, abs(y - 562)
    t = np.clip((174 * u + 96 * (96 - v)) / (174**2 + 96**2), 0, 1)
    side = np.hypot(u - 174 * t, v - 96 * (1 - t))
    back = np.hypot(u, (v - 96).clip(0))
    inside = (u >= 0) & (96 * u + 174 * v <= 174 * 96)
    return 36 + np.where(inside, 1, -1) * np.minimum(side, back)


def play(x, y):
    out = np.zeros((*x.shape, 4), 'f')
    d = play_distance(x, y)
    # Combined shadow opacity stays below the half-alpha EDT threshold.
    over(out, "110D36", .35 * bell(play_distance(x - 3, y - 20).clip(max=0), 21))
    over(out, "101339", .20 * bell(play_distance(x, y - 10).clip(max=0), 6))
    bevel = ramp(d, [(0, "F6FCFF"), (3, "ABC3F3"), (7, "778CD4"),
                     (12, "BCD7FF"), (17, "F7FBFF"), (23, "FFFFFF")])
    bevel = mix(bevel, "FFAACE", .85 * glow(x, y, 429, 619, 81, 96))
    bevel = mix(bevel, "75DFFF", .83 * glow(x, y, 594, 616, 90, 57))
    bevel = mix(bevel, "FFFFFF", .69 * bell(y + .52 * x - 693, 62))
    facet = mix("FFFFFF", "C5E6FF", (y - 515) / 170)
    facet = mix(facet, "FFE3F0", .92 * glow(x, y, 421, 611, 57, 73))
    facet = mix(facet, "FFFFFF", .67 * np.clip((1050 - x - y + .001 * (x - 500)**2) / 4, 0, 1))
    c = mix(bevel, facet, (d - 15) / 2)
    c = mix(c, "FFFFFF", .93 * bell(d - 16, 1.4) + .8 * bell(d - 1.3, 1.1))
    over(out, c, coverage(d) * .99)
    return out


def render(shader):
    # Render in strips to keep memory independent of the full supersampled area.
    rows = []
    axis = (np.arange(SIZE * SS, dtype='f') + .5) / SS
    for start in range(0, SIZE, 64):
        x, y = np.meshgrid(axis, axis[start * SS:(start + 64) * SS])
        samples = shader(x, y)
        row = samples.reshape(64, SS, SIZE, SS, -1).mean(axis=(1, 3))
        if row.shape[-1] == 4:
            row[..., :3] *= 255 / np.maximum(row[..., 3:], 1e-6)
            row[row[..., 3] < .5] = 0
        rows.append(np.rint(row).clip(0, 255).astype('uint8'))
    return Image.fromarray(np.concatenate(rows))


def distance_map(layer, index):
    """Fit the Space Pro transfer curves to the EDT of final, antialiased alpha.

    The reference uses three distinct encodings. The foreground has a narrow
    exterior shoulder with grey RGB independent of alpha. Distances are signed
    in pixels (positive inside). These knots are sampled profiles, not an SDK.
    """
    mask = np.asarray(layer.convert("RGBA").getchannel("A")) >= 128
    if mask.all():  # Infinite interior distance on the opaque background.
        return Image.new("RGBA", layer.size, "white")
    distance = distance_transform_edt(mask) - distance_transform_edt(~mask)

    def curve(knots, values):
        return Image.fromarray(np.rint(np.interp(distance, knots, values)).astype('uint8'))

    if index == 1:
        value = curve([0, 1, 3, 6, 10, 18, 26, 32, 37], [0, 1, 4, 32, 57, 115, 171, 220, 255])
        return Image.merge("RGBA", (value,) * 4)
    alpha = curve([-11, -10, -9, -5, -4, -3, 1, 2, 3], [0, 22, 31, 31, 71, 80, 80, 101, 143])
    grey = curve([-11, -10, -5, -4], [0, 197, 197, 198])
    return Image.merge("RGBA", (grey, grey, grey, alpha))


def preview(icon, layers):
    board = Image.new("RGB", (1680, 1200), "#E9EDF5")
    draw = ImageDraw.Draw(board)
    font = None
    if which("fc-match"):
        match = check_output(["fc-match", "-f", "%{file}|%{index}", "Noto Sans CJK SC"], text=True)
        if "NotoSansCJK" in match:
            font, index = match.split("|")

    def label(x, y, size, en, zh=None, anchor="mm", color="#182039"):
        face = ImageFont.truetype(font, size, int(index)) if font else ImageFont.load_default(size)
        draw.text((x, y), zh if zh and font else en, fill=color, font=face, anchor=anchor)

    label(80, 80, 50, "BiliSpace", anchor="lm")
    label(1600, 84, 24, "Spatial icon    /    1024 × 1024", "空间应用图标    /    1024 × 1024", "rm")
    draw.rectangle((0, 740, 1679, 1199), fill="#303750")
    axis = (np.arange(SIZE, dtype='f') + .5) / (SIZE / 2) - 1
    x, y = np.meshgrid(axis, axis)
    titles = [("Original", "合成原图"), ("Circle", "圆形遮罩"), ("Squircle", "方圆遮罩")]
    names = [("Midnight", "午夜极光"), ("Crystal TV", "玻璃小电视"), ("Play", "晶棱播放键")]
    for i, center in enumerate((320, 840, 1360)):
        tile = icon.copy()
        if i:
            power = 2 if i == 1 else 4
            radius = (x**power + y**power)**(1 / power)
            tile.putalpha(Image.fromarray((255 * coverage((1 - radius) * SIZE / 2)).astype('uint8')))
        tile = tile.resize((464, 464), Image.Resampling.LANCZOS)
        board.paste(tile, (center - 232, 156), tile)
        label(center, 671, 28, *titles[i])
        tile = layers[i].convert("RGBA").resize((320, 320), Image.Resampling.LANCZOS)
        board.paste(tile, (center - 160, 780), tile)
        en, zh = names[i]
        label(center, 1142, 25, f"{i}    /    {en}", f"{i}    /    {zh}", color="#E9EDF5")
    board.save(ROOT / "docs/icon_preview.png")


def main():
    drawable = RES / "drawable"
    mipmap = RES / "mipmap-xxxhdpi"
    for path in (drawable, mipmap, RES / "values", ROOT / "docs"):
        path.mkdir(parents=True, exist_ok=True)
    layers = [render(fn) for fn in (background, television, play)]
    icon = Image.new("RGBA", (SIZE, SIZE))
    for i, layer in enumerate(layers):
        layer.save(drawable / f"icon_3d_layer_{i}.png")
        distance_map(layer, i).save(drawable / f"icon_3d_sdf_{i}.png")
        icon.alpha_composite(layer.convert("RGBA"))
    icon.save(mipmap / "ic_bilispace_launcher.png")
    # PICO indexes both arrays from the viewer towards the background.
    xml = ['<?xml version="1.0" encoding="UTF-8" standalone="no"?>', '<resources>']
    for name, kind in [('icon_sdf_list', 'sdf'), ('icon_3d_list', 'layer')]:
        xml.append(f'    <array name="{name}">')
        xml.extend(f'        <item>@drawable/icon_3d_{kind}_{i}</item>' for i in (2, 1, 0))
        xml.append('    </array>')
    (RES / "values/drawables_3d.xml").write_text('\n'.join(xml + ['</resources>', '']), encoding='utf-8')
    preview(icon, layers)


if __name__ == "__main__":
    main()
