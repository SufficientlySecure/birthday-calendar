#!/usr/bin/env python3
"""
Almanac screenshot generator for Birthday Adapter.

Renders the store screenshots with the original light-green backdrop, soft
pastel shapes and halftone dots, a larger Fredoka headline with rotated
sticker highlight, coloured backdrops and the tilted dark phone mockup. The
upper brand/number header is no longer drawn.

Requirements:
    pip install pillow

Usage (run from the repository root):
    python3 tools/screenshots/process_screenshots.py
    python3 tools/screenshots/process_screenshots.py --locales de-DE fr-FR
    python3 tools/screenshots/process_screenshots.py --output-root /tmp/preview

Raw screenshots are looked up in this order (default raw root: tmp/screenshots):
    tmp/screenshots/<locale>/images/phoneScreenshots/<num>.png
    tmp/screenshots/<locale>/images/phoneScreenshots/<num>_*.png (newest Screengrab capture)
    tmp/screenshots/en-US/images/phoneScreenshots/<num>.png
    tmp/screenshots/en-US/images/phoneScreenshots/<num>_*.png

Screenshot 03 uses the bundled calendar-apps collage asset; screenshot 04 overlays
sample account rows (localized) onto the Accounts Filter capture.

Final store screenshots are written to:
    metadata/<locale>/images/phoneScreenshots/<num>.png

Screenshot 07 is treated specially: the area below the app bar / tab row and
outside the focused milestone card is grayscale-blurred, while the card stays
sharp and receives the green rounded border + soft glow.
"""

from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from functools import lru_cache
from pathlib import Path
from typing import Optional

from PIL import Image, ImageDraw, ImageFilter, ImageFont


# --------------------------------------------------------------------------
# Canvas, palette and per-slide styling
# --------------------------------------------------------------------------

WIDTH, HEIGHT = 652, 1382
SS = 2  # render at 2x and downsample for crisp type and rotated edges
CANVAS_SIZE = (WIDTH * SS, HEIGHT * SS)

INK = (18, 35, 27)
INK_SOFT = (54, 72, 62)
PAPER = (255, 253, 245)
CREAM = (243, 237, 223)
FOREST = (12, 33, 24)
LEGACY_GREEN = (207, 233, 203)
SUN = (245, 196, 81)
TOMATO = (237, 91, 62)
MINT = (207, 226, 190)
SKY = (179, 215, 235)
LILAC = (203, 187, 234)
FOCUS_GREEN = (56, 112, 2)
FOCUS_GLOW = (125, 190, 78)

SLIDE_STYLES = {
    "01": {"accent": MINT, "mark": SUN},
    "02": {"accent": SUN, "mark": TOMATO},
    "03": {"accent": SKY, "mark": SUN, "collage": True},
    "04": {"accent": TOMATO, "mark": SUN},
    "05": {"accent": LILAC, "mark": SUN},
    "06": {"accent": MINT, "mark": SUN},
    "07": {"accent": SUN, "mark": TOMATO},
    "08": {"accent": TOMATO, "mark": SUN, "dark": True},
}

SLIDE_NUMBERS = ["01", "02", "03", "04", "05", "06", "07", "08"]
DEFAULT_LOCALES = ["en-US", "de-DE", "fr-FR", "it-IT"]

# Store headline typography. Keep enough room below the headline for the
# phone mockup while letting translations wrap instead of shrinking too far.
TITLE_FONT_SIZE = 68
TITLE_MAX_WIDTH = 600.0
TITLE_TOP = 92.0
TITLE_TOP_MIN = 50.0
TITLE_BOTTOM_LIMIT = 348.0

# Phone frame overlay geometry (see tools/screenshots/phone_frame.png)
FRAME_SCREEN_X = 25
FRAME_SCREEN_Y = 28
FRAME_SCREEN_W = 540
FRAME_SCREEN_RADIUS = 30

# Extra pixels below the final canvas to keep the rotated phone and backdrop
# flush with the bottom edge instead of exposing a wedge of background.
PHONE_BLEED = 12.0

TOOL_DIR = Path(__file__).resolve().parent
PROJECT_ROOT = TOOL_DIR.parent.parent
METADATA_DIR = PROJECT_ROOT / "metadata"
ASSET_DIR = TOOL_DIR / "assets"

# Screenshot 07 focus card, as fractions of the raw 540x1200 screen image.
# Used as a fallback if the milestone card dividers cannot be detected.
FOCUS_CARD_BOX = (0.0074, 0.4533, 0.9907, 0.7158)


def px(value: float) -> int:
    """Scale a CSS pixel value to the supersampled canvas."""
    return int(round(value * SS))


def blend(fg, bg, alpha: float):
    """Composite an RGB colour over another RGB colour."""
    return tuple(int(round(fg[i] * alpha + bg[i] * (1 - alpha))) for i in range(3))


# --------------------------------------------------------------------------
# Fonts
# --------------------------------------------------------------------------

FONT_FILES = {
    "display": "fredoka-latin.woff2",
    "body": "manrope-latin.woff2",
    "mono": "jetbrains-mono-latin.woff2",
}

FONT_FALLBACKS = {
    "display": [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    ],
    "body": [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    ],
    "mono": [
        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationMono-Bold.ttf",
    ],
}


@lru_cache(maxsize=None)
def get_font(family: str, size_css: float, weight: int) -> ImageFont.FreeTypeFont:
    """Load a project font at the requested size/weight."""
    font_dir = PROJECT_ROOT / "docs" / "assets" / "fonts"
    candidates = [font_dir / FONT_FILES[family], *[Path(p) for p in FONT_FALLBACKS[family]]]
    size_px = max(1, px(size_css))

    for path in candidates:
        try:
            font = ImageFont.truetype(str(path), size_px)
        except OSError:
            continue
        if path.parent == font_dir:
            try:
                font.set_variation_by_axes([weight])
            except Exception:
                # Fallback if FreeType/Pillow cannot address the variable axis.
                pass
        return font
    return ImageFont.load_default()


