#!/usr/bin/env python3
"""Render Play artwork with Pillow, pango-view and the Mukta Devanagari family."""
from pathlib import Path
from tempfile import TemporaryDirectory
import shutil
import subprocess

from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageOps

ROOT = Path(__file__).resolve().parents[2]
METADATA = ROOT / "fastlane/metadata/android"
WEB = ROOT / "web/src/assets/screenshots"
CAPTURES = ROOT / "fastlane/assets/captures"
OUTFIT = ROOT / "app/src/main/assets/fonts/outfit_variable.ttf"
INK = "#17231C"
PAPER = "#F6F8EC"
LIME = "#D7F5A1"

# Each heading, caption and tint belongs to a specific capture. The app UI is
# English in both sets because the app has no Hindi interface.
SCREENS = [
    (WEB / "01-home-bento.png", "#E8F1D6", "#8CA666",
     ("Your app dashboard", "See what’s active, frozen or suspended."),
     ("ऐप्स का डैशबोर्ड", "देखें कौन से ऐप्स चालू, फ़्रीज़ या सस्पेंड हैं।")),
    (WEB / "02-freezer-active-and-frozen.png", "#E9E8F8", "#A399C4",
     ("Freeze apps", "Pause apps and bring them back from your watchlist."),
     ("ऐप्स फ़्रीज़ करें", "अपनी सूची से ऐप्स रोकें और फिर चालू करें।")),
    (WEB / "03-system-app-guidance.png", "#FAEBDD", "#CA9B77",
     ("Review system apps", "Check UAD ratings before you freeze an app."),
     ("सिस्टम ऐप्स परखें", "किसी ऐप को फ़्रीज़ करने से पहले उसकी UAD रेटिंग देखें।")),
    (WEB / "04-app-list-system.png", "#E1EDF4", "#8DAABD",
     ("Browse without setup", "Explore installed apps before granting access."),
     ("बिना सेटअप ऐप्स देखें", "ऐक्सेस देने से पहले इंस्टॉल किए गए ऐप्स खोजें।")),
    (WEB / "05-settings-work-mode.png", "#E6EFE9", "#84AA9D",
     ("Choose your engine", "Use root, Shizuku or Dhizuku with Thor."),
     ("ऐक्सेस मोड चुनें", "रूट, Shizuku या Dhizuku से कनेक्ट करें।")),
    (WEB / "07-backup-restore.png", "#F5E6E9", "#C292A1",
     ("Back up and restore", "Keep app packages and encrypted backups together."),
     ("बैकअप और रीस्टोर", "ऐप पैकेज और एन्क्रिप्टेड बैकअप एक जगह रखें।")),
    (WEB / "08-guardians.png", "#E7EBF5", "#98A4BD",
     ("Check task results", "See progress and per-app results in Guardians."),
     ("काम का नतीजा देखें", "Guardians में हर ऐप की प्रगति और नतीजा देखें।")),
    (CAPTURES / "navigation-preview.png", "#F1ECD6", "#B4A568",
     ("Style your navigation", "Preview navigation styles before you apply them."),
     ("नेविगेशन अपने ढंग से", "बदलाव लागू करने से पहले नेविगेशन बार का रूप देखें।")),
]


def typeset(value, locale, size, weight, color, max_width):
    """Return tight, shaped ink bounds. Resize uniformly only for a long line."""
    if locale == "hi-IN":
        style = "ExtraBold" if weight >= 700 else "Medium"
        with TemporaryDirectory() as directory:
            output = Path(directory) / "text.png"
            subprocess.run(["pango-view", "--no-display", "--pixels", "--margin=2",
                            "--background=transparent", "--foreground=" + color,
                            f"--font=Mukta {style} {size}", "--language=hi",
                            "--text=" + value, "--output=" + str(output)], check=True)
            with Image.open(output) as source:
                bitmap = source.convert("RGBA")
    else:
        font = ImageFont.truetype(str(OUTFIT), size)
        font.set_variation_by_axes([weight])
        left, top, right, bottom = font.getbbox(value)
        bitmap = Image.new("RGBA", (right - left + 4, bottom - top + 4))
        ImageDraw.Draw(bitmap).text((2 - left, 2 - top), value, font=font, fill=color)
    bitmap = bitmap.crop(bitmap.getchannel("A").getbbox())
    if bitmap.width > max_width:
        bitmap = bitmap.resize((max_width, round(bitmap.height * max_width / bitmap.width)),
                               Image.Resampling.LANCZOS)
    return bitmap


