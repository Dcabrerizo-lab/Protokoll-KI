"""Store-Bilder zusammensetzen: Bildschirmfoto der echten App + Bildtext oben, auf Indigo.
Aufruf: python3 scripts/store/compose.py <android-shots> <ios-shots> <Ausgabe>
  android-shots: Ordner mit 01-start.png … 08-datenschutz.png (Store-Bilder, StoreShotsTest)
  ios-shots:     Ordner mit 01-meetings.png … 10-settings.png (ios.yml, Artefakt ios-simulator)
Ergebnis: play/ (8 × 1080×1920), ios-6.9/ (10 × 1320×2868), ios-6.5/ (10 × 1242×2688),
play-symbol-512.png, play-werbegrafik-1024x500.png, ios-symbol-1024.png"""
import pathlib, subprocess, sys, os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

INDIGO = (79, 70, 229)
INDIGO_DUNKEL = (55, 48, 163)
WEISS = (255, 255, 255)
HELL = (224, 231, 255)
FONT_DIR = pathlib.Path("/usr/share/fonts/opentype/inter")
HERE = pathlib.Path(__file__).resolve().parent

PLAY = [  # Datei, Überschrift, Unterzeile
    ("01-start", "Besprechungen offline protokollieren", "Keine Cloud, kein Konto"),
    ("02-protokoll", "Fertiges Ergebnisprotokoll", "Themen, Beschlüsse, offene Punkte"),
    ("03-aufgaben", "Wer macht was bis wann", "Aufgaben automatisch erkannt"),
    ("04-transkript", "Erkennt, wer spricht", "Wortprotokoll mit Zeitmarken"),
    ("05-notiz", "Sprachnotiz statt Tipparbeit", "Nach Gespräch, Hausbesuch oder Visite"),
    ("06-ordner", "Direkt in die richtige Akte", "Ordner je Klient/in, Patient/in, Gremium"),
    ("07-team", "Teamarbeit über den eigenen Server", "Ende-zu-Ende verschlüsselt"),
    ("08-datenschutz", "Alles bleibt auf dem Handy", "Auch im Flugmodus"),
]
IOS = [
    ("01-meetings", "Besprechungen offline protokollieren", "Keine Cloud, kein Konto"),
    ("02-detail-0", "Fertiges Ergebnisprotokoll", "Themen, Beschlüsse, offene Punkte"),
    ("03-detail-1", "Wer macht was bis wann", "Aufgaben automatisch erkannt"),
    ("04-detail-2", "Erkennt, wer spricht", "Wortprotokoll mit Zeitmarken"),
    ("05-note-0", "Sprachnotiz statt Tipparbeit", "Nach Gespräch, Hausbesuch oder Visite"),
    ("06-folder", "Direkt in die richtige Akte", "Ordner je Klient/in, Patient/in, Gremium"),
    ("07-tasks", "Alle Aufgaben im Blick", "Eigene und die des Teams"),
    ("08-team", "Teamarbeit über den eigenen Server", "Ende-zu-Ende verschlüsselt"),
    ("09-inbox", "Team-Postfach, ein- und ausschaltbar", "Protokolle, Aufgaben, kurze Nachrichten"),
    ("10-settings", "Alles bleibt auf dem iPhone", "Auch im Flugmodus"),
]


def font(weight, size):
    return ImageFont.truetype(str(FONT_DIR / f"Inter-{weight}.otf"), size)


def wrap(draw, text, f, width):
    words, lines, cur = text.split(), [], ""
    for w in words:
        t = (cur + " " + w).strip()
        if draw.textlength(t, font=f) <= width or not cur: cur = t
        else: lines.append(cur); cur = w
    return lines + [cur]


def gradient(w, h):
    img = Image.new("RGB", (w, h), INDIGO)
    px = ImageDraw.Draw(img)
    for y in range(h):
        a = y / h
        px.line([(0, y), (w, y)], fill=tuple(int(INDIGO[i] * (1 - a) + INDIGO_DUNKEL[i] * a) for i in range(3)))
    return img


