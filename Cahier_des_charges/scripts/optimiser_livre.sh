#!/data/data/com.termux/files/usr/bin/bash
# optimiser_livre.sh — recompression structurelle qpdf, sans toucher
# ni au texte ni aux images. Usage : bash optimiser_livre.sh Nom.pdf
set -Eeuo pipefail
SRC="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
DEV="/storage/emulated/0/Download/LayaOmni_dev"
[ $# -eq 1 ] || { echo "Usage : bash optimiser_livre.sh Nom_du_livre.pdf"; exit 1; }
IN="$SRC/$1"; [ -f "$IN" ] || { echo "ERREUR : introuvable : $IN"; exit 1; }
mkdir -p "$DEV"; OUT="$DEV/${1%.pdf}_optimise.pdf"
time qpdf --object-streams=generate --compress-streams=y \
  --recompress-flate --compression-level=9 "$IN" "$OUT"
echo "$1 : $(stat -c%s "$IN") octets -> $(basename "$OUT") : $(stat -c%s "$OUT") octets"
echo "pages : $(pdfinfo "$OUT" 2>/dev/null | awk '/^Pages:/{print $2}')"
echo "mots : $(pdftotext "$OUT" - 2>/dev/null | wc -w)"
sha256sum "$OUT"
