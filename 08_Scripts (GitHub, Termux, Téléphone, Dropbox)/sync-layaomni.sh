#!/data/data/com.termux/files/usr/bin/bash
# LayaOmni sync master — bootstrap v1
# This version is intentionally READ-ONLY. It audits locations and writes a report
# outside the repository. It does not sync, move, rename, delete, overwrite,
# fetch, reset, stage, commit, or read secret/database contents.
set -Eeuo pipefail
umask 077

REPO="${LAYA_REPO:-$HOME/LayaOmni}"
PHONE_ROOT="${LAYA_PHONE_ROOT:-/storage/emulated/0/Download/Sauvegarde_pour_Laya}"
BOOKS_ROOT="${LAYA_BOOKS_ROOT:-/storage/emulated/0/Download/Livres}"
DROPBOX_PROJECT="${LAYA_DROPBOX_PROJECT:-dropbox:LayaOmni}"
DROPBOX_BUFFER="${LAYA_DROPBOX_BUFFER:-dropbox:LayaOmni_Tampon_Termux}"
STAMP="$(date +%Y%m%d_%H%M%S)"
REPORT="${LAYA_AUDIT_REPORT:-$HOME/LayaOmni_sync_audit_${STAMP}.txt}"

usage() {
  cat <<'EOF'
Usage:
  bash sync-layaomni.sh --audit
  bash sync-layaomni.sh --help

This bootstrap version performs read-only inventory only.
No synchronization or file mutation is implemented yet.
EOF
}

case "${1:---audit}" in
  --help|-h) usage; exit 0 ;;
  --audit) ;;
  *)
    printf 'Refus : cette version est en lecture seule. Option inconnue : %s\n' "$1" >&2
    usage >&2
    exit 2
    ;;
esac

for cmd in python3 git; do
  command -v "$cmd" >/dev/null 2>&1 || {
    printf 'Commande requise absente : %s\n' "$cmd" >&2
    exit 1
  }
done

{
  printf 'LAYAOMNI — RAPPORT D’AUDIT DE SYNCHRONISATION\n'
  printf 'Date : %s\n' "$(date -Iseconds)"
  printf 'Mode : LECTURE SEULE\n\n'

  printf '=== GIT / TERMUX ===\n'
  if [ -d "$REPO/.git" ]; then
    printf 'Depot : %s\n' "$REPO"
    printf 'Branche : '
    git -C "$REPO" branch --show-current
    printf 'Commit : '
    git -C "$REPO" rev-parse HEAD
    printf 'Etat local (aucune modification effectuee) :\n'
    git -C "$REPO" status --short
  else
    printf 'Depot introuvable : %s\n' "$REPO"
  fi

  printf '\n=== INVENTAIRE METADONNEES ===\n'
  python3 - "$REPO" "$PHONE_ROOT" "$BOOKS_ROOT" <<'PY'
import os, sys
roots = [
    ("TERMUX_REPO", sys.argv[1]),
    ("TELEPHONE_SAUVEGARDE", sys.argv[2]),
    ("BIBLIOTHEQUE_ORIGINALE", sys.argv[3]),
]
SKIP_DIRS = {".git", ".gradle", "build", ".idea", "Keys", "keys", "Secrets", "secrets"}
for label, root in roots:
    print(f"[{label}] {root}")
    if not os.path.isdir(root):
        print("  ABSENT")
        continue
    files = 0
    dirs = 0
    total = 0
    unreadable = 0
    for current, dirnames, filenames in os.walk(root, topdown=True, followlinks=False):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        dirs += len(dirnames)
        for name in filenames:
            path = os.path.join(current, name)
            try:
                st = os.stat(path, follow_symlinks=False)
                if not os.path.isfile(path):
                    continue
                files += 1
                total += st.st_size
            except OSError:
                unreadable += 1
    print(f"  dossiers_visibles={dirs} fichiers={files} octets={total} erreurs_metadata={unreadable}")
    print("  Contenu des dossiers Keys/Secrets exclu ; aucun contenu de fichier n'est lu.")
PY

  printf '\n=== DROPBOX (LISTE DISTANTE EN LECTURE SEULE) ===\n'
  if command -v rclone >/dev/null 2>&1; then
    for remote in "$DROPBOX_PROJECT" "$DROPBOX_BUFFER"; do
      printf '[%s]\n' "$remote"
      if rclone lsf "$remote" --max-depth 1 2>&1; then
        :
      else
        printf '  Liste indisponible ou chemin absent. Aucune creation effectuee.\n'
      fi
    done
  else
    printf 'rclone absent : inventaire Dropbox non effectue.\n'
  fi

  printf '\n=== GARANTIES ===\n'
  printf '%s\n'     '- Aucun fichier cree, modifie, deplace, renomme ou supprime.'     '- Aucun transfert vers ou depuis Dropbox.'     '- Aucun contenu de Keys/Secrets ou des bases SQLite n est lu.'     '- Aucun git fetch, pull, reset, clean, add ou commit.'     '- Le tampon Dropbox est seulement liste, jamais synchronise.'     '- Les operations de synchronisation seront ajoutees apres validation des inventaires et de la politique.'
} | tee "$REPORT"

printf '\nRapport enregistre : %s\n' "$REPORT"