def text_width(font: ImageFont.FreeTypeFont, text: str, tracking: float = 0.0) -> float:
    """Width of a tracked text run in high-resolution pixels."""
    if not text:
        return 0.0
    if tracking == 0:
        return font.getlength(text)
    return sum(font.getlength(ch) for ch in text) + tracking * (len(text) - 1)


def draw_tracked(
    draw: ImageDraw.ImageDraw,
    x: float,
    baseline: float,
    text: str,
    font: ImageFont.FreeTypeFont,
    fill,
    tracking: float = 0.0,
) -> float:
    """Draw text with CSS-like letter spacing; x/baseline are highres pixels."""
    if tracking == 0:
        draw.text((x, baseline), text, font=font, fill=fill, anchor="ls")
        return x + font.getlength(text)

    cursor = x
    for ch in text:
        draw.text((cursor, baseline), ch, font=font, fill=fill, anchor="ls")
        cursor += font.getlength(ch) + tracking
    return cursor - tracking


# --------------------------------------------------------------------------
# Localized strings
# --------------------------------------------------------------------------

def get_screenshot_strings_path(locale: str) -> Path:
    """Map a Fastlane locale (de-DE, fr-FR, ...) to its screenshot strings.xml."""
    root = TOOL_DIR / "strings"
    language = locale.split("-")[0]
    if language == "en":
        return root / "values" / "strings.xml"
    localized = root / f"values-{language}" / "strings.xml"
    return localized if localized.exists() else root / "values" / "strings.xml"


def parse_screenshot_strings(strings_path: Path) -> dict:
    """Parse all string resources used by the screenshot tooling."""
    resources = {}
    if not strings_path.exists():
        return resources

    try:
        root = ET.parse(strings_path).getroot()
    except Exception as exc:
        print(f"! Could not parse {strings_path}: {exc}", file=sys.stderr)
        return resources

    for elem in root.findall("string"):
        name = elem.attrib.get("name", "")
        if not name:
            continue
        raw = (elem.text or "").replace("\\'", "'").replace('\\"', '"').strip()
        resources[name] = raw
    return resources


def parse_android_strings(strings_path: Path) -> dict:
    """Parse screenshot_title_0X entries, including *highlight* markup."""
    titles = {}
    for name, raw in parse_screenshot_strings(strings_path).items():
        if not name.startswith("screenshot_title_"):
            continue
        num = name.replace("screenshot_title_", "")
        match = re.search(r"\*(.*?)\*", raw)
        highlight = match.group(1) if match else ""
        # Keep the *markup* for the rich text layout; store the plain copy too.
        titles[num] = {
            "title": raw,
            "plain": raw.replace(f"*{highlight}*", highlight) if highlight else raw,
            "highlight": highlight,
        }
    return titles


# --------------------------------------------------------------------------
# Background & header
# --------------------------------------------------------------------------

def make_background(dark: bool) -> Image.Image:
    # Match the original light-green store screenshot backdrop; the previous
    # cream grid paper has been retired.
    return Image.new("RGBA", CANVAS_SIZE, LEGACY_GREEN + (255,))


def draw_background_art(canvas: Image.Image, slide: dict) -> None:
    """Add soft pastel backdrop shapes and a fading dot texture."""
    accent = slide["accent"]

    # Large, calm pastel shapes frame the headline without competing with it.
    shapes = Image.new("RGBA", CANVAS_SIZE, (0, 0, 0, 0))
    sd = ImageDraw.Draw(shapes)
    sd.ellipse(
        [px(395), px(-175), px(805), px(275)],
        fill=PAPER + (105,),
    )
    sd.ellipse(
        [px(-150), px(155), px(235), px(485)],
        fill=SUN + (36,),
    )
    sd.ellipse(
        [px(455), px(160), px(735), px(390)],
        fill=blend(accent, PAPER, 0.45) + (70,),
    )
    sd.ellipse(
        [px(22), px(292), px(180), px(412)],
        fill=PAPER + (58,),
    )
    shapes = shapes.filter(ImageFilter.GaussianBlur(px(6)))
    canvas.alpha_composite(shapes)

    # Halftone dot cluster behind the headline, fading gently outwards.
    dots = Image.new("RGBA", CANVAS_SIZE, (0, 0, 0, 0))
    draw = ImageDraw.Draw(dots)
    cx, cy = 506.0, 164.0
    radius = 270.0
    spacing = 17.0
    dot_r = 2.25
    color = blend(INK, LEGACY_GREEN, 0.42)
    y = cy - radius
    while y <= cy + radius:
        x = cx - radius
        while x <= cx + radius:
            dist = ((x - cx) ** 2 + ((y - cy) * 1.08) ** 2) ** 0.5
            if dist <= radius:
                strength = 1.0 - dist / radius
                if strength > 0.08:
                    alpha = int(round(98 * (strength ** 1.35)))
                    draw.ellipse(
                        [px(x - dot_r), px(y - dot_r), px(x + dot_r), px(y + dot_r)],
                        fill=color + (alpha,),
                    )
            x += spacing
        y += spacing
    canvas.alpha_composite(dots)


