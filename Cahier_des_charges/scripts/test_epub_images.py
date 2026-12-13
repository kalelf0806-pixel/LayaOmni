#!/usr/bin/env python3
"""Test variantes images EPUB : 6 plus grosses images, plusieurs reglages.
Lecture seule sur l'original, variantes dans LayaOmni_dev/test_epub/."""
import io, zipfile
from pathlib import Path
from PIL import Image
SOURCE = Path("/storage/emulated/0/Download/IA_Pirate/data/Livres/A_trier/Lindispensable_guide_des_champignons.epub")
SORTIE = Path("/storage/emulated/0/Download/LayaOmni_dev/test_epub")
VARIANTES = [(2400, 88), (2000, 88), (1800, 85), (1600, 85), (1400, 82)]
SORTIE.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(SOURCE) as z:
    images = sorted((i for i in z.infolist()
                     if i.filename.lower().endswith((".jpg", ".jpeg"))),
                    key=lambda i: -i.file_size)[:6]
    for item in images:
        donnees = z.read(item.filename)
        im = Image.open(io.BytesIO(donnees)); im.load()
        nom = Path(item.filename).stem
        print(f"{nom} {im.size[0]}x{im.size[1]} {len(donnees)//1024} Kio")
        (SORTIE / f"{nom}_original.jpg").write_bytes(donnees)
        for cote, qualite in VARIANTES:
            copie = im.copy()
            copie.thumbnail((cote, cote), Image.LANCZOS)
            buf = io.BytesIO()
            copie.convert("RGB").save(buf, "JPEG", quality=qualite, optimize=True)
            (SORTIE / f"{nom}_{cote}px_q{qualite}.jpg").write_bytes(buf.getvalue())
            print(f"   {cote}px q{qualite} : {len(buf.getvalue())//1024} Kio "
                  f"({100*(1-len(buf.getvalue())/len(donnees)):.0f} % de gain)")
print(f"Variantes dans : {SORTIE}")
