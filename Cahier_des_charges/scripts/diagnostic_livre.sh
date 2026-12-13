#!/data/data/com.termux/files/usr/bin/bash
# diagnostic_livre.sh — avant tout degraissage : type reel, metadonnees,
# pourquoi le fichier est lourd. Usage : bash diagnostic_livre.sh fichier.pdf
# Rapport ajoute dans Download/LayaOmni_dev/diagnostic_livres.txt
set -Eeuo pipefail
SRC="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
OUT="/storage/emulated/0/Download/LayaOmni_dev/diagnostic_livres.txt"
mkdir -p "$(dirname "$OUT")"
[ $# -eq 1 ] || { echo "Usage : bash diagnostic_livre.sh Nom_du_livre.pdf"; exit 1; }
IN="$1"; [ -f "$IN" ] || IN="$SRC/$1"
[ -f "$IN" ] || { echo "ERREUR : introuvable : $1"; exit 1; }
{
echo "===== $(basename "$IN") : $(stat -c%s "$IN") octets ====="
echo "--- type reel (magic bytes) ---"
python3 - "$IN" <<'PYEOF'
import sys
with open(sys.argv[1],"rb") as f: head=f.read(16)
print("magic :", head[:8])
print("PDF" if head.startswith(b"%PDF") else "ZIP/EPUB" if head.startswith(b"PK") else "autre")
PYEOF
case "$IN" in
*.pdf|*.PDF)
  echo "--- metadonnees pdfinfo ---"; pdfinfo "$IN" 2>/dev/null
  echo "--- polices embarquees (pdffonts) ---"; pdffonts "$IN" 2>/dev/null | sed -n "1,40p"
  echo "nombre de polices : $(pdffonts "$IN" 2>/dev/null | tail -n +3 | wc -l)"
  echo "--- pieces jointes / fichiers embarques ---"; pdfdetach -list "$IN" 2>/dev/null || true
  echo "--- structure qpdf ---"; qpdf --check "$IN" 2>&1 | sed -n "1,20p" || true
  echo "--- images (resume) ---"
  pdfimages -list "$IN" 2>/dev/null | tail -n +3 | awk '{n++; enc[$9]++} END {print "images :", n; for (e in enc) print "  encodage", e, ":", enc[e]}'
  ;;
*.epub)
  echo "--- contenu epub (zip) ---"; unzip -l "$IN" | sort -k1 -n | tail -20
  ;;
*)
  echo "extension non PDF/EPUB : diagnostic manuel"
  ;;
esac
echo
} | tee -a "$OUT"
echo "Rapport : $OUT"
