#!/usr/bin/env python3
"""Raster QA of the app's actual SkSL source. Not a device capture or Compose screenshot."""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

import numpy as np
import skia
from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parents[1]
S = 2
W, H = 380 * S, 220 * S
NAMES = ("今日", "消息", "简报")
EXAMPLES = (
    ("20:30 前交实训手簿", "阿杰在等回复 · 实训集合 8:00", "对照原话 · 工程测量班"),
    ("工程测量班 · 19:58", "实训地点改到二号楼 302", "微信 / QQ · 消息收录明细"),
    ("晚间简报 · 3 条要点", "先确认集合时间，再发测量数据", "手簿 20:30 前提交 · 已核查来源"),
)
FONT_FILE = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
BOLD_FILE = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"


def font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(BOLD_FILE if bold else FONT_FILE, size * S, index=2)


def rounded_mask(size: tuple[int, int]):
    m = Image.new("L", size, 0)
    w, h = size
    ImageDraw.Draw(m).rounded_rectangle((0, 0, w - 1, h - 1), radius=h / 2, fill=255)
    return m


def rounded_rim(canvas: Image.Image, bounds: tuple[int, int, int, int], dark: bool, active: bool = False):
    x, y, w, h = bounds
    stroke = Image.new("L", (w, h))
    ImageDraw.Draw(stroke).rounded_rectangle(
        (0, 0, w - 1, h - 1), radius=h / 2, outline=255, width=2 if active else 1
    )
    yy = np.arange(h)[:, None] / max(h - 1, 1)
    if active:
        # Approximate the Compose-only neutral border separately from the real shader.
        stops = [0, .42, .77, 1]
        alpha = np.interp(yy, stops, [.52, .22, .23, .37] if dark else [.89, .21, .27, .33])
        shade = np.full_like(yy, 255) if dark else np.interp(yy, [0, .41, .42, 1], [255, 255, 0, 0])
    else:
        alpha = (0.12 + 0.24 * (1 - yy)) if dark else (0.19 + 0.44 * (1 - yy))
        shade = np.full_like(yy, 255) if dark else np.interp(yy, [0, .41, .42, 1], [255, 255, 0, 0])
    rgba = np.empty((h, w, 4), np.uint8)
    rgba[:, :, :3] = shade[:, :, None]
    rgba[:, :, 3] = np.array(stroke, dtype=np.float32) * alpha
    canvas.alpha_composite(Image.fromarray(rgba), (x, y))


def tint_capsule(canvas: Image.Image, bounds: tuple[int, int, int, int], rgb, alpha: float):
    x, y, w, h = bounds
    mask = rounded_mask((w, h)).point(lambda v: round(v * alpha))
    color = Image.new("RGBA", (w, h), (*rgb, 0))
    color.putalpha(mask)
    canvas.alpha_composite(color, (x, y))


def shader_render(source: str, underlay: Image.Image, strength: float, dark: bool) -> Image.Image:
    pixels = np.asarray(underlay.convert("RGBA"))
    w, h = underlay.size
    effect = skia.RuntimeEffect.MakeForShader(source)
    builder = skia.RuntimeShaderBuilder(effect)
    image = skia.Image.fromarray(pixels, colorType=skia.ColorType.kRGBA_8888_ColorType)
    builder.setChild("scene", image.makeShader(skia.TileMode.kClamp, skia.TileMode.kClamp))
    builder.setUniform("bounds", [float(w), float(h)])
    builder.setUniform("strength", float(strength))
    builder.setUniform("darkMode", float(dark))
    paint = skia.Paint()
    paint.setShader(builder.makeShader())
    surface = skia.Surface(w, h)
    surface.getCanvas().drawPaint(paint)
    return Image.fromarray(surface.makeImageSnapshot().toarray(colorType=skia.ColorType.kRGBA_8888_ColorType), "RGBA")


