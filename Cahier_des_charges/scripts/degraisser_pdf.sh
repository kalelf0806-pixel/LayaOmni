#!/data/data/com.termux/files/usr/bin/bash
# degraisser_pdf.sh — recompresse les images d'un PDF (JPEG, plafond ppi)
# sans toucher au texte. Usage :
#   bash degraisser_pdf.sh test    # pages de test 608,629,630,799,1288
#   bash degraisser_pdf.sh complet # tout le livre -> Cognitive_Neuroscience_v7.pdf (base v5 nettoyee des portraits)
set -Eeuo pipefail

SRC_DIR="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
IN="$SRC_DIR/Cognitive_Neuroscience_copie_allegee_v5.pdf"
PPI="${PPI:-200}"
JPEGQ="${JPEGQ:-82}"

for cmd in gs qpdf pdfimages; do
  command -v "$cmd" >/dev/null || {
    echo "ERREUR : commande absente : $cmd"
    echo "Installe avec : pkg install ghostscript qpdf poppler"
    exit 1
  }
done
[ -f "$IN" ] || { echo "ERREUR : introuvable : $IN"; exit 1; }

degraisser() {
  local src="$1" dst="$2"
  gs -sDEVICE=pdfwrite -dCompatibilityLevel=1.7 \
    -dNOPAUSE -dQUIET -dBATCH \
    -dDownsampleColorImages=true -dColorImageResolution="$PPI" \
    -dColorImageDownsampleType=/Bicubic \
    -dAutoFilterColorImages=false -dColorImageFilter=/DCTEncode \
    -dDownsampleGrayImages=true -dGrayImageResolution="$PPI" \
    -dGrayImageDownsampleType=/Bicubic \
    -dAutoFilterGrayImages=false -dGrayImageFilter=/DCTEncode \
    -dDownsampleMonoImages=true -dMonoImageResolution=300 \
    -dJPEGQ="$JPEGQ" \
    -dEmbedAllFonts=true -dSubsetFonts=true -dCompressFonts=true \
    -dDetectDuplicateImages=true \
    -sOutputFile="$dst" "$src"
  echo "$(basename "$src") : $(stat -c%s "$src") octets -> $(basename "$dst") : $(stat -c%s "$dst") octets"
}

case "${1:-test}" in
  test)
    TMP="/storage/emulated/0/Download/LayaOmni_dev/test_degraissage"
    mkdir -p "$TMP"
    qpdf "$IN" --pages . 608,629,630,799,1288 -- "$TMP/pages_test.pdf"
    degraisser "$TMP/pages_test.pdf" "$TMP/pages_test_v7.pdf"
    echo "--- images apres degraissage ---"
    pdfimages -list "$TMP/pages_test_v7.pdf"
    echo "Compare visuellement $TMP/pages_test.pdf et $TMP/pages_test_v7.pdf"
    ;;
  complet)
    degraisser "$IN" "$SRC_DIR/Cognitive_Neuroscience_v7.pdf"
    echo "--- verification ---"
    pdfimages -list "$SRC_DIR/Cognitive_Neuroscience_v7.pdf" | head -20
    echo "Si le resultat est bon, lance sync-laya : la v6 partira dans Dropbox."
    ;;
  *)
    echo "Usage : bash degraisser_pdf.sh [test|complet]"
    exit 1
    ;;
esac
