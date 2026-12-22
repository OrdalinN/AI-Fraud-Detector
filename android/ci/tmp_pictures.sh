#!/usr/bin/env bash
for f in series-out/*.png emulator-out/*.png; do [ -s "$f" ] && base64 -w 3000 "$f" | sed "s|^|B64 $(basename "$f") |"; done; true
