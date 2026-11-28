#!/usr/bin/env python3
"""Render Play phone screenshots and feature graphics. Requires Pillow and pango-view."""
from pathlib import Path
from tempfile import TemporaryDirectory
import shutil
import subprocess

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
METADATA = ROOT / "fastlane/metadata/android"
WEB = ROOT / "web/src/assets/screenshots"
CAPTURES = ROOT / "fastlane/assets/captures"
INK = "#132d25"
SAGE = "#e6efdb"
PALE = "#edf0e9"
LIME = "#d8f3a8"
# The phone UI is English in both listings. Thor has no Hindi UI locale.
SCREENS = [
    (WEB / "01-home-bento.png", "Manage your Android apps", "अपने Android ऐप्स सँभालें"),
    (WEB / "02-freezer-active-and-frozen.png", "Freeze and unfreeze apps", "ऐप्स फ़्रीज़ और अनफ़्रीज़ करें"),
    (WEB / "03-system-app-guidance.png", "Review system app guidance", "सिस्टम ऐप्स की सलाह देखें"),
    (WEB / "04-app-list-system.png", "Browse apps before setup", "सेटअप से पहले ऐप्स देखें"),
    (WEB / "05-settings-work-mode.png", "Choose your access mode", "ऐक्सेस मोड चुनें"),
    (WEB / "07-backup-restore.png", "Back up and restore", "बैकअप लें और रीस्टोर करें"),
    (WEB / "08-guardians.png", "Follow each task", "हर काम की प्रगति देखें"),
    (CAPTURES / "navigation-preview.png", "Customize your navigation", "नेविगेशन अपने अनुसार चुनें"),
]


def font_path():
    for path in ("/System/Library/Fonts/Supplemental/Arial Bold.ttf",
                 "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"):
        if Path(path).exists():
            return path
    raise RuntimeError("Install Arial Bold or DejaVu Sans Bold.")


def label(value, locale, size, max_width, color):
    if locale == "hi-IN":
        # Pango shapes Devanagari conjuncts and vowel marks across platforms.
        with TemporaryDirectory() as directory:
            output = Path(directory) / "caption.png"
            subprocess.run(["pango-view", "--no-display", "--pixels", "--margin=0",
                            "--background=transparent", "--foreground=" + color,
                            "--font=Sans Bold " + str(size), "--language=hi",
                            "--text=" + value, "--output=" + str(output)], check=True)
            with Image.open(output) as source:
                bitmap = source.convert("RGBA")
    else:
        font = ImageFont.truetype(font_path(), size)
        left, top, right, bottom = font.getbbox(value)
        bitmap = Image.new("RGBA", (right - left + 4, bottom - top + 4))
        ImageDraw.Draw(bitmap).text((2 - left, 2 - top), value, font=font, fill=color)
    bitmap = bitmap.crop(bitmap.getbbox())
    if bitmap.width > max_width:
        bitmap = bitmap.resize((max_width, round(bitmap.height * max_width / bitmap.width)),
                               Image.Resampling.LANCZOS)
    return bitmap


def place(canvas, text, xy):
    canvas.paste(text, xy, text)


def phone_images(locale, destination):
    destination.mkdir(parents=True, exist_ok=True)
    for index, (source, english, hindi) in enumerate(SCREENS):
        canvas = Image.new("RGB", (1080, 1920), SAGE if index % 2 == 0 else PALE)
        title = label(hindi if locale == "hi-IN" else english, locale, 76, 970, INK)
        place(canvas, title, ((canvas.width - title.width) // 2, (222 - title.height) // 2))
        with Image.open(source) as original:
            screenshot = original.convert("RGB")
        screenshot.thumbnail((984, 1644), Image.Resampling.LANCZOS)
        canvas.paste(screenshot, ((canvas.width - screenshot.width) // 2, 222))
        canvas.save(destination / f"{index}.png", optimize=True)


def feature_graphic(locale, destination):
    canvas = Image.new("RGB", (1024, 500), INK)
    place(canvas, label("Thor", "en-US", 60, 450, LIME), (59, 88))
    lines = ("Freeze apps", "in a watchlist") if locale != "hi-IN" else ("ऐप्स फ़्रीज़ करें", "और सँभालें")
    for index, line in enumerate(lines):
        place(canvas, label(line, locale, 75, 518, "#ffffff"), (59, 193 + index * 105))
    with Image.open(WEB / "02-freezer-active-and-frozen.png") as source:
        shot = source.convert("RGB")
        width = 345
        shot = shot.resize((width, round(shot.height * width / shot.width)), Image.Resampling.LANCZOS)
    canvas.paste(shot, (640, 38))
    canvas.save(destination / "featureGraphic.png", optimize=True)


def publish_wide(captures, target, names):
    # Both Play tablet slots receive native 16:9 captures with no text overlays.
    target.mkdir(parents=True, exist_ok=True)
    for index, name in enumerate(names):
        shutil.copyfile(captures / (name + ".png"), target / (str(index) + ".png"))
    for stale in target.glob("*.png"):
        if stale.stem.isdigit() and int(stale.stem) >= len(names):
            stale.unlink()


if __name__ == "__main__":
    for language in ("en-US", "hi-IN"):
        directory = METADATA / language / "images"
        phone_images(language, directory / "phoneScreenshots")
        feature_graphic(language, directory)
    english_images = METADATA / "en-US/images"
    for source_dir, slot in (("small-tablet", "sevenInchScreenshots"), ("tablet", "tenInchScreenshots")):
        publish_wide(CAPTURES / source_dir, english_images / slot,
                     ["home", "details", "appearance", "navigation"])