def rim_and_chroma_contract(source: str):
    # Verify neutral refraction and a readable white-on-white rim directly in shader output.
    w, h = 204, 112
    grayscale = Image.new("RGBA", (w, h), (255, 255, 255, 255))
    ink = ImageDraw.Draw(grayscale)
    ink.rectangle((9, 7, 110, 23), fill=(14, 14, 14, 255))
    ink.line((0, 31, w, 77), fill=(35, 35, 35, 255), width=2)
    material = np.asarray(shader_render(source, grayscale, 1, False))[:, :, :3]
    max_chroma = int(np.ptp(material, axis=2).max())
    assert max_chroma <= 1, f"Neutral geometry acquired a colorful fringe: RGB range={max_chroma}"
    plain = np.asarray(shader_render(source, Image.new("RGBA", (w, h), "white"), 1, False))
    at_rim = int(plain[h - 2, w // 2, 0])
    interior = int(plain[h - 7, w // 2, 0])
    assert 4 <= interior - at_rim <= 42, f"Expected subtle edge visible against white, {at_rim=} {interior=}"
    assert interior == 255, "Lower edge shade must not fog the inner surface"
    return {"max_rgb_channel_range_on_gray": max_chroma, "white_bg_inner_luma": interior,
            "white_bg_lower_edge_luma": at_rim}


def make_scene(tab: int, dark: bool):
    base = (5, 5, 5) if dark else (245, 245, 247)
    card = (27, 27, 27) if dark else (255, 255, 255)
    rule = (44, 44, 44) if dark else (223, 223, 228)
    ink = (245, 245, 247) if dark else (16, 16, 16)
    sub = (177, 177, 184) if dark else (81, 92, 108)
    out = Image.new("RGBA", (W, H), (*base, 255))
    d = ImageDraw.Draw(out)
    d.text((19 * S, 10 * S), NAMES[tab], ink, font(30, True))
    for i, text in enumerate(EXAMPLES[tab]):
        y = 59 + i * 45
        d.rounded_rectangle((18 * S, y * S, 360 * S, min(H - 2, (y + 38) * S)),
                            radius=10 * S, fill=card, outline=rule, width=S)
        d.text((25 * S + i * 10, (y + 8) * S), text, ink if i < 2 else sub, font(15 if i == 0 else 13))
    return out


def render_pose(shader: str, scene_tab: int, pos: float, pressure: float, theme: str):
    dark = theme == "dark"
    canvas = make_scene(scene_tab, dark)
    rail_unscaled = W - 40 * S
    segment = (rail_unscaled - 8 * S) / 3
    rail_width = round(rail_unscaled * (1 + .04 * pressure))
    rail_height = round(64 * S * (1 + .08 * pressure))
    rail_center_y = H - 47 * S
    rail_x = round((W - rail_width) / 2 + 4 * S * (pos - 1) * pressure)
    rail_y = round(rail_center_y - rail_height / 2)
    rail = (rail_x, rail_y, rail_width, rail_height)
    width = round(segment * (1 + .36 * pressure))
    height = round(56 * S * (1 + .34 * pressure))
    lens_x = round(24 * S + segment * pos - (width - segment) / 2)
    lens_y = round(rail_center_y - height / 2)
    lens = (lens_x, lens_y, width, height)
    original = canvas.crop((lens_x, lens_y, lens_x + width, lens_y + height))
    tint_capsule(canvas, rail, (5, 5, 5) if dark else (245, 245, 247), .14 if dark else .17)
    rounded_rim(canvas, rail, dark)
    displaced = 0
    border_changed = False
    if pressure > 0.025:
        result = shader_render(shader, original, pressure, dark)
        mask = rounded_mask((width, height))
        before = np.asarray(canvas).copy()
        canvas.paste(result, (lens_x, lens_y), mask)
        after = np.asarray(canvas)
        selected_mask = np.zeros((H, W), bool)
        selected_mask[lens_y:lens_y+height, lens_x:lens_x+width] = np.asarray(mask) > 0
        border_changed = bool(np.any(before[~selected_mask] != after[~selected_mask]))
        assert not border_changed, "Effect modified pixels outside the moving capsule"
        diff = np.max(np.abs(np.asarray(result).astype(np.int16)[:, :, :3] - np.asarray(original).astype(np.int16)[:, :, :3]), axis=-1)
        core = np.asarray(mask) > 0
        core[:height//7] = False
        core[-height//7:] = False
        displaced = int(np.count_nonzero((diff > 24) & core))
        assert displaced > 145, f"Too few structure pixels warped, theme={theme}, tab={scene_tab}: {displaced}"
    tint_capsule(canvas, lens, (255, 255, 255) if dark else (21, 23, 26),
        (.085 - .060*pressure) if dark else (.055 - .028*pressure))
    rounded_rim(canvas, lens, dark, active=pressure > .025)
    d = ImageDraw.Draw(canvas)
    selected = round(pos)
    for i, text in enumerate(NAMES):
        x = round(24 * S + segment * (i + .5))
        y = rail_center_y - 10 * S
        color = ((82, 164, 255) if dark else (0, 91, 191)) if i == selected else ((185, 185, 188) if dark else (67, 67, 69))
        d.rounded_rectangle((x - 8*S, y - 7*S, x + 8*S, y + 7*S), radius=4*S, outline=color, width=2*S)
        d.line((x - 4*S, y, x + 4*S, y), fill=color, width=2*S)
        d.text((x, rail_center_y + 16*S), text, color, font(12, i == selected), anchor="mm")
    return canvas.convert("RGB"), {"scene": NAMES[scene_tab], "selected": NAMES[selected], "pressure": pressure,
        "lens_px": [width, height], "interior_changed_pixels": displaced, "outside_lens_shader_pixels_changed": border_changed}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    source = (HERE / "app/src/main/java/com/infoagent/ui/design/GlassDock.kt").read_text()
    shader = re.search(r'DOCK_REFRACTION_SHADER = """(.*?)"""', source, re.S)[1]
    checks = rim_and_chroma_contract(shader)
    records = []
    cells = []
    for theme in ("dark", "light"):
        for tab in range(3):
            target = (tab + 1) % 3
            mid = (tab + target) * 0.5
            for phase, page, pos, p in (("idle", tab, float(tab), 0.0), ("drag", tab, mid, 1.0),
                                          ("release", target, float(target), 0.0)):
                image, stats = render_pose(shader, page, pos, p, theme)
                image.save(args.output / f"{theme}-{tab}-{phase}.png")
                records.append({"theme": theme, "from": NAMES[tab], "phase": phase, **stats})
                cells.append((theme, NAMES[tab], phase, image))
    thumb_w = 335
    thumb_h = round(thumb_w * H / W)
    header = 92
    footer = 26
    output = Image.new("RGB", (3 * (thumb_w + 8) + 8, header + 6 * (thumb_h + footer + 8) + 8), (17, 19, 22))
    draw = ImageDraw.Draw(output)
    draw.text((12, 8), "InfoAgent · 底栏光学对照", font=font(11, True), fill="white")
    draw.text((12, 42), "真实 SkSL 着色器的 CPU 光栅 — 合成卡片；不是 Android 手机截图", font=font(8), fill="#c2c9d4")
    for i, (theme, label, phase, pic) in enumerate(cells):
        x = 8 + i % 3 * (thumb_w + 8)
        y = header + i // 3 * (thumb_h + footer + 8)
        output.paste(pic.resize((thumb_w, thumb_h), Image.Resampling.LANCZOS), (x, y))
        stage = {"idle": "静止", "drag": "拖动", "release": "松手"}[phase]
        draw.text((x + 3, y + thumb_h + 3), f"{'深色' if theme == 'dark' else '浅色'} / {label} / {stage}",
                  font=font(7), fill="white")
    output.save(args.output / "dock-skia-comparison.jpg", quality=93)
    (args.output / "dock-skia-measurements.json").write_text(json.dumps({"optics_checks": checks, "frames": records}, ensure_ascii=False, indent=2))
    print(f"Rendered {len(records)} CPU fixtures using Skia {skia.__version__} and the production shader")
    for item in records:
        if item["phase"] == "drag":
            print(item["theme"], item["from"], "warp ROI:", item["interior_changed_pixels"], "outer altered:", item["outside_lens_shader_pixels_changed"])


if __name__ == "__main__":
    main()