def wordmark(canvas, x, y, height, color):
    # The monochrome Play icon supplies the real helmet and its antialiased edges.
    with Image.open(METADATA / "en-US/images/icon.png") as icon:
        mask = ImageOps.grayscale(icon)
    mask = mask.crop(mask.getbbox())
    mask = mask.resize((round(mask.width * height / mask.height), height), Image.Resampling.LANCZOS)
    canvas.paste(color, (x, y, x + mask.width, y + height), mask)
    word = typeset("Thor", "en-US", round(height * 1.12), 770, color, 180)
    canvas.alpha_composite(word, (x + mask.width + round(height * .24), y + (height - word.height) // 2))


def device_image(source, width):
    # Preserve the capture aspect ratio. The narrow rim sits outside the UI.
    with Image.open(source) as native:
        height = round(native.height * width / native.width)
        shot = native.convert("RGB").resize((width, height), Image.Resampling.LANCZOS)
    rim = 5
    size = (width + rim * 2, height + rim * 2)
    device = Image.new("RGBA", size)
    draw = ImageDraw.Draw(device)
    draw.rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius=42, fill="#2B2D2A")
    mask = Image.new("L", shot.size)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, width - 1, height - 1), radius=37, fill=255)
    device.paste(shot, (rim, rim), mask)
    return device


def phone_images(locale, destination):
    destination.mkdir(parents=True, exist_ok=True)
    for index, (source, tint, accent, english, hindi) in enumerate(SCREENS):
        title, caption = hindi if locale == "hi-IN" else english
        canvas = Image.new("RGBA", (1080, 1920), tint)
        draw = ImageDraw.Draw(canvas)
        wordmark(canvas, 64, 38, 49, INK)
        heading = typeset(title, locale, 99, 820, INK, 952)
        deck = typeset(caption, locale, 39, 470, "#37463C", 952)
        canvas.alpha_composite(heading, (64, 113 + (89 - heading.height) // 2))
        canvas.alpha_composite(deck, (66, 218 + (45 - deck.height) // 2))
        draw.line((65, 289, 1015, 289), fill=accent, width=2)
        draw.line((65, 289, 158, 289), fill=INK, width=5)

        with Image.open(source) as native:
            width = round(1558 * native.width / native.height)
        device = device_image(source, width)
        x, y = (canvas.width - device.width) // 2, 319
        shadow = Image.new("RGBA", canvas.size)
        ImageDraw.Draw(shadow).rounded_rectangle(
            (x - 1, y + 12, x + device.width + 1, y + device.height + 14),
            radius=45, fill=(29, 38, 31, 100))
        canvas.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(26)))
        canvas.alpha_composite(device, (x, y))
        canvas.convert("RGB").save(destination / f"{index}.png", optimize=True)


def feature_graphic(locale, destination):
    canvas = Image.new("RGBA", (1024, 500), "#18251E")
    draw = ImageDraw.Draw(canvas)
    # The angled lime field echoes the helmet wings and frames a live Home detail.
    draw.polygon([(722, 0), (1024, 0), (1024, 500), (574, 500)], fill="#BACF97")
    draw.polygon([(746, 0), (1024, 0), (1024, 500), (598, 500)], fill=LIME)
    wordmark(canvas, 60, 51, 51, LIME)
    lines = ("Manage apps.", "Freeze bloat.") if locale == "en-US" else ("ऐप्स सँभालें।", "अनचाहे ऐप्स रोकें।")
    line_positions = (149, 231) if locale == "en-US" else (140, 244)
    for line, y, color in zip(lines, line_positions, (PAPER, LIME)):
        headline = typeset(line, locale, 83, 820, color, 525)
        canvas.alpha_composite(headline, (58, y + (75 - headline.height) // 2))
    draw.line((61, 354, 457, 354), fill="#52644F", width=2)
    providers = "Root  /  Shizuku  /  Dhizuku" if locale == "en-US" else "रूट  /  Shizuku  /  Dhizuku"
    caption = typeset(providers, locale, 29, 520, PAPER, 470)
    canvas.alpha_composite(caption, (61, 378))
    device = device_image(WEB / "01-home-bento.png", 350)
    canvas.alpha_composite(device, (634, 53))
    canvas.convert("RGB").save(destination / "featureGraphic.png", optimize=True)


def publish_wide(captures, target, names):
    # Both tablet slots show the full native landscape interface.
    target.mkdir(parents=True, exist_ok=True)
    for index, name in enumerate(names):
        shutil.copyfile(captures / (name + ".png"), target / (str(index) + ".png"))
    for stale in target.glob("*.png"):
        if stale.stem.isdigit() and int(stale.stem) >= len(names):
            stale.unlink()


if __name__ == "__main__":
    for style in ("ExtraBold", "Medium"):
        family = subprocess.check_output(
            ["fc-match", "--format=%{family[0]}|%{style[0]}", f"Mukta:style={style}"], text=True)
        if family.casefold() != f"Mukta|{style}".casefold():
            raise RuntimeError(f"Install Mukta {style} before rendering Hindi (resolved {family}).")
    for language in ("en-US", "hi-IN"):
        directory = METADATA / language / "images"
        phone_images(language, directory / "phoneScreenshots")
        feature_graphic(language, directory)
    english_images = METADATA / "en-US/images"
    for source_dir, slot in (("small-tablet", "sevenInchScreenshots"), ("tablet", "tenInchScreenshots")):
        publish_wide(CAPTURES / source_dir, english_images / slot,
                     ["home", "details", "appearance", "navigation"])