def compose(shot, title, sub, w, h):
    img = gradient(w, h)
    d = ImageDraw.Draw(img)
    s = w / 1080
    ft, fs = font("Bold", int(64 * s)), font("Medium", int(38 * s))
    margin = int(70 * s)
    y = int(110 * s)
    for line in wrap(d, title, ft, w - 2 * margin):
        d.text((w / 2, y), line, font=ft, fill=WEISS, anchor="ma"); y += int(78 * s)
    y += int(14 * s)
    d.text((w / 2, y), sub, font=fs, fill=HELL, anchor="ma")
    top = y + int(90 * s)
    # Bildschirmfoto: unten angeschnitten, abgerundet, mit Schatten
    src = Image.open(shot).convert("RGB")
    sw = int(w * 0.80)
    sh = int(src.height * sw / src.width)
    src = src.resize((sw, sh), Image.LANCZOS)
    r = int(54 * s)
    mask = Image.new("L", (sw, sh), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, sw - 1, sh - 1], r, fill=255)
    x = (w - sw) // 2
    shadow = Image.new("L", (w, h), 0)
    ImageDraw.Draw(shadow).rounded_rectangle([x, top + int(16 * s), x + sw, top + sh + int(16 * s)], r, fill=110)
    shadow = shadow.filter(ImageFilter.GaussianBlur(int(28 * s)))
    img.paste((20, 16, 80), (0, 0), shadow)
    border = int(10 * s)
    ImageDraw.Draw(img).rounded_rectangle([x - border, top - border, x + sw + border, top + sh + border], r + border, fill=(17, 17, 27))
    img.paste(src, (x, top), mask)
    return img


def icon(size, out):
    env = dict(os.environ, NODE_PATH=subprocess.run(["npm", "root", "-g"], capture_output=True, text=True).stdout.strip())
    subprocess.run(["node", str(HERE / "render_icon.js"), str(size), str(out)], check=True, env=env)


def feature(out, icon_png):
    w, h = 1024, 500
    img = gradient(w, h)
    d = ImageDraw.Draw(img)
    ic = Image.open(icon_png).convert("RGB").resize((260, 260), Image.LANCZOS)
    m = Image.new("L", ic.size, 0); ImageDraw.Draw(m).rounded_rectangle([0, 0, 259, 259], 58, fill=255)
    ImageDraw.Draw(img).rounded_rectangle([66, 116, 334, 384], 62, fill=(255, 255, 255))
    img.paste(ic, (70, 120), m)
    d.text((380, 150), "Protokoll KI", font=font("Bold", 74), fill=WEISS)
    for i, t in enumerate(["Besprechungen und Diktate", "offline protokollieren.", "Ohne Cloud, ohne Konto."]):
        d.text((382, 250 + i * 46), t, font=font("Medium", 36), fill=HELL if i < 2 else WEISS)
    img.save(out)


def main(android, ios, out):
    out = pathlib.Path(out)
    for sub in ("play", "ios-6.9", "ios-6.5"): (out / sub).mkdir(parents=True, exist_ok=True)
    for name, t, s in PLAY:
        p = pathlib.Path(android) / f"{name}.png"
        if p.exists(): compose(p, t, s, 1080, 1920).save(out / "play" / f"{name}.png")
        else: print("fehlt:", p)
    for name, t, s in IOS:
        p = pathlib.Path(ios) / f"{name}.png"
        if not p.exists(): print("fehlt:", p); continue
        compose(p, t, s, 1320, 2868).save(out / "ios-6.9" / f"{name}.png")
        compose(p, t, s, 1242, 2688).save(out / "ios-6.5" / f"{name}.png")
    icon(1024, out / "ios-symbol-1024.png")
    icon(512, out / "play-symbol-512.png")
    feature(out / "play-werbegrafik-1024x500.png", out / "ios-symbol-1024.png")


if __name__ == "__main__":
    main(*sys.argv[1:4])
