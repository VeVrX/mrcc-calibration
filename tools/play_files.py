"""Lays store/ out as Gradle Play Publisher wants it (android/app/src/main/play, not committed): python tools/play_files.py

--texts leaves the pictures out: a new language needs its texts sent first."""
import re, shutil, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PLAY = ROOT / "android/app/src/main/play"
shutil.rmtree(PLAY, ignore_errors=True)


def text(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(value.strip() + "\n", encoding="utf-8", newline="\n")


def picture(source, folder, name):
    if "--texts" in sys.argv: return
    (folder / "graphics" / name).mkdir(parents=True, exist_ok=True)
    shutil.copy(source, folder / "graphics" / name)


text(PLAY / "default-language.txt", "en-US")
text(PLAY / "contact-email.txt", "support@hdt-software.com")
text(PLAY / "contact-website.txt", "https://github.com/VeVrX/mrcc-calibration")
for listing in sorted((ROOT / "store").glob("*/listing.txt")):
    title, short, full = re.fullmatch(r"TITLE\n(.+?)\n\nSHORT DESCRIPTION\n(.+?)\n\nFULL DESCRIPTION\n(.+)",
                                      listing.read_text(encoding="utf-8").strip(), re.S).groups()
    to = PLAY / "listings" / listing.parent.name
    text(to / "title.txt", title)
    text(to / "short-description.txt", short)
    text(to / "full-description.txt", full)
    picture(ROOT / "store/icon-512.png", to, "icon")
    picture(listing.parent / "feature-1024x500.png", to, "feature-graphic")
    for shot in sorted(listing.parent.glob("[1-8]-*.png")):
        picture(shot, to, "phone-screenshots")
for notes in (ROOT / "store").glob("*/notes.txt"):
    text(PLAY / "release-notes" / notes.parent.name / "default.txt", notes.read_text(encoding="utf-8"))
print(len(list(PLAY.glob("listings/*"))), "listings")