def draw_header(canvas: Image.Image, num: str, dark: bool) -> None:
    draw = ImageDraw.Draw(canvas)
    text_color = PAPER if dark else INK
    rule_color = blend(PAPER, FOREST, 0.55) if dark else INK

    # Tomato diamond + brand wordmark
    draw.polygon(
        [(px(47), px(46)), (px(53), px(52)), (px(47), px(58)), (px(41), px(52))],
        fill=TOMATO,
    )
    brand_font = get_font("mono", 14.5, 700)
    draw_tracked(
        draw,
        px(63),
        px(57),
        "BIRTHDAY ADAPTER",
        brand_font,
        text_color,
        14.5 * 0.12 * SS,
    )

    # Number badge, right aligned to x=610
    main_text = f"N° {num}"
    small_text = "/ 08"
    main_font = get_font("mono", 12.5, 700)
    small_font = get_font("mono", 10.5, 700)
    main_tracking = 12.5 * 0.08 * SS
    small_tracking = 10.5 * 0.08 * SS
    gap = px(7)
    content_w = text_width(main_font, main_text, main_tracking) + gap + text_width(
        small_font, small_text, small_tracking
    )
    pad_x = 9
    border = 2
    box_h = 27.5
    box_w = content_w / SS + pad_x * 2 + border * 2
    box_left = 610 - box_w
    box_top = 38
    shadow = SUN if dark else INK
    badge_border = PAPER if dark else INK
    badge_text = SUN if dark else INK
    small_color = blend(SUN, FOREST, 0.68) if dark else blend(INK, PAPER, 0.68)

    # Offset hard shadow
    draw.rounded_rectangle(
        [
            px(box_left + 2.5),
            px(box_top + 2.5),
            px(box_left + box_w + 2.5),
            px(box_top + box_h + 2.5),
        ],
        radius=px(3),
        fill=shadow,
    )
    # Badge plate (transparent in dark mode, showing the background)
    badge_fill = FOREST if dark else PAPER
    draw.rounded_rectangle(
        [
            px(box_left),
            px(box_top),
            px(box_left + box_w),
            px(box_top + box_h),
        ],
        radius=px(3),
        fill=badge_fill,
        outline=badge_border,
        width=px(border),
    )

    baseline = px(box_top + 18)
    x = px(box_left + border + pad_x)
    x = draw_tracked(draw, x, baseline, main_text, main_font, badge_text, main_tracking)
    draw_tracked(draw, x + gap, baseline, small_text, small_font, small_color, small_tracking)

    # Full-width header rule
    draw.rectangle([px(40), px(80), px(612), px(82.5)], fill=rule_color)


# --------------------------------------------------------------------------
# Headline with highlighted sticker marks
# --------------------------------------------------------------------------

def parse_title_tokens(raw: str):
    """Split title markup into (word, highlighted) tokens.

    Words stay intact when punctuation touches a closing asterisk, so a
    sentence-ending period never floats onto its own line.
    """
    tokens = []
    buf = []
    highlighted_chars = 0
    highlighted = False

    for ch in raw:
        if ch == "*":
            highlighted = not highlighted
            continue
        if ch.isspace():
            if buf:
                tokens.append(("".join(buf), highlighted_chars > 0))
                buf = []
                highlighted_chars = 0
            continue
        buf.append(ch)
        if highlighted:
            highlighted_chars += 1

    if buf:
        tokens.append(("".join(buf), highlighted_chars > 0))
    return tokens


def layout_title(tokens, size_css: float, max_width_css: float = TITLE_MAX_WIDTH):
    """Wrap title tokens into lines, keeping highlighted phrases together."""
    font = get_font("display", size_css, 500)
    tracking = -0.036 * size_css * SS
    space_w = font.getlength(" ") + tracking
    mark_extra = (2 * 0.1 * size_css + 2 * 2.5) * SS
    max_width = max_width_css * SS

    def highlight_width(text: str) -> float:
        return text_width(font, text, tracking) + mark_extra

    def join_group(words: list[str]) -> str:
        """Join highlighted fragments, keeping hyphenated breaks tight."""
        out = ""
        for word in words:
            if not out:
                out = word
            elif out.endswith("-"):
                out += word
            else:
                out += " " + word
        return out

    def split_hyphen_word(word: str) -> list[str]:
        """Split a word at hyphens into breakable fragments."""
        parts = re.findall(r"[^-]+-|[^-]+$", word)
        return parts or [word]

    def split_highlight_group(words: list[str]) -> list[str]:
        """Split a sticker phrase at word boundaries or hyphens if needed."""
        joined = join_group(words)
        if highlight_width(joined) <= max_width:
            return [joined]

        # Long hyphenated words such as "Ereignis-Bezeichnungen" can wrap at
        # their hyphen instead of forcing the whole headline to shrink.
        expanded: list[str] = []
        for word in words:
            expanded.extend(split_hyphen_word(word))
        words = expanded
        joined = join_group(words)

        best = None
        for split_at in range(1, len(words)):
            left = join_group(words[:split_at])
            right = join_group(words[split_at:])
            left_w = highlight_width(left)
            right_w = highlight_width(right)
            if left_w <= max_width and right_w <= max_width:
                score = max(left_w, right_w)
                if best is None or score < best[0]:
                    best = (score, left, right)
        if best:
            return [best[1], best[2]]

        prefix_len = 0
        for split_at in range(1, len(words) + 1):
            if highlight_width(join_group(words[:split_at])) <= max_width:
                prefix_len = split_at
            else:
                break
        if prefix_len == 0:
            return [joined]
        if prefix_len >= len(words):
            return [joined]
        return [join_group(words[:prefix_len])] + split_highlight_group(words[prefix_len:])

    # Group adjacent highlighted words into one sticker unit. Only split a
    # sticker phrase when it is wider than the available headline width.
    units = []
    i = 0
    while i < len(tokens):
        word, is_hl = tokens[i]
        if is_hl:
            group = [word]
            j = i + 1
            while j < len(tokens) and tokens[j][1]:
                group.append(tokens[j][0])
                j += 1
            for chunk in split_highlight_group(group):
                units.append({"text": chunk, "hl": True, "width": highlight_width(chunk)})
            i = j
        else:
            units.append({"text": word, "hl": False, "width": text_width(font, word, tracking)})
            i += 1

    if any(unit["width"] > max_width for unit in units):
        return None, units

    lines = []
    current = []
    current_w = 0.0
    for unit in units:
        if not current:
            current = [unit]
            current_w = unit["width"]
            continue
        # Keep multi-word sticker lines clean, but let a single highlighted
        # word flow naturally with the following text (e.g. "Compatible avec").
        if (
            len(current) == 1
            and current[0]["hl"]
            and " " in current[0]["text"]
            and not unit["hl"]
        ):
            lines.append(current)
            current = [unit]
            current_w = unit["width"]
            continue
        candidate = current_w + space_w + unit["width"]
        if candidate > max_width:
            lines.append(current)
            current = [unit]
            current_w = unit["width"]
        else:
            current.append(unit)
            current_w = candidate
    if current:
        lines.append(current)

    merged_lines = []
    for line in lines:
        for unit in line:
            if unit["hl"]:
                unit["text_width"] = unit["width"] - mark_extra
            else:
                unit["text_width"] = unit["width"]
        merged_lines.append(line)

    return merged_lines, units


