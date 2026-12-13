#!/data/data/com.termux/files/usr/bin/sh
set -e

REPO="/data/data/com.termux/files/home/LayaOmni"
TMP="/data/data/com.termux/files/home/laya_merge"
CPDIR="/data/data/com.termux/files/home/.kotlin_cp"
CP="/system/framework/framework.jar:$CPDIR/coroutines.jar:$CPDIR/serialization-json.jar:$CPDIR/serialization-core.jar:$CPDIR/okhttp.jar:$CPDIR/okio.jar"
ZIP=$(ls -t /storage/emulated/0/Download/*.zip 2>/dev/null | head -n 1)

[ -z "$ZIP" ] && echo "Aucun fichier .zip trouvé dans Download" && exit 1
echo "1. Archive détectée : $(basename "$ZIP")"

rm -rf "$TMP" && mkdir -p "$TMP"
unzip -q "$ZIP" -d "$TMP"
SRC=$(find "$TMP" -maxdepth 2 -name "app" -type d | head -n 1 | xargs dirname)
[ -z "$SRC" ] && echo "Dossier app introuvable dans l'archive" && exit 1

cd "$REPO"
rm -rf app/src/main/java app/src/main/assets app/src/main/res
cp -r "$SRC/app/src/main/java" "$SRC/app/src/main/assets" "$SRC/app/src/main/res" app/src/main/
[ -f "$SRC/README.md" ] && cp "$SRC/README.md" .
rm -rf "$TMP"

echo "2. Vérification rapide kotlinc (types + imports + syntaxe)..."
ERR=$(kotlinc -nowarn -cp "$CP" -d /data/data/com.termux/files/home/kcheck $(find app/src/main/java -name "*.kt") 2>&1 | grep -E "Expecting|Syntax|condition type mismatch|redeclaration|conflicting|Unsupported escape|Argument type mismatch|Type mismatch|None of the following|Cannot infer|Unresolved reference '(contentOrNull|LayaLogger|jsonPrimitive|jsonObject|jsonArray|booleanOrNull|intOrNull|floatOrNull|doubleOrNull|withContext|launch|async)'" || true)
rm -rf /data/data/com.termux/files/home/kcheck

if [ -n "$ERR" ]; then
  echo "ERREUR DÉTECTÉE PAR KOTLINC (push annulé) :"
  echo "$ERR"
  exit 1
fi

echo "3. Vérification OK (0 erreur) -> Push GitHub..."
git --no-pager status -s
if [ -n "$(git status --porcelain)" ]; then
  git add -A
  git commit -m "chore(deploy): auto-sync from $(basename "$ZIP")"
  git push
  echo "Push terminé avec succès."
else
  echo "Aucun changement détecté."
fi
