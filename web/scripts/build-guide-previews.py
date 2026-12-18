"""Rebuild the 1200 × 630 guide share cards from their actual device captures."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

WEB = Path(__file__).resolve().parents[1]
SHOTS = WEB / "src/assets/screenshots"
OUTPUT = WEB / "public/social"
CARDS = [
    ("freezer", "Freeze and unfreeze", "Android apps", "02-freezer-active-and-frozen.png"),
    ("access", "Root, Shizuku", "and Dhizuku", "05-settings-work-mode.png"),
    ("backup", "Back up and restore", "Android apps", "07-backup-restore.png"),
]


def render():
    paths = [Path("/System/Library/Fonts/Supplemental/Arial Bold.ttf"),
             Path("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf")]
    font = next(path for path in paths if path.exists())
    OUTPUT.mkdir(exist_ok=True)
    for name, first, second, capture in CARDS:
        canvas = Image.new("RGB", (1200, 630), "#132d25")
        draw = ImageDraw.Draw(canvas)
        draw.text((62, 80), "Thor App Manager", font=ImageFont.truetype(font, 37), fill="#d8f3a8")
        for y, line in [(226, first), (316, second)]:
            draw.text((60, y), line, font=ImageFont.truetype(font, 71), fill="#ffffff")
        with Image.open(SHOTS / capture) as image:
            width = 330
            screen = image.convert("RGB").resize((width, round(image.height * width / image.width)),
                                                 Image.Resampling.LANCZOS)
        canvas.paste(screen, (810, 45))
        canvas.save(OUTPUT / (name + ".png"), optimize=True)


if __name__ == "__main__":
    render()
