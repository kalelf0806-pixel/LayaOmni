#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail

SOURCE="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/LayaOmni_Architecture_Cognitive_v0.2.txt"
REPO="$HOME/LayaOmni"
BRANCH="main"
NAME="LayaOmni_Architecture_Cognitive_v0.2.md"
REL="Cahier_des_charges/memoire/$NAME"
LOCAL="$REPO/$REL"
DROPBOX="dropbox:Cahier_des_charges/memoire/$NAME"

echo "=== CONTROLE INITIAL ==="

for cmd in git python3 sha256sum rclone; do
    command -v "$cmd" >/dev/null || {
        echo "ERREUR : commande absente : $cmd"
        exit 1
    }
done

[ -f "$SOURCE" ] || {
    echo "ERREUR : fichier source absent : $SOURCE"
    exit 1
}

[ -d "$REPO/.git" ] || {
    echo "ERREUR : dépôt Git introuvable : $REPO"
    exit 1
}

CURRENT=$(git -C "$REPO" branch --show-current)
[ "$CURRENT" = "$BRANCH" ] || {
    echo "ERREUR : branche active inattendue : $CURRENT"
    exit 1
}

# Ancien fichier v0.2 déjà indexé sous un autre nom :
OLD='docs/architecture/Architecture_cognitive_de_référence_v0.2.txt'
STAGED=$(git -C "$REPO" diff --cached --name-only)

if [ -n "$STAGED" ]; then
    while IFS= read -r file; do
        [ "$file" = "$OLD" ] || {
            echo "ERREUR : autre modification déjà indexée : $file"
            echo "Aucune publication effectuée."
            exit 1
        }
    done <<< "$STAGED"

    git -C "$REPO" restore --staged -- "$OLD"
    echo "Ancien fichier désindexé, sans suppression."
fi

echo
echo "=== CREATION DU MARKDOWN CANONIQUE ==="

mkdir -p "$(dirname "$LOCAL")"

python3 - "$SOURCE" "$LOCAL" <<'PY'
import sys
from pathlib import Path
import shutil

source = Path(sys.argv[1])
target = Path(sys.argv[2])

# Copie binaire : aucun texte, accent, espace ou retour à la ligne modifié.
shutil.copyfile(source, target)

if source.read_bytes() != target.read_bytes():
    raise SystemExit("ERREUR : copie non identique")

print("Copie exacte vérifiée.")
print("Taille :", target.stat().st_size, "octets")
PY

HASH=$(sha256sum "$LOCAL" | cut -d ' ' -f 1)
echo "SHA256 canonique : $HASH"

echo
echo "=== PUBLICATION GITHUB ==="

git -C "$REPO" add -- "$REL"

git -C "$REPO" diff --cached --check

FILES=$(git -C "$REPO" diff --cached --name-only)
[ "$FILES" = "$REL" ] || {
    echo "ERREUR : le commit contiendrait d'autres fichiers :"
    echo "$FILES"
    exit 1
}

if ! git -C "$REPO" diff --cached --quiet; then
    git -C "$REPO" commit -m "docs: synchronise architecture cognitive v0.2"
fi

git -C "$REPO" push origin "$BRANCH"

REMOTE_HASH=$(
    git -C "$REPO" show "HEAD:$REL" | sha256sum | cut -d ' ' -f 1
)

[ "$REMOTE_HASH" = "$HASH" ] || {
    echo "ERREUR : empreinte Git différente."
    exit 1
}

echo "GitHub vérifié : $REMOTE_HASH"

echo
echo "=== PUBLICATION DROPBOX ==="

rclone copyto "$LOCAL" "$DROPBOX"

DROPBOX_HASH=$(
    rclone cat "$DROPBOX" | sha256sum | cut -d ' ' -f 1
)

[ "$DROPBOX_HASH" = "$HASH" ] || {
    echo "ERREUR : empreinte Dropbox différente."
    exit 1
}

echo "Dropbox vérifié : $DROPBOX_HASH"

echo
echo "=== RESULTAT FINAL ==="

echo "Téléphone : $HASH"
echo "GitHub    : $REMOTE_HASH"
echo "Dropbox   : $DROPBOX_HASH"

if [ "$HASH" = "$REMOTE_HASH" ] &&
   [ "$HASH" = "$DROPBOX_HASH" ]; then
    echo
    echo "SUCCES : les trois fichiers sont identiques."
else
    echo "ECHEC : synchronisation incomplète."
    exit 1
fi
