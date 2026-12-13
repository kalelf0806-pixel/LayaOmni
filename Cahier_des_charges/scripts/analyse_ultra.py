#!/usr/bin/env python3
"""Analyse ultra complete des fichiers sources (lecture seule).

Ne modifie, ne deplace, ne supprime rien. Retourne absolument tout ce
qui peut expliquer le poids, la structure et la lisibilite par Laya :
structure PDF/EPUB, boites, rotations, polices, images (encodage,
DPI affiche, polarite), texte (caracteres, espaces, mots, lignes,
estimation tokens), sommaire, liens, annotations, metadonnees, XMP,
objets et flux par type, contenu hors cadre, pages vides.

Sorties dans Download/LayaOmni_dev/analyse_ultra/ :
  analyse_ultra.json  (tout, structure)
  analyse_ultra.csv   (une ligne par fichier, chiffres cles)
  analyse_ultra.txt   (resume lisible)
"""
import argparse, csv, hashlib, json, re, shutil, subprocess, sys
import unicodedata, zipfile
from collections import Counter
from pathlib import Path
from xml.etree import ElementTree as ET

try:
    import pymupdf
except ImportError:
    import fitz as pymupdf

BASE = Path("/storage/emulated/0/Download/IA_Pirate/data/Livres")
SORTIE = Path("/storage/emulated/0/Download/LayaOmni_dev/analyse_ultra")
LOT9 = [
    "A_trier/Programmation_Android.pdf",
    "Techniques/Eau/Lanalyse_de_leau_by_Jean_Rodier,_Bernard_Legube,_Nicole_Merlet,_Collectif.pdf",
    "Techniques/Décroissance/Maison_rustique/MAISON_RUSTIQUE_DU_XIX_SIÈCLE_-_TOME_PREMIER.pdf",
    "A_trier/Le_visuel_définitions.pdf",
    "A_trier/Lindispensable_guide_des_champignons.epub",
    "A_trier/Revivre_à_la_campagne.pdf",
    "A_trier/Manuel_Complet_Du_Bricolage.pdf",
    "CERVEAU_MEDICINAL/maladies_psychologiques.pdf",
    "CERVEAU_MEDICINAL/l_authenticité_de_la_médecine_prophétique.pdf",
]

def stats_texte(t):
    mots = re.findall(r"\S+", t)
    return {
        "caracteres_total": len(t),
        "octets_utf8": len(t.encode("utf-8", "ignore")),
        "espaces": t.count(" "),
        "espaces_insecables": t.count("\u00a0"),
        "tabulations": t.count("\t"),
        "sauts_ligne": t.count("\n"),
        "lignes_non_vides": sum(1 for l in t.splitlines() if l.strip()),
        "paragraphes_estimes": len([p for p in re.split(r"\n\s*\n", t) if p.strip()]),
        "mots": len(mots),
        "mots_uniques": len(set(m.lower() for m in mots)),
        "longueur_mot_moyenne": round(sum(len(m) for m in mots) / len(mots), 2) if mots else 0,
        "chiffres": sum(c.isdigit() for c in t),
        "majuscules": sum(c.isupper() for c in t),
        "accentues": sum(1 for c in t if ord(c) > 127),
        "ponctuations": sum(1 for c in t if unicodedata.category(c).startswith("P")),
        "ligatures": sum(t.count(x) for x in "œæﬁﬂﬀﬃﬄ"),
        "coupures_trait_union_ligne": len(re.findall(r"-\n", t)),
        "tokens_estimes_chars_div4": round(len(t) / 4),
        "tokens_estimes_mots_x1_3": round(len(mots) * 1.3),
        "part_espaces_pourcent": round(100 * t.count(" ") / len(t), 2) if t else 0,
    }