def title_block_height(lines, size_css: float) -> float:
    """Vertical space consumed by a laid-out headline block."""
    line_h = size_css * 0.98
    mark_height = size_css * 1.07 + 5.0
    total = 0.0
    for line in lines:
        has_mark = any(unit["hl"] for unit in line)
        total += max(line_h, mark_height + 2.0) if has_mark else line_h
    return total


def choose_title_layout(raw_title: str):
    """Use the original headline size and wrap translations instead of shrinking."""
    tokens = parse_title_tokens(raw_title)
    chosen = None
    for size in range(TITLE_FONT_SIZE, 23, -2):
        lines, _ = layout_title(tokens, size)
        if lines and TITLE_TOP_MIN + title_block_height(lines, size) <= TITLE_BOTTOM_LIMIT:
            chosen = (size, lines)
            break

    if not chosen:
        # Extremely long phrase in an unknown translation: last-resort fit.
        for size in range(TITLE_FONT_SIZE, 23, -2):
            lines, _ = layout_title(tokens, size, max_width_css=610.0)
            if lines:
                chosen = (size, lines)
                break

    if not chosen:
        size = 28
        lines, _ = layout_title(tokens, size, max_width_css=640.0)
        chosen = (size, lines or [])

    size, lines = chosen
    tracking = -0.036 * size * SS
    font = get_font("display", size, 500)
    space_w = font.getlength(" ") + tracking
    return size, lines, font, tracking, space_w


