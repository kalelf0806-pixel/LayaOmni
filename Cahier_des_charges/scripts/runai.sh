#!/data/data/com.termux/files/usr/bin/sh
set -e

REPO="/data/data/com.termux/files/home/LayaOmni"
CPDIR="/data/data/com.termux/files/home/.kotlin_cp"
CP="/system/framework/framework.jar:$CPDIR/coroutines.jar:$CPDIR/serialization-json.jar:$CPDIR/serialization-core.jar:$CPDIR/okhttp.jar:$CPDIR/okio.jar"
F=$(ls -t /storage/emulated/0/Download/ai_studio_code*.sh 2>/dev/null | head -n 1)

if [ -n "$F" ]; then
  echo "1. Exécution du patch : $(basename "$F")"
  cd "$REPO"
  bash "$F"
  rm -f /storage/emulated/0/Download/ai_studio_code*.sh /data/data/com.termux/files/home/ai_studio_code*.sh
fi

cd "$REPO"
echo "2. Vérification rapide kotlinc (types + imports + syntaxe)..."
ERR=$(kotlinc -nowarn -cp "$CP" -d /data/data/com.termux/files/home/kcheck $(find app/src/main/java -name "*.kt") 2>&1 | grep -E "Expecting|Syntax|condition type mismatch|redeclaration|conflicting|Unsupported escape|Argument type mismatch|Type mismatch|None of the following|Cannot infer|Unresolved reference '(contentOrNull|LayaLogger|jsonPrimitive|jsonObject|jsonArray|booleanOrNull|intOrNull|floatOrNull|doubleOrNull|withContext|launch|async)'" || true)
rm -rf /data/data/com.termux/files/home/kcheck

if [ -n "$ERR" ]; then
  echo "ERREUR DÉTECTÉE PAR KOTLINC (push annulé) :"
  echo "$ERR"
  exit 1
fi

echo "3. Vérification OK (0 erreur) -> Git status & Push..."
git --no-pager status -s
if [ -n "$(git status --porcelain)" ]; then
  git add -A
  git commit -m "feat(layaomni): apply validated AI Studio patch"
  git push
  echo "Push terminé avec succès."
else
  echo "Aucun changement à pousser."
fi
