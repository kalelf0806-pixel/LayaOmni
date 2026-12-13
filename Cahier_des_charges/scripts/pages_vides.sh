#!/data/data/com.termux/files/usr/bin/bash
# pages_vides.sh — detecte les pages entierement vides (ni texte ni image)
# Rapport seulement, aucune suppression. Usage : bash pages_vides.sh Nom.pdf
set -Eeuo pipefail
SRC="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
[ $# -eq 1 ] || { echo "Usage : bash pages_vides.sh Nom_du_livre.pdf"; exit 1; }
IN="$SRC/$1"; [ -f "$IN" ] || IN="$1"
[ -f "$IN" ] || { echo "ERREUR : introuvable : $1"; exit 1; }
python3 - "$IN" <<'PY'
import subprocess, sys
path = sys.argv[1]
text = subprocess.run(["pdftotext", path, "-"], capture_output=True, text=True).stdout
pages_text = text.split("\f")
listing = subprocess.run(["pdfimages", "-list", path], capture_output=True, text=True).stdout.splitlines()[2:]
pages_images = set()
for line in listing:
    parts = line.split()
    if parts and parts[0].isdigit():
        pages_images.add(int(parts[0]))
blank = []
for i, t in enumerate(pages_text, start=1):
    if not t.strip() and i not in pages_images:
        blank.append(i)
print(f"{path} : {len(pages_text)} pages texte, {len(pages_images)} pages avec images")
print(f"pages entierement vides (ni texte ni image) : {len(blank)}")
print(blank[:100])
PY
