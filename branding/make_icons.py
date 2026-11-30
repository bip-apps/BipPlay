"""BipPlay icons: renders the "Pure Orbit" mark as high-quality PNGs for the phone and TV apps.

A glossy, beveled play button inside a glowing teal orbit (the back of the orbit passes behind
the button, the front in front of it) with a small purple sphere riding the orbit, on midnight navy.

Run:  python branding/make_icons.py      (needs numpy + Pillow; Windows Segoe UI Bold for the banner)
Writes: app/ and tv/ res folders (adaptive icon layers, full icon, TV banner) + branding/preview.png
"""

from __future__ import annotations

import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SS = 2048  # working resolution for one 108dp square (then scaled down: smooth edges)

DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


# ----------------------------------------------------------------------------- helpers

def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(len(a)))


def hex_rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def gradient(size, c0, c1, angle_deg=90, alpha=255):
    """Linear gradient image (angle 90 = top to bottom)."""
    w, h = size
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    a = math.radians(angle_deg)
    dx, dy = math.cos(a), math.sin(a)
    proj = (x - w / 2) * dx + (y - h / 2) * dy
    span = abs(w / 2 * dx) + abs(h / 2 * dy)
    t = np.clip((proj + span) / (2 * span), 0, 1)[..., None]
    c0, c1 = np.array(hex_rgb(c0), np.float32), np.array(hex_rgb(c1), np.float32)
    rgb = c0 + (c1 - c0) * t
    out = np.dstack([rgb, np.full((h, w, 1), alpha, np.float32)])
    return Image.fromarray(out.astype(np.uint8), "RGBA")


def radial(size, center, radius, color, alpha_max=255, power=1.6):
    w, h = size
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    d = np.sqrt((x - center[0]) ** 2 + (y - center[1]) ** 2) / radius
    a = np.clip(1 - d, 0, 1) ** power * alpha_max
    rgb = np.broadcast_to(np.array(hex_rgb(color), np.float32), (h, w, 3))
    return Image.fromarray(np.dstack([rgb, a[..., None]]).astype(np.uint8), "RGBA")


def with_mask(img, mask):
    """img's alpha multiplied by mask (L image)."""
    r, g, b, a = img.split()
    a = Image.fromarray((np.asarray(a, np.float32) * np.asarray(mask, np.float32) / 255).astype(np.uint8))
    return Image.merge("RGBA", (r, g, b, a))


def tint(mask, color, alpha=1.0):
    rgb = Image.new("RGB", mask.size, hex_rgb(color))
    a = mask.point(lambda v: int(v * alpha))
    return Image.merge("RGBA", (*rgb.split(), a))


def rounded_triangle(size, pts, radius):
    """Mask of a triangle with rounded corners (offset polygon trick)."""
    m = Image.new("L", size, 0)
    d = ImageDraw.Draw(m)
    # Shrink the triangle by `radius` towards its centroid, then grow back with round joins.
    cx = sum(p[0] for p in pts) / 3
    cy = sum(p[1] for p in pts) / 3
    inner = []
    for (px, py) in pts:
        vx, vy = px - cx, py - cy
        L = math.hypot(vx, vy)
        k = (L - radius * 2.0) / L
        inner.append((cx + vx * k, cy + vy * k))
    d.polygon(inner, fill=255)
    d.line(inner + [inner[0]], fill=255, width=int(radius * 2), joint="curve")
    for (px, py) in inner:
        d.ellipse([px - radius, py - radius, px + radius, py + radius], fill=255)
    return m


# ----------------------------------------------------------------------------- the mark

