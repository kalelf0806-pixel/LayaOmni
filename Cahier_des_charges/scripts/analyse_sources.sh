#!/data/data/com.termux/files/usr/bin/bash
# analyse_sources.sh — inventaire qualite/poids de tous les livres sources
# Sortie visible dans Download/LayaOmni_dev/analyse_sources.txt
set -Eeuo pipefail
SRC="/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/memoire/Sources"
OUT="/storage/emulated/0/Download/LayaOmni_dev/analyse_sources.txt"
mkdir -p "$(dirname "$OUT")"
python3 - "$SRC" > "$OUT" <<'PY'
import os, subprocess, sys, re
src = sys.argv[1]
def run(cmd):
    return subprocess.run(cmd, capture_output=True, text=True).stdout
def parse_size(s):
    m = re.match(r"([\d.]+)([KMG]?B?)", s)
    if not m: return 0
    v = float(m.group(1)); u = m.group(2)
    return v * {"B":1,"":1,"K":1024,"KB":1024,"M":1024**2,"MB":1024**2,"G":1024**3,"GB":1024**3}.get(u,1)
for name in sorted(os.listdir(src)):
    path = os.path.join(src, name)
    if not os.path.isfile(path): continue
    size = os.path.getsize(path)
    print(f"=== {name} : {size} octets ({size/1048576:.1f} Mio) ===")
    if name.lower().endswith(".pdf"):
        info = run(["pdfinfo", path])
        pages = re.search(r"Pages:\s+(\d+)", info)
        print("pages :", pages.group(1) if pages else "?")
        words = run(["pdftotext", path, "-"]).split()
        print("mots :", len(words))
        listing = run(["pdfimages", "-list", path]).splitlines()[2:]
        imgs = []
        for line in listing:
            parts = line.split()
            if len(parts) < 15 or parts[2] not in ("image","smask"): continue
            try:
                w,h = int(parts[3]), int(parts[4]); enc = parts[8]
                xppi = int(parts[12]); isize = parse_size(parts[14])
            except Exception: continue
            imgs.append((w,h,enc,xppi,isize))
        total = sum(i[4] for i in imgs)
        lossless = sum(i[4] for i in imgs if i[2] != "jpeg")
        jpeg = sum(i[4] for i in imgs if i[2] == "jpeg")
        over200 = sum(i[4] for i in imgs if i[3] > 200)
        print(f"images : {len(imgs)}, poids total {total/1048576:.1f} Mio "
              f"(sans perte {lossless/1048576:.1f} Mio, jpeg {jpeg/1048576:.1f} Mio, "
              f">200ppi {over200/1048576:.1f} Mio)")
        heavy = sorted(imgs, key=lambda i: -i[4])[:3]
        for w,h,enc,xppi,isize in heavy:
            print(f"  lourde : {w}x{h} {enc} {xppi}ppi {isize/1048576:.2f} Mio")
    print()
PY
cat "$OUT"
echo "Rapport : $OUT"
