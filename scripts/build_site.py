#!/usr/bin/env python3
"""Builds the GitHub Pages site: copies site/ to _site/ and renders PRIVACY.md as privacy.html.

Needs the `markdown` package (pip install markdown).
"""
import html
import pathlib
import shutil

import markdown

root = pathlib.Path(__file__).resolve().parent.parent
out = root / "_site"
shutil.rmtree(out, ignore_errors=True)
shutil.copytree(root / "site", out)

body = markdown.markdown((root / "PRIVACY.md").read_text(encoding="utf-8"), extensions=["extra"])
title = "Privacy policy · Adv Notes"
(out / "privacy.html").write_text(f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{html.escape(title)}</title>
<link rel="icon" href="img/icon.svg" type="image/svg+xml">
<link rel="stylesheet" href="style.css">
</head>
<body>
<nav><div class="wrap"><a class="brand" href="./"><img src="img/icon.svg" alt="">Adv Notes</a>
<a class="link" href="https://github.com/moondotgz/adv-notes">GitHub</a></div></nav>
<main class="wrap doc">
{body}
</main>
</body>
</html>
""", encoding="utf-8")
print(f"Built {out}")