def render_mark(px, scale=1.0, center=(0.5, 0.5)):
    """The orbit + play + sphere on a transparent px*px canvas. `scale` 1.0 = fills a 108dp square
    with the content ~84dp wide; adaptive foreground uses a smaller scale (safe zone)."""
    S = SS
    u = S / 108.0 * scale            # 1 design unit (dp) in working pixels
    cx, cy = S * center[0], S * center[1]
    size = (S, S)

    rot = math.radians(-22)
    rx, ry = 42 * u, 18 * u

    def orbit_pt(theta):
        x, y = rx * math.cos(theta), ry * math.sin(theta)
        return (cx + x * math.cos(rot) - y * math.sin(rot), cy + x * math.sin(rot) + y * math.cos(rot))

    def stroke(theta0, theta1, width_fn, color_fn, steps=2400):
        layer = Image.new("RGBA", size, (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        for i in range(steps + 1):
            t = i / steps
            th = theta0 + (theta1 - theta0) * t
            x, y = orbit_pt(th)
            r = width_fn(t) * u / 2
            if r <= 0.2:
                continue
            d.ellipse([x - r, y - r, x + r, y + r], fill=color_fn(t))
        return layer

    # Orbit: back part (behind the play button, top), front swoosh (bottom, thick), tail to the sphere.
    back = stroke(math.radians(-25), math.radians(-200),
                  lambda t: 1.6 + 0.6 * math.sin(t * math.pi),
                  lambda t: (*lerp(hex_rgb("#2fd2ff"), hex_rgb("#2a62ff"), t), int(200 - 90 * t)))
    front = stroke(math.radians(160), math.radians(-25),
                   lambda t: 0.4 + 7.6 * math.sin(min(1, t * 1.25) * math.pi * 0.92) ** 1.3 if t < 0.8 else
                   max(1.6, 7.6 * math.sin(0.8 * 1.25 * math.pi * 0.92) ** 1.3 * (1 - (t - 0.8) * 3.2)),
                   lambda t: (*lerp(hex_rgb("#2a7dff"), hex_rgb("#3dffd5"), min(1, t * 1.5)), 255))

    # Play button (slightly left of centre, like a real play glyph's optical centre).
    s = 34 * u
    # Centred in the square: the triangle's box sits a hair right of centre (optical centre of a play glyph).
    pcx, pcy = cx - 0.05 * s, cy
    tri = [(pcx - s * 0.42, pcy - s * 0.56), (pcx + s * 0.58, pcy), (pcx - s * 0.42, pcy + s * 0.56)]
    tmask = rounded_triangle(size, tri, 4.2 * u)

    # 3D shading of the play button: base gradient, bevel light/shade, gloss, rim.
    base = with_mask(gradient(size, "#6bffe4", "#0796c4", angle_deg=65), tmask)
    blur = tmask.filter(ImageFilter.GaussianBlur(3.2 * u))
    a = np.asarray(blur, np.float32)
    shift = int(2.2 * u)
    light = np.clip(a - np.roll(np.roll(a, shift, 0), shift, 1), 0, 255)       # top-left edges
    shade = np.clip(a - np.roll(np.roll(a, -shift, 0), -shift, 1), 0, 255)     # bottom-right edges
    m = np.asarray(tmask, np.float32) / 255
    light_img = tint(Image.fromarray((light * m * 1.6).clip(0, 255).astype(np.uint8)), "#ffffff", 0.75)
    shade_img = tint(Image.fromarray((shade * m * 1.6).clip(0, 255).astype(np.uint8)), "#03304a", 0.85)
    gloss_mask = Image.new("L", size, 0)
    ImageDraw.Draw(gloss_mask).ellipse([pcx - s * 0.75, pcy - s * 1.05, pcx + s * 0.55, pcy - s * 0.02], fill=255)
    gloss_mask = gloss_mask.filter(ImageFilter.GaussianBlur(2.5 * u))
    gloss = with_mask(gradient(size, "#ffffff", "#ffffff", alpha=255), Image.fromarray(
        (np.asarray(gloss_mask, np.float32) * m * 0.22).astype(np.uint8)))

    shadow = tint(tmask.filter(ImageFilter.GaussianBlur(4 * u)), "#000814", 0.75)
    shadow = Image.new("RGBA", size, (0, 0, 0, 0)).copy()
    sh = tint(tmask, "#00040e", 0.7).filter(ImageFilter.GaussianBlur(4.5 * u))
    shadow.paste(sh, (int(1.5 * u), int(4 * u)), sh)

    # Sphere riding the orbit (end of the front swoosh).
    ox, oy = orbit_pt(math.radians(-25))
    ox, oy = ox + 1.5 * u, oy - 2.5 * u
    orr = 6.2 * u
    sphere_mask = Image.new("L", size, 0)
    ImageDraw.Draw(sphere_mask).ellipse([ox - orr, oy - orr, ox + orr, oy + orr], fill=255)
    sphere = with_mask(radial(size, (ox - orr * 0.35, oy - orr * 0.4), orr * 1.9, "#efe2ff", 255, 0.55), sphere_mask)
    sphere_base = with_mask(Image.new("RGBA", size, (*hex_rgb("#6a3fe0"), 255)), sphere_mask)
    spec = radial(size, (ox - orr * 0.38, oy - orr * 0.45), orr * 0.42, "#ffffff", 235, 1.2)
    rim = with_mask(radial(size, (ox + orr * 0.5, oy + orr * 0.55), orr * 1.0, "#ff9cf2", 120, 1.4), sphere_mask)

    # Glows (light spilling on the background).
    glow_src = Image.alpha_composite(front, tint(tmask, "#33f0d0", 0.9))
    glow = glow_src.filter(ImageFilter.GaussianBlur(7 * u))
    glow = with_mask(glow, glow.split()[3].point(lambda v: min(255, int(v * 1.1))))
    bloom = radial(size, (pcx, pcy), 34 * u, "#18c9c0", 95, 1.6)
    sphere_glow = radial(size, (ox, oy), orr * 3.0, "#a77bff", 150, 1.8)

    out = Image.new("RGBA", size, (0, 0, 0, 0))
    for layer in (bloom, glow, sphere_glow, back, shadow, base, shade_img, light_img, gloss, front,
                  sphere_base, sphere, rim, spec):
        out = Image.alpha_composite(out, layer)
    # The sphere's speck of light must stay inside the sphere.
    return out.resize((px, px), Image.LANCZOS)


def background(px, rounded=False):
    """Midnight navy with a soft teal light from the top-left and a gentle vignette."""
    S = SS
    bg = gradient((S, S), "#14244d", "#050a1c", angle_deg=60)
    bg = Image.alpha_composite(bg, radial((S, S), (S * 0.22, S * 0.12), S * 0.9, "#1d6f8f", 70, 1.8))
    bg = Image.alpha_composite(bg, radial((S, S), (S * 0.85, S * 0.95), S * 0.7, "#2a1a6b", 60, 1.6))
    if rounded:
        mask = Image.new("L", (S, S), 0)
        r = S * 0.225
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=r, fill=255)
        bg = with_mask(bg, mask)
        # 3D rim: a thin light edge on top, darker at the bottom.
        rim = Image.new("L", (S, S), 0)
        ImageDraw.Draw(rim).rounded_rectangle([S * 0.006, S * 0.006, S * 0.994, S * 0.994], radius=r,
                                              outline=255, width=int(S * 0.008))
        top = with_mask(gradient((S, S), "#9fd8ff", "#1a2a55", 90, 110), rim)
        bg = Image.alpha_composite(bg, top)
    return bg.resize((px, px), Image.LANCZOS)


# ----------------------------------------------------------------------------- outputs

def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True)


