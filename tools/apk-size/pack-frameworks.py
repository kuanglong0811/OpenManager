#!/usr/bin/env python3
"""Packs the frameworks of APKEditor (frameworks/android/android-23..36.apk) into one asset.

They are nearly the same file 14 times: together they take 0.6 MB, and one by one 2.4 MB. The newest
goes first, which is the one that is read most. Read by PackedFrameworks.kt.

Usage: pack-frameworks.py app/libs/APKEditor-*.jar app/src/main/assets/frameworks.xz
"""
import io
import lzma
import re
import struct
import sys
import zipfile

jar = zipfile.ZipFile(sys.argv[1])
versions = {int(m[1]): n for n in jar.namelist() if (m := re.fullmatch(r"frameworks/android/android-(\d+)\.apk", n))}
assert versions, "no frameworks in the jar"
out = io.BytesIO()
for version in sorted(versions, reverse=True):
    source = zipfile.ZipFile(io.BytesIO(jar.read(versions[version])))
    apk = io.BytesIO()
    with zipfile.ZipFile(apk, "w", zipfile.ZIP_STORED) as target:
        for entry in source.infolist():
            target.writestr(zipfile.ZipInfo(entry.filename), source.read(entry))
    out.write(struct.pack(">ii", version, len(apk.getvalue())) + apk.getvalue())
out.write(struct.pack(">ii", 0, 0))
# Each version repeats the one before, less than 1 MB back: the reader needs no more memory than this.
filters = [{"id": lzma.FILTER_LZMA2, "preset": 9 | lzma.PRESET_EXTREME, "dict_size": 2 << 20}]
packed = lzma.compress(out.getvalue(), check=lzma.CHECK_CRC32, filters=filters)
open(sys.argv[2], "wb").write(packed)
print(f"{sorted(versions)}: {len(out.getvalue())} -> {len(packed)} bytes")
