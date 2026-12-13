#!/data/data/com.termux/files/usr/bin/bash
# degraisser_livre.sh — degraissage generique d'un livre source
# Usage : bash degraisser_livre.sh Nom_du_livre.pdf
# Sortie de test dans Download/LayaOmni_dev/ (jamais d'ecrasement de la source)
set -Eeuo pipefail
SRC="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
DEV="/storage/emulated/0/Download/LayaOmni_dev"
[ $# -eq 1 ] || { echo "Usage : bash degraisser_livre.sh Nom_du_livre.pdf"; exit 1; }
IN="$SRC/$1"
[ -f "$IN" ] || { echo "ERREUR : introuvable : $IN"; exit 1; }
mkdir -p "$DEV"
OUT="$DEV/${1%.pdf}_allege.pdf"
gs -sDEVICE=pdfwrite -dCompatibilityLevel=1.7 -dNOPAUSE -dQUIET -dBATCH \
  -dDownsampleColorImages=true -dColorImageResolution=200 \
  -dColorImageDownsampleType=/Bicubic \
  -dAutoFilterColorImages=false -dColorImageFilter=/DCTEncode \
  -dDownsampleGrayImages=true -dGrayImageResolution=200 \
  -dGrayImageDownsampleType=/Bicubic \
  -dAutoFilterGrayImages=false -dGrayImageFilter=/DCTEncode \
  -dDownsampleMonoImages=true -dMonoImageResolution=300 \
  -dJPEGQ=82 -dEmbedAllFonts=true -dSubsetFonts=true -dCompressFonts=true \
  -dDetectDuplicateImages=true -sOutputFile="$OUT" "$IN"
echo "$1 : $(stat -c%s "$IN") octets -> $(basename "$OUT") : $(stat -c%s "$OUT") octets"
echo "pages source : $(pdfinfo "$IN" 2>/dev/null | awk '/^Pages:/{print $2}')"
echo "pages allege : $(pdfinfo "$OUT" 2>/dev/null | awk '/^Pages:/{print $2}')"
echo "mots source : $(pdftotext "$IN" - 2>/dev/null | wc -w)"
echo "mots allege : $(pdftotext "$OUT" - 2>/dev/null | wc -w)"
sha256sum "$OUT"