def full_icon(px):
    return Image.alpha_composite(background(px, rounded=True), render_mark(px, scale=1.0))


def banner(width_px, height_px, text="BipPlay"):
    """Fire TV banner (320x180dp): the mark on the left, the name on the right."""
    W, H = width_px * 2, height_px * 2
    bg = gradient((W, H), "#14244d", "#050a1c", angle_deg=35)
    bg = Image.alpha_composite(bg, radial((W, H), (W * 0.18, H * 0.2), W * 0.6, "#1d6f8f", 70, 1.8))
    mark = render_mark(int(H * 0.92), scale=1.0)
    bg.alpha_composite(mark, (int(H * 0.04), int(H * 0.02)))
    font_path = r"C:\Windows\Fonts\segoeuib.ttf"
    x, y = int(H * 0.98), int(H * 0.5)
    size = int(H * 0.3)
    while True:  # largest size that fits with a right margin
        font = ImageFont.truetype(font_path, size)
        if x + font.getbbox(text)[2] <= W - H * 0.12 or size < 20:
            break
        size -= 4
    d = ImageDraw.Draw(bg)
    d.text((x, y), text, font=font, fill=(255, 255, 255, 255), anchor="lm")
    return bg.resize((width_px, height_px), Image.LANCZOS)


def main():
    for module in ("app", "tv"):
        res = os.path.join(ROOT, module, "src", "main", "res")
        for dens, k in DENSITIES.items():
            n = int(108 * k)
            save(background(n), os.path.join(res, f"drawable-{dens}", "ic_launcher_background.png"))
            # Adaptive foreground: keep the mark inside the 72dp visible area (circle masks).
            save(render_mark(n, scale=0.68), os.path.join(res, f"drawable-{dens}", "ic_launcher_foreground.png"))
        # In-app logo (Compose can't draw adaptive icons).
        save(full_icon(512), os.path.join(res, "drawable-nodpi", "app_logo.png"))
    tv_res = os.path.join(ROOT, "tv", "src", "main", "res")
    save(banner(640, 360), os.path.join(tv_res, "drawable-xhdpi", "tv_banner.png"))
    # Preview sheet.
    sheet = Image.new("RGBA", (1600, 760), (238, 242, 247, 255))
    sheet.alpha_composite(full_icon(560), (60, 100))
    for i, px in enumerate((192, 96, 48)):
        sheet.alpha_composite(full_icon(px), (680 + sum((192, 96, 48)[:i]) + i * 40, 100))
    sheet.alpha_composite(banner(640, 360), (680, 340))
    # Launchers show the centre 72 of the 108dp layers, scaled up: preview it that way.
    circ = Image.alpha_composite(background(288), render_mark(288, scale=0.68)).crop((48, 48, 240, 240))
    cm = Image.new("L", (192, 192), 0)
    ImageDraw.Draw(cm).ellipse([0, 0, 191, 191], fill=255)
    sheet.alpha_composite(with_mask(circ, cm), (1360, 100))
    save(sheet, os.path.join(ROOT, "branding", "preview.png"))
    save(full_icon(1024), os.path.join(ROOT, "branding", "bipplay-icon-1024.png"))
    print("icons written")


if __name__ == "__main__":
    main()