def draw_highlight_mark(
    canvas: Image.Image,
    x_css: float,
    line_top_css: float,
    text: str,
    size_css: float,
    font: ImageFont.FreeTypeFont,
    tracking: float,
    accent,
    text_color,
    shadow_color,
) -> None:
    """Render a slightly rotated sticker box with its highlighted text."""
    box_w = text_width(font, text, tracking) / SS + 2 * 0.1 * size_css + 2 * 2.5
    box_h = size_css * 1.07 + 5.0
    margin = 14.0
    layer_w = px(box_w + margin * 2)
    layer_h = px(box_h + margin * 2)
    layer = Image.new("RGBA", (layer_w, layer_h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)

    left = px(margin)
    top = px(margin)
    right = px(margin + box_w)
    bottom = px(margin + box_h)

    # Hard offset shadow
    draw.rounded_rectangle(
        [left + px(4), top + px(4), right + px(4), bottom + px(4)],
        radius=px(5),
        fill=shadow_color,
    )
    # Sticker box
    draw.rounded_rectangle(
        [left, top, right, bottom],
        radius=px(5),
        fill=accent,
        outline=INK,
        width=px(2.5),
    )

    text_x = px(margin + 2.5 + 0.1 * size_css)
    text_baseline = px(margin + box_h * 0.72)
    draw_tracked(draw, text_x, text_baseline, text, font, text_color, tracking)

    # CSS rotate(-1.4deg) -> PIL +1.4deg (counter-clockwise)
    rotated = layer.rotate(1.4, resample=Image.Resampling.BICUBIC, expand=True)
    center_x = px(x_css + box_w / 2)
    center_y = px(line_top_css - 0.02 * size_css + box_h / 2)
    paste_x = int(round(center_x - rotated.width / 2))
    paste_y = int(round(center_y - rotated.height / 2))
    canvas.alpha_composite(rotated, (paste_x, paste_y))


def draw_title(canvas: Image.Image, raw_title: str, slide: dict, dark: bool) -> None:
    size, lines, font, tracking, space_w = choose_title_layout(raw_title)
    line_h = size * 0.98
    text_color = PAPER if dark else INK
    mark_color = slide["mark"]
    normal_layer = Image.new("RGBA", CANVAS_SIZE, (0, 0, 0, 0))
    normal_draw = ImageDraw.Draw(normal_layer)
    title_top = min(TITLE_TOP, TITLE_BOTTOM_LIMIT - title_block_height(lines, size))
    title_top = max(TITLE_TOP_MIN, title_top)
    mark_height = size * 1.07 + 5.0
    cursor_y = title_top

    for line in lines:
        line_top = cursor_y
        baseline = px(line_top + size * 0.85)
        x = 40.0
        has_mark = False
        for unit in line:
            if unit["hl"]:
                has_mark = True
                draw_highlight_mark(
                    canvas,
                    x,
                    line_top,
                    unit["text"],
                    size,
                    font,
                    tracking,
                    mark_color,
                    INK,
                    INK,
                )
            else:
                draw_tracked(normal_draw, px(x), baseline, unit["text"], font, text_color, tracking)
            x += unit["width"] / SS + space_w / SS
        # Sticker boxes are taller than the tight line-height; let the
        # following line flow below the sticker instead of colliding with it.
        cursor_y += max(line_h, mark_height + 2.0) if has_mark else line_h

    # Normal lines sit above sticker shadows on the following line.
    canvas.alpha_composite(normal_layer)


# --------------------------------------------------------------------------
# Background block & phone mockup
# --------------------------------------------------------------------------

def draw_block(canvas: Image.Image, num: str, slide: dict, dark: bool) -> None:
    accent = slide["accent"]
    shadow_color = SUN if dark else INK
    left, top, width, height, radius = 36.0, 432.0, 580.0, 1000.0, 12.0
    angle_css = 1.4
    if slide.get("collage"):
        left, width, angle_css = 16.0, 596.0, -0.6

    bleed = px(PHONE_BLEED)
    layer = Image.new("RGBA", (CANVAS_SIZE[0], CANVAS_SIZE[1] + bleed), (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)
    draw.rounded_rectangle(
        [
            px(left + 8),
            px(top + 8),
            px(left + width + 8),
            px(top + height + 8),
        ],
        radius=px(radius),
        fill=shadow_color,
    )
    draw.rounded_rectangle(
        [px(left), px(top), px(left + width), px(top + height)],
        radius=px(radius),
        fill=accent,
        outline=INK,
        width=px(3),
    )
    pivot = (px(left + width / 2), px(top))
    # CSS rotate(angle) is clockwise; PIL positive is counter-clockwise.
    rotated = layer.rotate(-angle_css, resample=Image.Resampling.BICUBIC, center=pivot)
    canvas.alpha_composite(
        rotated.crop((0, 0, CANVAS_SIZE[0], CANVAS_SIZE[1]))
    )


def load_frame_asset() -> Image.Image:
    frame_path = TOOL_DIR / "phone_frame.png"
    try:
        return Image.open(frame_path).convert("RGBA")
    except OSError as exc:
        raise RuntimeError(f"Missing phone frame asset: {frame_path}") from exc


def _detect_focus_card_box(img: Image.Image) -> tuple[int, int, int, int]:
    """Locate the milestone card between its two full-width divider lines.

    The card's vertical position depends on how many lines the localized text
    below it wraps to, so a fixed fraction does not line up for every locale.
    """
    w, h = img.size
    bg = img.getpixel((10, int(h * 0.3)))

    candidate_rows = []
    step = max(1, w // 240)
    for y in range(int(h * 0.25), int(h * 0.85)):
        non_bg = 0
        total = 0
        for x in range(0, w, step):
            pixel = img.getpixel((x, y))
            total += 1
            if max(abs(pixel[i] - bg[i]) for i in range(3)) > 8:
                non_bg += 1
        if total and non_bg / total > 0.9:
            candidate_rows.append(y)

    groups = []
    if candidate_rows:
        start = prev = candidate_rows[0]
        for y in candidate_rows[1:]:
            if y == prev + 1:
                prev = y
            else:
                groups.append((start, prev))
                start = prev = y
        groups.append((start, prev))
    max_line_height = max(3, int(h * 0.01))
    groups = [g for g in groups if g[1] - g[0] + 1 <= max_line_height]

    fallback_top = FOCUS_CARD_BOX[1]
    fallback_bottom = FOCUS_CARD_BOX[3]
    best = None
    for i in range(len(groups)):
        for j in range(i + 1, len(groups)):
            top = groups[i][0]
            bottom = groups[j][0]
            gap = (bottom - top) / h
            if gap < 0.15 or gap > 0.45:
                continue
            score = abs(top / h - fallback_top) + abs(bottom / h - fallback_bottom)
            if best is None or score < best[0]:
                best = (score, top, bottom)

    if best is not None and best[0] < 0.12:
        _, top, bottom = best
        top_inset = int(round(h * 0.0018))
        bottom_inset = int(round(h * 0.0054))
        return (
            int(w * FOCUS_CARD_BOX[0]),
            max(0, top - top_inset),
            int(w * FOCUS_CARD_BOX[2]),
            min(h, bottom - bottom_inset),
        )

    return (
        int(w * FOCUS_CARD_BOX[0]),
        int(h * FOCUS_CARD_BOX[1]),
        int(w * FOCUS_CARD_BOX[2]),
        int(h * FOCUS_CARD_BOX[3]),
    )


def apply_focus_treatment(screen_img: Image.Image) -> Image.Image:
    """Blur/desaturate content below the tabs except the milestone card."""
    img = screen_img.convert("RGB")
    w, h = img.size
    box = _detect_focus_card_box(img)
    radius = px(18)

    # Blur only the scrolling content below the app bar / tab row.
    content_top = int(round(h * 395 / 2400))
    blurred = img.convert("L").convert("RGB").filter(
        ImageFilter.GaussianBlur(radius=8 * SS / 3)
    )
    result = img.convert("RGBA")
    result.paste(blurred.crop((0, content_top, w, h)), (0, content_top))

    # Soft green glow behind the focused card.
    glow_mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(glow_mask).rounded_rectangle(box, radius=radius, fill=255)
    glow_mask = glow_mask.filter(ImageFilter.GaussianBlur(radius=9 * SS))
    glow_alpha = glow_mask.point(lambda v: int(v * 0.48))
    glow_layer = Image.new("RGBA", (w, h), FOCUS_GLOW + (255,))
    glow_layer.putalpha(glow_alpha)
    result.alpha_composite(glow_layer)

    # Sharp card interior, clipped to the rounded card shape.
    sharp_mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(sharp_mask).rounded_rectangle(box, radius=radius, fill=255)
    sharp_crop = img.crop(box).convert("RGBA")
    mask_crop = sharp_mask.crop(box)
    result.paste(sharp_crop, (box[0], box[1]), mask_crop)

    # Crisp green rounded border.
    draw = ImageDraw.Draw(result)
    draw.rounded_rectangle(box, radius=radius, outline=FOCUS_GREEN, width=px(4))
    return result.convert("RGB")


def _text_baseline(top: float, line_h: float, font: ImageFont.FreeTypeFont) -> float:
    ascent, descent = font.getmetrics()
    return top + (line_h - (ascent + descent)) / 2 + ascent


def _draw_mosaic_text(
    layer: Image.Image,
    x: float,
    top: float,
    line_h: float,
    text: str,
    font: ImageFont.FreeTypeFont,
    fill,
    block: int = 7,
) -> None:
    """Draw pixelated text, mimicking the blurred account identifiers."""
    ascent, descent = font.getmetrics()
    width = max(1, int(font.getlength(text)) + 2)
    height = max(1, int(ascent + descent))
    patch = Image.new("RGBA", (width, height), (0, 0, 0, 0))
    patch_draw = ImageDraw.Draw(patch)
    patch_draw.text((0, ascent), text, font=font, fill=fill, anchor="ls")
    small = patch.resize(
        (max(1, (width + block - 1) // block), max(1, (height + block - 1) // block)),
        Image.Resampling.BILINEAR,
    )
    pixelated = small.resize((width, height), Image.Resampling.NEAREST)
    y = int(round(top + (line_h - height) / 2))
    layer.alpha_composite(pixelated, (int(round(x)), y))


def _find_content_top(raw_img: Image.Image) -> int:
    """Locate the divider below the app bar / tab row."""
    w, h = raw_img.size
    green_end = 0
    for y in range(min(h, int(h * 0.25))):
        r, g, b = raw_img.getpixel((10, y))[:3]
        if g > r * 1.3 and g > b * 1.8 and r < 130:
            green_end = y
    sample_y = min(h - 1, green_end + 30)
    bg = raw_img.getpixel((10, sample_y))[:3]
    for y in range(green_end + 10, min(h, green_end + int(h * 0.15))):
        non_bg = 0
        total = 0
        for x in range(0, w, max(1, w // 30)):
            pixel = raw_img.getpixel((x, y))[:3]
            total += 1
            if max(abs(pixel[i] - bg[i]) for i in range(3)) > 8:
                non_bg += 1
        if total and non_bg / total > 0.7:
            return y + 2
    return int(round(h * 0.165))


def _account_counters(template: str, contacts: int, dates: int) -> str:
    return (
        template.replace("{CONTACTS}", str(contacts))
        .replace("{BIRTHDAYS}", str(dates))
    )


def _overlay_accounts(raw_img: Image.Image, strings: dict) -> Image.Image:
    """Replace the empty Account Filter state with sample account rows."""
    img = raw_img.convert("RGBA")
    w, h = img.size
    content_top = _find_content_top(img)
    bg = img.getpixel((10, min(h - 1, content_top + 20)))[:3]
    draw = ImageDraw.Draw(img)
    draw.rectangle([0, content_top, w, h], fill=bg)

    density = w / 411.0
    row_h = int(round(84 * density))
    icon_size = int(round(36 * density))
    icon_x = int(round(16 * density))
    text_x = int(round(68 * density))
    pad_top = int(round(12 * density))
    title_font = get_font("body", round(16 * density) / SS, 600)
    name_font = get_font("body", round(14 * density) / SS, 400)
    counter_font = get_font("body", round(12 * density) / SS, 400)
    title_line = round(24 * density)
    name_line = round(20 * density)
    counter_line = round(16 * density)

    davx_title = strings.get("screenshot_account_davx_title", "DAVx5 address book")
    counter_template = strings.get(
        "screenshot_account_counters",
        "{CONTACTS} contacts, {BIRTHDAYS} birthdays",
    )
    rows = [
        {
            "icon": "account_davx.png",
            "title": davx_title,
            "name": "davx5.example",
            "name_mosaic": True,
            "contacts": 193,
            "dates": 142,
        },
        {
            "icon": "account_signal.png",
            "title": "Signal",
            "name": "Signal",
            "name_mosaic": False,
            "contacts": 97,
            "dates": 0,
        },
        {
            "icon": "account_google.png",
            "title": "Google",
            "name": "jane.doe",
            "name_suffix": "@gmail.com",
            "name_mosaic": True,
            "contacts": 0,
            "dates": 0,
        },
    ]
    group_icon_src = Image.open(ASSET_DIR / "account_groups.png").convert("RGBA")
    group_icon_w = int(round(34 * density))
    group_icon_h = int(round(group_icon_w * group_icon_src.height / group_icon_src.width))
    group_icon = group_icon_src.resize((group_icon_w, group_icon_h), Image.Resampling.LANCZOS)

    for index, row in enumerate(rows):
        top = content_top + index * row_h
        icon = Image.open(ASSET_DIR / row["icon"]).convert("RGBA")
        icon = icon.resize((icon_size, icon_size), Image.Resampling.LANCZOS)
        img.alpha_composite(icon, (icon_x, top + (row_h - icon_size) // 2))

        has_dates = row["dates"] > 0
        primary = (29, 27, 32) if has_dates else (120, 116, 124)
        secondary = (73, 69, 79) if has_dates else (138, 132, 142)
        tertiary = (101, 95, 108) if has_dates else (160, 154, 164)

        title_top = top + pad_top
        draw.text(
            (text_x, _text_baseline(title_top, title_line, title_font)),
            row["title"],
            font=title_font,
            fill=primary,
            anchor="ls",
        )

        name_top = title_top + title_line
        if row["name_mosaic"]:
            _draw_mosaic_text(
                img,
                text_x,
                name_top,
                name_line,
                row["name"],
                name_font,
                secondary + (255,),
            )
            suffix = row.get("name_suffix")
            if suffix:
                suffix_x = text_x + name_font.getlength(row["name"]) + 2
                draw.text(
                    (suffix_x, _text_baseline(name_top, name_line, name_font)),
                    suffix,
                    font=name_font,
                    fill=secondary,
                    anchor="ls",
                )
        else:
            draw.text(
                (text_x, _text_baseline(name_top, name_line, name_font)),
                row["name"],
                font=name_font,
                fill=secondary,
                anchor="ls",
            )

        counters = _account_counters(counter_template, row["contacts"], row["dates"])
        counter_top = name_top + name_line
        draw.text(
            (text_x, _text_baseline(counter_top, counter_line, counter_font)),
            counters,
            font=counter_font,
            fill=tertiary,
            anchor="ls",
        )

        box_size = int(round(22 * density))
        box_x = w - int(round(16 * density)) - box_size
        box_y = top + (row_h - box_size) // 2

        group_gap = int(round(24 * density))
        group_shape_right = box_x - group_gap
        group_x = group_shape_right - int(round(group_icon_w * 35 / 40))
        img.alpha_composite(
            group_icon,
            (group_x, top + (row_h - group_icon_h) // 2),
        )

        draw.rounded_rectangle(
            [box_x, box_y, box_x + box_size - 1, box_y + box_size - 1],
            radius=max(2, int(round(2 * density))),
            fill=FOCUS_GREEN,
        )
        check_width = max(3, int(round(2.8 * density)))
        draw.line(
            [
                (box_x + box_size * 0.24, box_y + box_size * 0.53),
                (box_x + box_size * 0.44, box_y + box_size * 0.72),
                (box_x + box_size * 0.78, box_y + box_size * 0.28),
            ],
            fill=(255, 255, 255),
            width=check_width,
            joint="curve",
        )

        divider_y = top + row_h - 1
        draw.rectangle(
            [0, divider_y, w, divider_y + max(1, int(round(1 * density)))],
            fill=(223, 217, 224),
        )
    return img.convert("RGB")


def _build_cutout_layer(cutout_img: Image.Image, height_css: float, dark: bool) -> Image.Image:
    target_h = px(height_css)
    scale = target_h / cutout_img.height
    target_w = int(round(cutout_img.width * scale))
    cutout = cutout_img.convert("RGBA").resize((target_w, target_h), Image.Resampling.LANCZOS)

    shadow_x, shadow_y = px(7), px(7)
    alpha = cutout.getchannel("A")
    shifted = Image.new("L", (target_w, target_h), 0)
    shifted.paste(alpha, (shadow_x, shadow_y))
    shadow_alpha = shifted.point(lambda v: int(v * (0.45 if dark else 0.28)))
    shadow_layer = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 255))
    shadow_layer.putalpha(shadow_alpha)

    combined = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 0))
    combined.alpha_composite(shadow_layer)
    combined.alpha_composite(cutout)
    return combined


def build_phone_layer(raw_img: Image.Image, height_css: float, dark: bool, focus: bool) -> Image.Image:
    """Compose the framed phone, with drop shadow, at final highres size."""
    frame = load_frame_asset()
    frame_w, frame_h = frame.size

    target_h = px(height_css)
    scale = target_h / frame_h
    target_w = int(round(frame_w * scale))

    screen_x = int(round(FRAME_SCREEN_X * scale))
    screen_y = int(round(FRAME_SCREEN_Y * scale))
    screen_w = int(round(FRAME_SCREEN_W * scale))
    screen_radius = int(round(FRAME_SCREEN_RADIUS * scale))

    # Fit raw screenshot width to the screen; height crops naturally at the bottom.
    raw = raw_img.convert("RGB")
    raw_h = max(1, int(round(raw.height * screen_w / raw.width)))
    raw_resized = raw.resize((screen_w, raw_h), Image.Resampling.LANCZOS)
    if focus:
        raw_resized = apply_focus_treatment(raw_resized)

    # Clip screen into the phone's rounded display opening.
    screen_layer = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 0))
    screen_layer.paste(raw_resized, (screen_x, screen_y))
    screen_mask = Image.new("L", (target_w, target_h), 0)
    ImageDraw.Draw(screen_mask).rounded_rectangle(
        [screen_x, screen_y, screen_x + screen_w - 1, target_h + screen_radius],
        radius=screen_radius,
        fill=255,
    )
    screen_layer.putalpha(screen_mask)

    phone = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 0))
    phone.alpha_composite(screen_layer)

    frame_scaled = frame.resize((target_w, target_h), Image.Resampling.LANCZOS)
    phone.alpha_composite(frame_scaled)

    # CSS drop-shadow(7px 7px 0 rgba(18,35,27,0.28))
    shadow_x, shadow_y = px(7), px(7)
    alpha = phone.getchannel("A")
    shifted = Image.new("L", (target_w, target_h), 0)
    shifted.paste(alpha, (shadow_x, shadow_y))
    shadow_alpha = shifted.point(lambda v: int(v * (0.45 if dark else 0.28)))
    shadow_layer = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 255))
    shadow_layer.putalpha(shadow_alpha)

    combined = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 0))
    combined.alpha_composite(shadow_layer)
    combined.alpha_composite(phone)
    return combined


