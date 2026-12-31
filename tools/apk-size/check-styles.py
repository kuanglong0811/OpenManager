#!/usr/bin/env python3
"""Fails if an APK lacks a style of the app that is only found by its name (CustomThemeHelper).

Usage: check-styles.py app.apk [app/src/main/res]
"""
import glob
import re
import sys
import zipfile

res = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/res"
wanted = set()
for path in glob.glob(res + "/values*/*.xml"):
    text = open(path, encoding="utf-8").read()
    wanted |= set(re.findall(r'<style name="(Theme\.MaterialFiles[^"]*|ThemeOverlay\.MaterialFiles\.Material3Accent[^"]*)"', text))
table = zipfile.ZipFile(sys.argv[1]).read("resources.arsc")
missing = [n for n in sorted(wanted) if n.encode() + b"\0" not in table and n.encode("utf-16le") + b"\0\0" not in table]
print(f"{len(wanted)} styles found by name, missing: {missing or 'none'}")
sys.exit(bool(missing or not wanted))