def analyser_pdf(chemin):
    r = {"format": "PDF"}
    brut = chemin.read_bytes()[:2048]
    r["version_pdf"] = brut[5:8].decode("latin1", "ignore")
    r["linearise"] = b"/Linearized" in brut
    try:
        doc = pymupdf.open(chemin)
    except Exception as e:
        r["erreur_ouverture"] = f"{type(e).__name__}: {e}"
        qpdf = shutil.which("qpdf")
        if qpdf:
            p = subprocess.run([qpdf, "--check", str(chemin)],
                               capture_output=True, text=True)
            r["qpdf_check"] = (p.stdout + p.stderr)[:3000]
        return r
    r["pages"] = len(doc)
    r["chiffre"] = doc.is_encrypted
    r["permissions"] = doc.permissions
    r["metadonnees"] = doc.metadata
    try:
        r["xmp_present"] = doc.xref_xml_metadata() > 0
    except Exception:
        r["xmp_present"] = False
    r["sommaire_entrees"] = len(doc.get_toc())
    r["sommaire_niveaux"] = dict(Counter(n for n, _, _ in doc.get_toc()))
    try:
        r["fichiers_embarques"] = doc.embfile_count()
    except Exception:
        r["fichiers_embarques"] = "?"
    r["couches_ocg"] = len(doc.layer_ui_configs()) if hasattr(doc, "layer_ui_configs") else "?"
    # Catalogue / racine
    try:
        racine = doc.pdf_catalog()
        r["catalogue"] = doc.xref_object(racine)[:2000]
    except Exception as e:
        r["catalogue_erreur"] = str(e)
    # Objets et flux par filtre/type
    filtres, types, flux_total, objets = Counter(), Counter(), 0, 0
    for xref in range(1, doc.xref_length()):
        try:
            objets += 1
            obj = doc.xref_object(xref, compressed=False)
            m = re.search(r"/Type\s*/(\w+)", obj)
            if m: types[m.group(1)] += 1
            if doc.xref_is_stream(xref):
                raw = doc.xref_stream_raw(xref) or b""
                flux_total += len(raw)
                for f in re.findall(r"/(\w+Decode)\b", obj):
                    filtres[f] += len(raw)
        except Exception:
            pass
    r["objets_xref"] = objets
    r["flux_total_octets"] = flux_total
    r["flux_par_filtre_octets"] = dict(filtres)
    r["objets_par_type"] = dict(types.most_common(20))
    # Pages, boites, texte, liens, annotations
    boites, rotations, tailles = Counter(), Counter(), Counter()
    texte_tout, liens, annots, widgets = [], 0, 0, 0
    pages_vides, pages_sans_texte, hors_cadre_blocs = 0, 0, 0
    polices = {}
    dessins = 0
    for page in doc:
        boites[f"media={tuple(round(v) for v in page.mediabox)} crop={tuple(round(v) for v in page.cropbox)}"] += 1
        rotations[page.rotation] += 1
        tailles[f"{round(page.rect.width)}x{round(page.rect.height)}"] += 1
        t = page.get_text()
        texte_tout.append(t)
        if not t.strip(): pages_sans_texte += 1
        if not t.strip() and not page.get_images() and not page.get_drawings():
            pages_vides += 1
        liens += len(page.get_links())
        annots += len(list(page.annots() or []))
        widgets += len(list(page.widgets() or []))
        dessins += len(page.get_drawings())
        for b in page.get_text("blocks"):
            rect = pymupdf.Rect(b[:4])
            if not page.cropbox.contains(rect):
                hors_cadre_blocs += 1
        for f in page.get_fonts(full=True):
            polices[f[3]] = {"type": f[1], "encodage": f[2],
                             "embarquee": bool(f[1] and f[0] > 0)}
    r["boites_distinctes"] = dict(boites.most_common(10))
    r["rotations"] = dict(rotations)
    r["tailles_pages"] = dict(tailles.most_common(10))
    r["pages_vides"] = pages_vides
    r["pages_sans_texte"] = pages_sans_texte
    r["blocs_texte_hors_cadre"] = hors_cadre_blocs
    r["liens"] = liens; r["annotations"] = annots; r["widgets_formulaire"] = widgets
    r["dessins_vectoriels"] = dessins
    r["polices"] = polices
    r["texte"] = stats_texte("\n".join(texte_tout))
    # Images
    vues, encodages, couleurs, dpis = {}, Counter(), Counter(), []
    occurrences = 0
    for page in doc:
        for img in page.get_images(full=True):
            occurrences += 1
            xref = img[0]
            if xref in vues: continue
            try:
                info = doc.extract_image(xref)
                raw = doc.xref_stream_raw(xref) or b""
                vues[xref] = {
                    "largeur": info.get("width"), "hauteur": info.get("height"),
                    "bpc": info.get("bpc"), "colorspace": info.get("cs-name"),
                    "ext": info.get("ext"), "flux_octets": len(raw),
                    "smask": img[1], "sha256_flux": hashlib.sha256(raw).hexdigest()[:16],
                }
                encodages[info.get("ext")] += len(raw)
                couleurs[info.get("cs-name")] += 1
            except Exception as e:
                vues[xref] = {"erreur": str(e)}
        for info in page.get_image_info(xrefs=True):
            bbox = info.get("bbox"); w = info.get("width"); h = info.get("height")
            if bbox and w and bbox[2] > bbox[0]:
                dpis.append(round(w / ((bbox[2] - bbox[0]) / 72)))
    r["images_uniques"] = len(vues)
    r["images_occurrences"] = occurrences
    r["images_flux_par_format_octets"] = dict(encodages)
    r["images_couleurs"] = dict(couleurs)
    if dpis:
        s = sorted(dpis)
        r["dpi_affiche"] = {"min": s[0], "median": s[len(s)//2], "max": s[-1],
                            "plus_300": sum(1 for d in s if d > 300),
                            "moins_150": sum(1 for d in s if d < 150)}
    r["images_detail_top20"] = sorted(
        vues.values(), key=lambda x: -x.get("flux_octets", 0))[:20]
    doc.close()
    return r

def analyser_epub(chemin):
    r = {"format": "EPUB"}
    with zipfile.ZipFile(chemin) as z:
        infos = z.infolist()
        r["entrees_zip"] = len(infos)
        r["compression"] = dict(Counter(i.compress_type for i in infos))
        r["taille_decompressee"] = sum(i.file_size for i in infos)
        exts = Counter(Path(i.filename).suffix.lower() for i in infos)
        r["extensions"] = dict(exts.most_common(20))
        r["plus_gros_fichiers"] = [
            {"nom": i.filename, "octets": i.file_size,
             "compresse": i.compress_size}
            for i in sorted(infos, key=lambda x: -x.file_size)[:20]]
        texte = []
        for i in infos:
            if i.filename.lower().endswith((".xhtml", ".html", ".htm")):
                brut = z.read(i.filename).decode("utf-8", "ignore")
                texte.append(re.sub(r"<[^>]+>", " ", brut))
        r["texte"] = stats_texte("\n".join(texte))
        opf = [i.filename for i in infos if i.filename.endswith(".opf")]
        r["opf"] = opf
        if opf:
            racine = ET.fromstring(z.read(opf[0]))
            r["metadonnees_opf"] = {
                e.tag.split("}")[-1]: (e.text or "")[:200]
                for e in racine.iter() if e.text and e.text.strip()}
    return r

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=str(BASE))
    ap.add_argument("--sortie", default=str(SORTIE))
    ap.add_argument("--un-fichier", action="store_true",
                    help="mode enfant : un seul fichier, JSON sur stdout")
    ap.add_argument("fichiers", nargs="*")
    args = ap.parse_args()
    base, sortie = Path(args.base), Path(args.sortie)
    sortie.mkdir(parents=True, exist_ok=True)
    cibles = args.fichiers or LOT9
    if args.un_fichier:
        rel = cibles[0]
        chemin = Path(rel) if Path(rel).is_absolute() else base / rel
        entree = {"chemin": rel, "existe": chemin.exists()}
        if chemin.exists():
            entree["taille_octets"] = chemin.stat().st_size
            entree["taille_mio"] = round(chemin.stat().st_size / 1048576, 2)
            try:
                entree.update(analyser_epub(chemin)
                              if chemin.suffix.lower() == ".epub"
                              else analyser_pdf(chemin))
            except Exception as e:
                entree["erreur"] = f"{type(e).__name__}: {e}"
        print("JSON_RESULTAT:" + json.dumps(entree, ensure_ascii=False))
        return
    # Isolation : un fichier qui plante ou bloque MuPDF ne tue pas les
    # autres. Chaque analyse tourne en sous-processus avec delai max.
    resultats = []
    for rel in cibles:
        print(f"Analyse : {rel}", flush=True)
        try:
            p = subprocess.run(
                [sys.executable, __file__, "--base", str(base),
                 "--sortie", str(sortie), "--un-fichier", rel],
                capture_output=True, text=True, timeout=240)
            ligne = [l for l in p.stdout.splitlines()
                     if l.startswith("JSON_RESULTAT:")]
            if ligne:
                entree = json.loads(ligne[-1][len("JSON_RESULTAT:"):])
                avert = [l for l in (p.stdout + p.stderr).splitlines()
                         if "MuPDF error" in l]
                if avert:
                    entree["avertissements_mupdf"] = avert[:20]
            else:
                entree = {"chemin": rel, "erreur":
                          f"sous-processus code {p.returncode}: "
                          f"{(p.stderr or p.stdout)[-500:]}"}
        except subprocess.TimeoutExpired:
            entree = {"chemin": rel,
                      "erreur": "delai 240 s depasse, fichier bloque"}
        resultats.append(entree)
        print(f"  -> {entree.get('pages', '?')} pages, "
              f"erreur={entree.get('erreur') or entree.get('erreur_ouverture', 'aucune')}",
              flush=True)
    (sortie / "analyse_ultra.json").write_text(
        json.dumps(resultats, ensure_ascii=False, indent=1), encoding="utf-8")
    with open(sortie / "analyse_ultra.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["chemin", "mio", "pages", "mots", "caracteres", "espaces",
                    "tokens_estimes", "images_uniques", "pages_vides",
                    "pages_sans_texte", "sommaire", "liens", "erreur"])
        for e in resultats:
            t = e.get("texte", {})
            w.writerow([e["chemin"], e.get("taille_mio"), e.get("pages"),
                        t.get("mots"), t.get("caracteres_total"), t.get("espaces"),
                        t.get("tokens_estimes_chars_div4"), e.get("images_uniques"),
                        e.get("pages_vides"), e.get("pages_sans_texte"),
                        e.get("sommaire_entrees"), e.get("liens"),
                        e.get("erreur") or e.get("erreur_ouverture", "")])
    lignes = []
    for e in resultats:
        t = e.get("texte", {})
        lignes.append(f"== {e['chemin']} ({e.get('taille_mio')} Mio)")
        lignes.append(f"   pages={e.get('pages')} mots={t.get('mots')} "
                      f"caracteres={t.get('caracteres_total')} espaces={t.get('espaces')} "
                      f"tokens~{t.get('tokens_estimes_chars_div4')}")
        lignes.append(f"   images={e.get('images_uniques')} vides={e.get('pages_vides')} "
                      f"sans_texte={e.get('pages_sans_texte')} sommaire={e.get('sommaire_entrees')} "
                      f"liens={e.get('liens')} hors_cadre={e.get('blocs_texte_hors_cadre')}")
        if e.get("erreur") or e.get("erreur_ouverture"):
            lignes.append(f"   ERREUR: {e.get('erreur') or e.get('erreur_ouverture')}")
    (sortie / "analyse_ultra.txt").write_text("\n".join(lignes), encoding="utf-8")
    print("\n".join(lignes))
    print(f"\nRapports dans : {sortie}")

if __name__ == "__main__":
    main()