def _extend_bottom(img: Image.Image, extra_px: int) -> Image.Image:
    """Repeat the last row so the rotated phone continues past the canvas edge."""
    if extra_px <= 0:
        return img
    extended = Image.new("RGBA", (img.width, img.height + extra_px), (0, 0, 0, 0))
    extended.alpha_composite(img, (0, 0))
    last_row = img.crop((0, img.height - 1, img.width, img.height))
    for y in range(img.height, img.height + extra_px):
        extended.paste(last_row, (0, y))
    return extended


def draw_phone(
    canvas: Image.Image,
    raw_img: Optional[Image.Image],
    num: str,
    slide: dict,
    dark: bool,
) -> None:
    height_css = 1021.0 if slide.get("collage") else 1017.0
    angle_css = 0.4 if slide.get("collage") else -1.1
    if num == "03":
        # Compatibility with different calendar apps is a fixed collage asset.
        cutout = Image.open(ASSET_DIR / "calendar_apps_collage.png").convert("RGBA")
        phone = _build_cutout_layer(cutout, height_css, dark)
    else:
        phone = build_phone_layer(raw_img, height_css, dark, focus=(num == "07"))

    bleed = px(PHONE_BLEED)
    phone = _extend_bottom(phone, bleed)
    layer = Image.new("RGBA", (CANVAS_SIZE[0], CANVAS_SIZE[1] + bleed), (0, 0, 0, 0))
    x = int(round(CANVAS_SIZE[0] / 2 - phone.width / 2))
    # Keep the original visible top position; only extend below the canvas.
    y = CANVAS_SIZE[1] - (phone.height - bleed)
    layer.alpha_composite(phone, (x, y))

    # Rotate around the original bottom centre (CSS transform-origin: 50% 100%)
    pivot = (CANVAS_SIZE[0] / 2, CANVAS_SIZE[1])
    rotated = layer.rotate(-angle_css, resample=Image.Resampling.BICUBIC, center=pivot)
    canvas.alpha_composite(rotated.crop((0, 0, CANVAS_SIZE[0], CANVAS_SIZE[1])))


