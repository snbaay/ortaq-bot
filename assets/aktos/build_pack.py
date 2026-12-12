"""Validate the static Telegram pack. Use --build to export WebP and the contact sheet."""

import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw


ROOT = Path(__file__).resolve().parent
MAX_SIDE = 512
MAX_BYTES = 512 * 1024


def load_inventory():
    manifest = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    entries = manifest.get("stickers", [])
    if len(entries) != 12 or len({entry["key"] for entry in entries}) != 12:
        raise ValueError("The pack must contain 12 distinct poses")
    for entry in entries:
        if not entry["title"] or not entry["emoji"]:
            raise ValueError(f"{entry['key']}: missing title or emoji")
    return entries


def verify_image(path):
    with Image.open(path) as image:
        if image.format not in {"PNG", "WEBP"} or image.n_frames != 1:
            raise ValueError(f"{path.name}: expected a static PNG or WebP")
        if max(image.size) != MAX_SIDE or min(image.size) < 1 or path.stat().st_size > MAX_BYTES:
            raise ValueError(f"{path.name}: invalid dimensions or file size")
        if not has_transparency(image):
            raise ValueError(f"{path.name}: expected visible content with a transparent background")
        box = image.getchannel("A").getbbox()
        if box[0] == 0 or box[1] == 0 or box[2] == image.width or box[3] == image.height:
            raise ValueError(f"{path.name}: silhouette touches the image boundary")


def has_transparency(image):
    if "A" not in image.getbands():
        return False
    minimum, maximum = image.getchannel("A").getextrema()
    return minimum == 0 and maximum >= 250


def export(entry):
    with Image.open(ROOT / entry["source"]) as source:
        if not has_transparency(source):
            raise ValueError(f"{entry['key']}: source must have transparent padding and opaque artwork")
        portrait = source.convert("RGBA")
        portrait = portrait.crop(portrait.getchannel("A").getbbox())
        portrait.thumbnail((464, 464), Image.Resampling.LANCZOS)
    canvas = Image.new("RGBA", (MAX_SIDE, MAX_SIDE))
    canvas.alpha_composite(portrait, ((MAX_SIDE - portrait.width) // 2, (MAX_SIDE - portrait.height) // 2))
    output = ROOT / entry["file"]
    output.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(output, format="WEBP", lossless=True, method=6)
    if output.stat().st_size > MAX_BYTES:
        canvas.save(output, format="WEBP", quality=94, method=6)


def contact_sheet(entries):
    columns = 4
    cell_width, cell_height, margin = 157, 162, 18
    panel_width = columns * cell_width + 2 * margin
    height = 3 * cell_height + 2 * margin + 26
    sheet = Image.new("RGBA", (2 * panel_width, height), "#ffffff")
    draw = ImageDraw.Draw(sheet)
    for panel, (label, background, foreground) in enumerate((
        ("Light", "#f2f5f7", "#17212b"), ("Dark", "#17212b", "#f2f5f7")
    )):
        offset = panel_width * panel
        draw.rectangle((offset, 0, offset + panel_width - 1, height - 1), fill=background)
        draw.text((offset + margin, margin), label, fill=foreground)
        for index, entry in enumerate(entries):
            column, row = index % columns, index // columns
            x, y = offset + margin + column * cell_width, margin + 24 + row * cell_height
            with Image.open(ROOT / entry["file"]) as image:
                preview = image.convert("RGBA").resize((128, 128), Image.Resampling.LANCZOS)
            sheet.alpha_composite(preview, (x + (cell_width - 128) // 2, y))
            draw.text((x + cell_width // 2, y + 136), entry["key"], fill=foreground, anchor="mt")
    sheet.convert("RGB").save(ROOT / "contact-sheet.png", optimize=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", action="store_true")
    args = parser.parse_args()
    entries = load_inventory()
    for entry in entries:
        if args.build:
            export(entry)
        verify_image(ROOT / entry["file"])
    if args.build:
        contact_sheet(entries)
    print(f"Validated {len(entries)} static Telegram stickers")


if __name__ == "__main__":
    main()
