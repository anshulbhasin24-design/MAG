#!/usr/bin/env python3
"""Stage the UI and the portal config into the Fire TV app's assets.

Copies web/ into app/src/main/assets/web/ with this folder's transport.js (the page's
bridge to the app), firetv.js (the Fire TV remote) and theme.css (the Fire TV look), and writes your config.json, merged
with the defaults below, to app/src/main/assets/config.json. Gradle runs this on every
build; by hand:

    python3 fire-tv/stage.py

The Fire TV build reads only web/ and config.json from outside this folder, so changes to
android-tv/ or tv/ don't affect it.

assets/ holds your device IDs, so it is gitignored and must never be committed.
"""
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(HERE, "app", "src", "main", "assets")
OUT_WEB = os.path.join(ASSETS, "web")
SCRIPTS = ["transport.js", "firetv.js"]   # from this folder, loaded in this order before app.js
THEME = "theme.css"                       # from this folder: the Fire TV look, over app.css

# The portal settings config.json may leave out (the same values the other builds use).
DEFAULTS = {
    "portal": "http://fresh4k.cc",
    "api_path": "/stalker_portal/server/load.php",
    "mac": "", "timezone": "Europe/London", "model": "MAG544", "link": "WiFi",
    "device_id": "", "device_id2": "",
    "user_agent": ("Mozilla/5.0 (Unknown; Linux) AppleWebKit/538.1 (KHTML, like Gecko) "
                   "MAG200 stbapp ver: 4 rev: 734 Mobile Safari/538.1"),
    # Same as server.py: these languages first in Movies & Series and Live TV.
    "language_order": [["ENGLISH", "HOLLYWOOD"], ["HINDI", "BOLLYWOOD"]],
}


def main():
    cfg_path = os.path.join(ROOT, "config.json")
    if not os.path.exists(cfg_path):
        sys.exit("config.json not found in the repo root (see the main README)")
    with open(cfg_path) as f:
        cfg = dict(DEFAULTS, **json.load(f))
    cfg["mac"] = cfg["mac"].upper()

    # The MAG's copy, served by PortalServer on port 8080: web/ exactly as server.py serves it,
    # without transport.js (which would make the page think it runs on the TV).
    out_mag = os.path.join(ASSETS, "mag")
    if os.path.exists(out_mag):
        shutil.rmtree(out_mag)
    shutil.copytree(os.path.join(ROOT, "web"), out_mag, ignore=shutil.ignore_patterns("subtest.html"))

    if os.path.exists(OUT_WEB):
        shutil.rmtree(OUT_WEB)
    shutil.copytree(os.path.join(ROOT, "web"), OUT_WEB, ignore=shutil.ignore_patterns("subtest.html"))
    for js in SCRIPTS:
        shutil.copy(os.path.join(HERE, js), OUT_WEB)

    index = os.path.join(OUT_WEB, "index.html")
    with open(index) as f:
        page = f.read()
    anchor = '<script src="app.js"></script>'
    if anchor not in page:
        sys.exit("web/index.html changed: update stage.py's script anchor")
    tags = "".join('<script src="%s"></script>\n' % js for js in SCRIPTS)
    page = page.replace(anchor, tags + anchor)
    # The Fire TV look (theme.css), after app.css so that it wins. The MAG copy keeps app.css alone.
    css_anchor = '<link rel="stylesheet" href="app.css">'
    if css_anchor not in page:
        sys.exit("web/index.html changed: update stage.py's stylesheet anchor")
    shutil.copy(os.path.join(HERE, THEME), OUT_WEB)
    page = page.replace(css_anchor, css_anchor + '\n<link rel="stylesheet" href="%s">' % THEME)
    with open(index, "w") as f:
        f.write(page)

    with open(os.path.join(ASSETS, "config.json"), "w") as f:
        json.dump(cfg, f, indent=2)
    print("staged", OUT_WEB, "and", os.path.join(ASSETS, "config.json"))


if __name__ == "__main__":
    main()