# --------------------------------------------------------------------------
# Rendering
# --------------------------------------------------------------------------

def find_raw_screenshot(
    raw_root: Path,
    locale: str,
    num: str,
) -> Optional[Path]:
    def find_in_locale(locale_name: str) -> Optional[Path]:
        shots_dir = raw_root / locale_name / "images" / "phoneScreenshots"
        if not shots_dir.is_dir():
            return None

        exact = shots_dir / f"{num}.png"
        if exact.exists():
            return exact

        matches = sorted(
            shots_dir.glob(f"{num}_*.png"),
            key=lambda path: path.stat().st_mtime,
            reverse=True,
        )
        return matches[0] if matches else None

    for locale_name in (locale, "en-US"):
        candidate = find_in_locale(locale_name)
        if candidate:
            return candidate
    return None


def make_placeholder_screen(num: str) -> Image.Image:
    """Fallback screen if no raw capture is available."""
    img = Image.new("RGB", (540, 1200), (254, 247, 255))
    draw = ImageDraw.Draw(img)
    draw.rectangle([0, 0, 540, 190], fill=(56, 112, 2))
    draw.text((36, 104), "Birthday Adapter", font=get_font("body", 34, 700), fill=PAPER)
    draw.text((36, 240), f"Screenshot {num}", font=get_font("body", 28, 600), fill=(80, 80, 80))
    return img


