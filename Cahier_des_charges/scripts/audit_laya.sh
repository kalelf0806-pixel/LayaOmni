#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

REPO_DIR="$HOME/LayaOmni"
STATE_FILE="$HOME/.laya_last_audited_commit"
OUT_DIR="/storage/emulated/0/Download/Partage"
TARGET_BRANCH="origin/main"
BASE_MAIN="784741437f91d5aa5080086d164f12e0427bb39c"

PROTO="https"
API_HOST='api.''github.com'
REPO_PATH="repos/kalelf0806-pixel/LayaOmni/actions/runs"
API_URL="${PROTO}://${API_HOST}/${REPO_PATH}"

mkdir -p "$OUT_DIR"
cd "$REPO_DIR"

echo "1/3 Synchronisation Git..."
git fetch --all --prune --quiet

NEW_HEAD=$(git rev-parse "$TARGET_BRANCH")
MAIN_HEAD=$(git rev-parse "origin/main")
OLD_HEAD=$(cat "$STATE_FILE" 2>/dev/null || echo "09452661ba8ef57c98c5e3caae14ee517bf62a4c")

rm -f "$OUT_DIR"/diff_laya_*.txt "$OUT_DIR"/ci_*_erreurs_*.txt
TIMESTAMP=$(date +"%Y%m%d_%H%M%S")
OUT_FILE="$OUT_DIR/diff_laya_${TIMESTAMP}.txt"

GH_TOKEN=$(printf "protocol=https\nhost=github.com\n\n" | git credential fill 2>/dev/null | grep '^password=' | cut -d= -f2 || true)

echo "2/3 Verification statut CI GitHub..."
CI_STATUS="INCONNU (pas de token)"
CI_LOG_NOTE=""

if [ -n "$GH_TOKEN" ]; then
    for _ in $(seq 1 15); do
        RUN_JSON=$(curl -sS -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" "${API_URL}?branch=main&per_page=1" || true)
        STATUS=$(echo "$RUN_JSON" | grep -m1 '"status":' | cut -d'"' -f4 || true)
        [ "$STATUS" = "completed" ] && break
        [ -z "$STATUS" ] && break
        echo "   CI en cours ($STATUS), attente 10s..."
        sleep 10
    done
    RUN_ID=$(echo "$RUN_JSON" | grep -m1 '"id":' | grep -oE '[0-9]+' || true)
    RUN_NUM=$(echo "$RUN_JSON" | grep -m1 '"run_number":' | grep -oE '[0-9]+' || true)
    STATUS=$(echo "$RUN_JSON" | grep -m1 '"status":' | cut -d'"' -f4 || true)
    CONCLUSION=$(echo "$RUN_JSON" | grep -m1 '"conclusion":' | cut -d'"' -f4 || true)

    CI_STATUS="Run #${RUN_NUM:-?} (ID: ${RUN_ID:-?}) | Status: ${STATUS:-?} | Resultat: ${CONCLUSION:-en_cours}"

    if [ "$CONCLUSION" = "failure" ] && [ -n "$RUN_ID" ]; then
        LOG_ZIP="$OUT_DIR/ci_${RUN_NUM}_logs_${TIMESTAMP}.zip"
        curl -sS -L -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
            "${API_URL}/${RUN_ID}/logs" -o "$LOG_ZIP" || true

        if [ -s "$LOG_ZIP" ]; then
            ERROR_EXTRACT="$OUT_DIR/ci_${RUN_NUM}_erreurs_${TIMESTAMP}.txt"
            unzip -p "$LOG_ZIP" "*cognition-core*.txt" 2>/dev/null | grep -E "FAILED|AssertionFailedError|Exception|e: file://|tests completed|BUILD FAILED" -A 3 -B 1 > "$ERROR_EXTRACT" || true
            rm -f "$LOG_ZIP"
            CI_LOG_NOTE="ERREURS CI EXTRAITES DANS : $ERROR_EXTRACT"
        fi
    fi
fi

echo "3/3 Generation du diff exact..."
{
    echo "================================================================="
    echo "AUDIT DIFFERENTIEL LAYAOMNI - $(date)"
    echo "================================================================="
    echo ""
    echo "--- 1. STATUT CI GITHUB ---"
    echo "$CI_STATUS"
    [ -n "$CI_LOG_NOTE" ] && echo "$CI_LOG_NOTE"
    echo ""
    echo "--- 2. ETAT DES BRANCHES ---"
    git branch -a -v
    echo ""
    if [ "$MAIN_HEAD" = "$BASE_MAIN" ]; then
        echo "[OK] origin/main est STRICTEMENT INCHANGE ($MAIN_HEAD)"
    else
        echo "[ALERTE] origin/main A ETE MODIFIE ($MAIN_HEAD != $BASE_MAIN) !"
    fi
    echo ""
    echo "--- 3. PLAGE AUDITEE ---"
    echo "Ancien commit audite : $OLD_HEAD"
    echo "Nouveau commit HEAD  : $NEW_HEAD"
    echo ""
    if [ "$OLD_HEAD" = "$NEW_HEAD" ]; then
        echo "Aucune modification detectee depuis le dernier audit."
    else
        echo "--- 4. LISTE DES FICHIERS TOUCHES ---"
        git diff --stat "$OLD_HEAD..$NEW_HEAD"
        echo ""
        echo "--- 5. DIFF EXACT (INCLUANT ESPACES ET CARACTERES) ---"
        git diff --full-index "$OLD_HEAD..$NEW_HEAD"
    fi
} > "$OUT_FILE"

echo "$NEW_HEAD" > "$STATE_FILE"
echo ""
echo "=== RESUME ==="
echo "CI     : $CI_STATUS"
[ -n "$CI_LOG_NOTE" ] && echo "ALERTE : $CI_LOG_NOTE"
echo "DIFF   : $OUT_FILE"
ls -lh "$OUT_DIR"/*_${TIMESTAMP}.txt
