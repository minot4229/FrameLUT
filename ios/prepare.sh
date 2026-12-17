#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p Looks
python3 -m zipfile -e ../luts/park-morning-10.zip Looks
xcodegen generate