def process_screenshot(
    locale: str,
    num: str,
    title_data: dict,
    raw_root: Path,
    output_root: Path,
    strings: Optional[dict] = None,
) -> Path:
    slide = SLIDE_STYLES.get(num, {"accent": MINT, "mark": SUN})
    dark = bool(slide.get("dark"))

    canvas = make_background(dark)
    draw_background_art(canvas, slide)

    raw_title = title_data.get("title") or f"Screenshot {num}"
    draw_title(canvas, raw_title, slide, False)

    raw_img = None
    if num != "03":
        raw_path = find_raw_screenshot(raw_root, locale, num)
        if raw_path:
            raw_img = Image.open(raw_path).convert("RGB")
            if num == "04":
                raw_img = _overlay_accounts(raw_img, strings or {})
        else:
            print(
                f"! No raw screenshot found for {locale}/{num}.png — using placeholder screen",
                file=sys.stderr,
            )
            raw_img = make_placeholder_screen(num)
            if num == "04":
                raw_img = _overlay_accounts(raw_img, strings or {})

    draw_block(canvas, num, slide, dark)
    draw_phone(canvas, raw_img, num, slide, dark)

    final = canvas.convert("RGB").resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)
    out_dir = output_root / locale / "images" / "phoneScreenshots"
    out_dir.mkdir(parents=True, exist_ok=True)
    out_path = out_dir / f"{num}.png"
    final.save(out_path, "PNG", optimize=True)
    print(f"[+] {locale} {num} -> {out_path}")
    return out_path


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Render styled phone screenshots.")
    parser.add_argument(
        "--locales",
        nargs="+",
        default=DEFAULT_LOCALES,
        help="Locales to render (default: en-US de-DE fr-FR it-IT)",
    )
    parser.add_argument(
        "--output-root",
        default=None,
        help="Write <locale>/images/phoneScreenshots below this directory instead of metadata/",
    )
    parser.add_argument(
        "--raw-root",
        default=None,
        help="Directory containing raw Screengrab captures (default: tmp/screenshots in the repo root)",
    )
    args = parser.parse_args(argv)

    output_root = Path(args.output_root).resolve() if args.output_root else METADATA_DIR
    raw_root = (
        Path(args.raw_root).resolve()
        if args.raw_root
        else PROJECT_ROOT / "tmp" / "screenshots"
    )
    english_file = get_screenshot_strings_path("en-US")
    english_strings = parse_screenshot_strings(english_file)

    for locale in args.locales:
        print(f"Processing locale: {locale}")
        strings_file = get_screenshot_strings_path(locale)
        locale_strings = parse_screenshot_strings(strings_file)
        if not locale_strings:
            print(
                f"! No screenshot strings found in {strings_file}; using English strings",
                file=sys.stderr,
            )
        strings = {**english_strings, **locale_strings}
        titles_data = parse_android_strings(strings_file)
        if not titles_data:
            titles_data = parse_android_strings(english_file)

        for num in SLIDE_NUMBERS:
            title_info = titles_data.get(num, {"title": f"Screenshot {num}", "highlight": ""})
            process_screenshot(locale, num, title_info, raw_root, output_root, strings)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
