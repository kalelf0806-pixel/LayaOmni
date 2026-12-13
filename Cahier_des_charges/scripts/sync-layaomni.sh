#!/data/data/com.termux/files/usr/bin/bash
# sync-layaomni.sh — a lancer quand Kal arrete le developpement.
# GitHub fait foi : ce script copie le developpement de GitHub (branche main)
# vers le telephone, puis sauvegarde telephone -> Dropbox.
# Les tests et bricolages Termux ne sont pas ecrases sans sauvegarde :
# tout travail local non commite est mis de cote dans une branche datee.
# Les cles ne quittent jamais le telephone : Keys/ est exclu de Dropbox.
set -Eeuo pipefail

REPO="$HOME/LayaOmni"
PHONE="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges"
DROPBOX="dropbox:Cahier_des_charges"
STAMP="$(date +%Y%m%d_%H%M%S)"

for cmd in git rclone python3 sha256sum; do
  command -v "$cmd" >/dev/null || { echo "ERREUR : commande absente : $cmd"; exit 1; }
done
[ -d "$REPO/.git" ] || { echo "ERREUR : depot Git introuvable : $REPO"; exit 1; }
mkdir -p "$PHONE"

echo "=== 0/5 Normalisation des noms sur le telephone (espaces -> _) ==="
python3 - "$PHONE" <<'PYEOF'
import os, sys
phone = sys.argv[1]
for root, dirs, names in os.walk(phone):
    if os.path.relpath(root, phone).split(os.sep)[0] == "Keys":
        dirs[:] = []
        continue
    for n in names:
        if " " in n:
            old = os.path.join(root, n)
            new = os.path.join(root, n.replace(" ", "_"))
            if not os.path.exists(new):
                os.rename(old, new)
                print("renomme :", n, "->", os.path.basename(new))
PYEOF

echo "=== 1/5 GitHub -> clone Termux (main fait foi) ==="
cd "$REPO"
git fetch origin main --prune --quiet
if [ -n "$(git status --porcelain)" ]; then
  echo "Travail local non commite detecte : sauvegarde dans bricolage-$STAMP"
  git checkout -b "bricolage-$STAMP" --quiet
  git add -A -- ':!*.pdf' ':!*.epub' ':!*.db' && git commit -m "bricolage local sauvegarde avant sync $STAMP" --quiet
fi
git checkout main --quiet
git reset --hard origin/main --quiet
echo "main : $(git rev-parse --short HEAD) — $(git log -1 --format=%s)"

echo "=== 2/5 Clone -> telephone (Cahier_des_charges, Keys preserve) ==="
python3 - "$REPO" "$PHONE" <<'PY'
import os, shutil, sys
repo, phone = sys.argv[1], sys.argv[2]
src = os.path.join(repo, "Cahier_des_charges")
for root, dirs, names in os.walk(src):
    rel = os.path.relpath(root, src)
    if rel.split(os.sep)[0] == "Keys":
        dirs[:] = []
        continue
    for n in names:
        s = os.path.join(root, n)
        d = os.path.join(phone, rel, n) if rel != "." else os.path.join(phone, n)
        os.makedirs(os.path.dirname(d), exist_ok=True)
        shutil.copy2(s, d)
os.makedirs(os.path.join(phone, "Keys"), exist_ok=True)
shutil.copy2(os.path.join(src, "Keys", "README.md"),
             os.path.join(phone, "Keys", "README.md"))
shutil.copy2(os.path.join(repo, "JOURNAL_DE_BORD.md"),
             os.path.join(phone, "JOURNAL_DE_BORD.md"))
print("telephone a jour :", phone)
PY
rm -f "$PHONE/Journal de bord LayaOmni à jour.md" "$PHONE/Journal_de_bord_LayaOmni_à_jour.md"

echo "=== 3/5 Telephone -> Dropbox (sans Keys, sans copies allegees) ==="
rclone copy "$PHONE" "$DROPBOX" \
  --exclude "Keys/**" \
  --exclude "*copie_allegee*" \
  --exclude "memoire/Sources/Cognitive_Neuroscience.pdf" \
  --exclude "memoire/Sources/Cognitive_Neuroscience_v6.pdf" \
  --transfers 1 --checkers 4 --progress --timeout 5m --contimeout 1m --retries 5 --low-level-retries 10 --dropbox-chunk-size 16M
rclone copyto "$REPO/JOURNAL_DE_BORD.md" "dropbox:JOURNAL_DE_BORD.md"
rclone copyto "$REPO/Cahier_des_charges/Keys/README.md" "dropbox:Cahier_des_charges/Keys/README.md"

echo "=== 4/5 Instantane du code GitHub vers Dropbox ==="
SNAP="$HOME/LayaOmni-main-$STAMP.zip"
cd "$REPO" && git archive --format=zip -o "$SNAP" HEAD
rclone copyto "$SNAP" "dropbox:LayaOmni-main-dernier.zip"
rm -f "$SNAP"

echo "=== 5/5 Verification des empreintes Markdown ==="
cd "$PHONE" && sha256sum JOURNAL_DE_BORD.md memoire/*.md Navigation/*.md Keys/README.md 2>/dev/null || true
rclone hashsum SHA-256 --download "$DROPBOX" --include "*.md" | sort -k2

echo "TERMINE : GitHub main -> telephone -> Dropbox, cles restees sur le telephone."
