"""Checks every translation against the English: python tools/check_translations.py [values-de ...]"""
import re, sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "android/app/src/main/res"
# What must come through unchanged: values filled in by the app, figures, codes, names.
KEEP = re.compile(r"%(?:\d\$)?[sd]|\{[^}]+\}|\\n|C1A67-78|ELM327|OBDLink (?:MX|CX|EX)|ELS27|vLinker|OBDrift|Mazda|OTG|USB|\d+(?:[.,]\d+)?")
PLURALS = {"one other": "en da de el es et fi hu it nb nl sv tr bg es-419 pt-PT pt-BR hi fr",
           "other": "in ja ko ms th vi zh-Hans zh-Hant", "one few other": "hr sr ro",
           "one few many other": "cs sk pl ru uk lt", "zero one other": "lv", "one two few other": "sl"}
SHORT, FULL, TITLE = 80, 4000, 30


def read(path):
    out = {}
    for e in ET.parse(path).getroot():
        name = e.attrib["name"]
        if e.tag == "string":
            out[name] = "".join(e.itertext())
        elif e.tag == "string-array":
            for i, item in enumerate(e):
                out[f"{name}[{i}]"] = "".join(item.itertext())
        elif e.tag == "plurals":
            out[name] = {i.attrib["quantity"]: "".join(i.itertext()) for i in e}
    return out


def kept(text):
    return Counter(t.replace(",", ".") for t in KEEP.findall(text))


def check(folder, english):
    bad = []
    path = RES / folder / "strings.xml"
    try:
        there = read(path)
    except Exception as e:
        return [f"{folder}: {e}"]
    if re.search(r"(?<!\\)'", re.sub(r"<!--.*?-->|<\?.*?\?>", "", path.read_text(encoding="utf-8"), flags=re.S)):
        bad.append("a straight apostrophe: write ’")
    tag = re.sub(r"^values-(b\+)?", "", folder).replace("+", "-")
    for k in english.keys() - there.keys():
        bad.append(f"missing {k}")
    for k in there.keys() - english.keys():
        bad.append(f"unknown {k}")
    for k in english.keys() & there.keys():
        a, b = english[k], there[k]
        if isinstance(a, dict):
            want = next((set(q.split()) for q, tags in PLURALS.items() if tag in tags.split()), None)
            if want and not want <= set(b):
                bad.append(f"{k}: needs {sorted(want)}")
            if any("%d" not in v for q, v in b.items() if q == "other"):
                bad.append(f"{k}: %d lost")
        elif not b.strip():
            bad.append(f"empty {k}")
        elif kept(a) != kept(b):
            bad.append(f"{k}: {dict(kept(a) - kept(b))} lost, {dict(kept(b) - kept(a))} added")
    return [f"{folder}: {b}" for b in bad]


def check_listing(path):
    t = path.read_text(encoding="utf-8")
    m = re.fullmatch(r"TITLE\n(.+?)\n\nSHORT DESCRIPTION\n(.+?)\n\nFULL DESCRIPTION\n(.+)", t.strip(), re.S)
    if not m:
        return [f"{path.parent.name}: the three English headings are needed"]
    bad = [f"{path.parent.name}: {n} has {len(v)} characters, {top} at most"
           for n, v, top in zip(("title", "short", "full"), m.groups(), (TITLE, SHORT, FULL)) if len(v) > top]
    for word in ("C1A67-78", "GHP9-67Y1X", "https://github.com/VeVrX/mrcc-calibration", "OBDrift", "AGPL-3.0"):
        if word not in t:
            bad.append(f"{path.parent.name}: {word} lost")
    return bad


if __name__ == "__main__":
    asked = sys.argv[1:]
    english = read(RES / "values/strings.xml")
    folders = [a for a in asked if a.startswith("values-")] if asked else sorted(
        p.parent.name for p in RES.glob("values-*/strings.xml"))
    listings = [ROOT / "store" / a / "listing.txt" for a in asked if not a.startswith("values-")] if asked else sorted(
        (ROOT / "store").glob("*/listing.txt"))
    bad = [b for f in folders for b in check(f, english)] + [b for p in listings for b in check_listing(p)]
    print("\n".join(bad) or f"{len(folders)} languages and {len(listings)} listings are complete")
    sys.exit(bool(bad))
