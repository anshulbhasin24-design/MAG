#!/usr/bin/env python3
"""Stage the UI and the portal config into the Android app's assets.

Copies web/ into app/src/main/assets/web/ with tv/app/transport.js (the page's bridge to
the app), this folder's androidtv.js (the remote) and theme.css (the look), and writes your config.json (merged with the same defaults as
tv/build.py) to app/src/main/assets/config.json. The Gradle build runs this for you
(task stageWeb); you can also run it by hand:

    python3 android-tv/stage.py

assets/ holds your device IDs, so it is gitignored and must never be committed.
"""
import importlib.util
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(HERE, "app", "src", "main", "assets")
OUT_WEB = os.path.join(ASSETS, "web")
# Loaded in this order before app.js.
SCRIPTS = [os.path.join(ROOT, "tv", "app", "transport.js"), os.path.join(HERE, "androidtv.js")]
THEME = "theme.css"                       # from this folder: the Android TV look, over app.css


def load_defaults():
    # Reuse the LG build's defaults so the two builds can't drift apart.
    spec = importlib.util.spec_from_file_location("tv_build", os.path.join(ROOT, "tv", "build.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod.DEFAULTS


def main():
    cfg_path = os.path.join(ROOT, "config.json")
    if not os.path.exists(cfg_path):
        sys.exit("config.json not found in the repo root (see the main README)")
    with open(cfg_path) as f:
        cfg = dict(load_defaults(), **json.load(f))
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
        shutil.copy(js, OUT_WEB)

    # The same script-tag injection as tv/build.py, minus the webOS library.
    index = os.path.join(OUT_WEB, "index.html")
    with open(index) as f:
        page = f.read()
    anchor = '<script src="app.js"></script>'
    if anchor not in page:
        sys.exit("web/index.html changed: update stage.py's script anchor")
    tags = "".join('<script src="%s"></script>\n' % os.path.basename(js) for js in SCRIPTS)
    page = page.replace(anchor, tags + anchor)
    # theme.css goes after app.css so that it wins. The MAG copy keeps app.css alone.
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
