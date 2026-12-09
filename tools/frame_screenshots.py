"""Frames raw phone captures into 1080x1920 Play Store screenshots.

usage: python tools/frame_screenshots.py RAW_DIR OUT_DIR

RAW_DIR holds the raw `adb exec-out screencap -p` captures named in SHOTS below.
Style: teal background, white bold title, light subtitle, dark phone frame cut by
the bottom edge (see docs/google-play.md, "Regenerating the screenshots").
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

W, H = 1080, 1920
BG = (13, 148, 136)          # #0D9488
CURVE = (15, 118, 110)       # #0F766E
TITLE = (255, 255, 255)
SUBTITLE = (204, 251, 241)   # #CCFBF1
FRAME = (17, 17, 17)
FONT_DIR = os.path.join(os.environ.get("WINDIR", "C:/Windows"), "Fonts")

# (output name, raw capture, title, subtitle)
SHOTS = [
    ("1_home.png", "home.png", "Your phone becomes a keyboard & mouse",
     "Windows, macOS & Linux, nothing to install"),
    ("2_presenter.png", "presenter.png", "Control your slides",
     "Big buttons or the phone's volume keys"),
    ("3_presenter-locked.png", "presenter_locked.png", "Lock the screen, keep the volume keys",
     "No accidental taps during your talk"),
    ("4_keyboard.png", "keyboard.png", "Type with your own keyboard",
     "Shortcuts, F-keys, arrows and media keys"),
    ("5_password.png", "password.png", "Hide passwords as you type",
     "Your phone keyboard won't learn them"),
    ("6_mouse.png", "mouse.png", "A touchpad in your hand",
     "Click, right-click, scroll and drag"),
    ("7_layout-picker.png", "layout_picker.png", "Exact typing on every layout",
     "US and French AZERTY for Windows, Linux and Mac"),
    ("8_usb.png", "usb_hosts.png", "No Bluetooth? Use a USB cable",
     "Rooted phones: computers and OTG phones"),
]


def font(name, size):
    return ImageFont.truetype(os.path.join(FONT_DIR, name), size)


def wrap(draw, text, fnt, max_width):
    """One line if it fits, else two lines split where the longer one is shortest."""
    if draw.textlength(text, font=fnt) <= max_width:
        return [text]
    words = text.split()
    splits = [(" ".join(words[:i]), " ".join(words[i:])) for i in range(1, len(words))]
    return list(min(splits, key=lambda ab: max(draw.textlength(t, font=fnt) for t in ab)))


def frame(raw_path, title, subtitle):
    img = Image.new("RGB", (W, H), BG)

    # soft darker curve, bottom right
    curve = Image.new("L", (W, H), 0)
    ImageDraw.Draw(curve).ellipse((640, 1395, 2600, 3600), fill=255)
    img.paste(Image.new("RGB", (W, H), CURVE), (0, 0), curve)

    draw = ImageDraw.Draw(img)
    tf, sf = font("segoeuib.ttf", 72), font("segoeui.ttf", 40)
    lines = wrap(draw, title, tf, 920)
    y = 115
    for line in lines:
        draw.text((W / 2, y + 40), line, font=tf, fill=TITLE, anchor="mm")
        y += 76
    draw.text((W / 2, 325), subtitle, font=sf, fill=SUBTITLE, anchor="mm")

    # phone: shadow, frame, screen
    px0, py0, px1 = 180, 430, 900
    shadow = Image.new("L", (W, H), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((px0, py0 + 10, px1, H + 200), 95, fill=110)
    shadow = shadow.filter(ImageFilter.GaussianBlur(28))
    img.paste(Image.new("RGB", (W, H), (6, 70, 64)), (0, 0), shadow)
    draw.rounded_rectangle((px0, py0, px1, H + 200), 95, fill=FRAME)

    raw = Image.open(raw_path).convert("RGB")
    sw = px1 - px0 - 30
    sh = round(raw.height * sw / raw.width)
    screen = raw.resize((sw, sh), Image.LANCZOS)
    mask = Image.new("L", (sw, sh), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, sw - 1, sh + 200), 80, fill=255)
    img.paste(screen, (px0 + 15, py0 + 15), mask)
    return img


def main(raw_dir, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    for out, raw, title, subtitle in SHOTS:
        frame(os.path.join(raw_dir, raw), title, subtitle).save(os.path.join(out_dir, out), optimize=True)
        print(out)


if __name__ == "__main__":
    main(*sys.argv[1:3])
