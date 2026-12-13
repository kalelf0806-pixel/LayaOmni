#!/usr/bin/env python3
"""
Degraissage V3 - echantillons, qualite d abord Bibliotheque de Laya (copies uniquement).

V2 rejetee visuellement par Kal : JPEG2000 taux 35 + 200 DPI degradent
graphiques fins, schemas et captures. V3 :
- plancher 300 DPI partout, jamais en dessous ;
- images sans perte d origine (Flate/PNG = schemas, graphiques, captures) :
  restent sans perte, redimensionnees seulement au-dessus de 300 DPI ;
- photos/scans deja en JPEG : JPEG qualite 88 ou JPEG2000 taux 15,
  le plus petit, seulement si gain reel ;
- CCITT -> JBIG2 generique sans perte, inchange ;
- mode par defaut : ECHANTILLONS, 6 pages par livre (les plus lourdes en
  images), a valider visuellement avant tout livre entier ;
- --complet pour traiter les livres entiers apres validation.
Corrections conservees de la V2 apres le lot test V1 :
- sauvegarde garbage=4 : la V1 (ez_save, garbage=3) conservait les anciens
  flux d'images remplaces, d'ou des copies plus lourdes que l'original ;
- poids brut des images corrige quand la longueur de flux est indirecte
  (Maladies psychologiques : 1/254 images traitees en V1) ;
- aiguillage par type : CCITT noir et blanc -> JBIG2 generique sans perte
  via jbig2enc si present (jamais de substitution de symboles) ;
  gris/couleur -> meilleur de JPEG qualite 80 et JPEG2000 taux 35 ;
  JBIG2/JPEG2000 existants intouches sauf poids monstrueux ;
- finition qpdf structurelle, on garde la plus petite copie verifiee ;
- titre "9e edition" corrige, garde zero page sur le livre casse.

Parametres valides par Kal le 2026-12-13 :
- images ramenees a 200 DPI maximum (selon leur taille affichee reelle) ;
- recompression JPEG qualite 80, seulement si le resultat est plus petit ;
- images noir et blanc (CCITT/JBIG2, 1 bit) et images avec transparence :
  jamais touchees (texte scanne net, masques preserves) ;
- pages vraiment vides retirees (aucun texte, image, dessin, lien,
  annotation) ; pages quasi vides conservees ;
- sommaire decale en consequence, texte selectionnable preserve ;
- nom de fichier selon la charte : 60 caracteres maximum, underscores,
  titre court + auteur, titre complet dans les metadonnees ;
- originaux IA_Pirate jamais modifies : tout part dans
  Download/LayaOmni_dev/Bibliotheque_test/ ;
- reprise : un livre deja traite et verifie n'est pas refait ;
- chaque copie est rouverte et verifiee (pages, mots, sommaire, taille)
  avant d'etre acceptee ; en cas d'echec, la copie est marquee en erreur
  dans le rapport, jamais presentee comme bonne.
"""
import argparse
from concurrent.futures import ProcessPoolExecutor, as_completed
import csv
import io
import os
import re
import shutil
import subprocess
import sys
import time
import unicodedata
import zipfile
from pathlib import Path

import pymupdf
from PIL import Image

# Silencer les avertissements MuPDF repetes (invalid key in dict, etc.) :
# ils sont comptes dans le rapport, pas deverses a l'ecran.
try:
    pymupdf.TOOLS.mupdf_display_errors(False)
except Exception:
    pass

SOURCE = Path("/storage/emulated/0/Download/IA_Pirate/data/Livres")
SORTIE = Path("/storage/emulated/0/Download/LayaOmni_dev/Bibliotheque_test_v3")
DPI_CIBLE = 300
QUALITE_JPEG = 88
LONGUEUR_NOM_MAX = 60
# Cote long maximum pour les images EPUB (pas de taille affichee fiable) :
# 1800 px ~ 200 DPI sur 9 pouces, largement lisible sur telephone/robot.
EPUB_COTE_MAX = 1400  # valide par Kal 2026-12-13, JPEG q80
ECHANTILLON = True  # --complet pour desactiver

# Lot test : representatif des cas reels mesures au diagnostic.
LOT_TEST = [
    "A_trier/Programmation_Android.pdf",                      # texte, images 417 DPI, 10 pages vides
    "Techniques/Eau/Lanalyse_de_leau_by_Jean_Rodier,_Bernard_Legube,_Nicole_Merlet,_Collectif.pdf",  # 1579 p, 44 vides
    "Techniques/Décroissance/Maison_rustique/MAISON_RUSTIQUE_DU_XIX_SIÈCLE_-_TOME_PREMIER.pdf",      # tome, 803 DPI
    "A_trier/Le_visuel_définitions.pdf",                      # dictionnaire visuel, 960 p, ~153 DPI
    "A_trier/Lindispensable_guide_des_champignons.epub",      # EPUB images 98,7 %
    "A_trier/Revivre_à_la_campagne.pdf",                      # scan sans texte, 150 DPI
    "A_trier/Manuel_Complet_Du_Bricolage.pdf",                # plus gros livre, 392 DPI
    "CERVEAU_MEDICINAL/maladies_psychologiques.pdf",          # scan, part images mal mesuree au diagnostic
    "CERVEAU_MEDICINAL/l_authenticité_de_la_médecine_prophétique.pdf",  # structure cassee : reparation qpdf
]

TITRES_POUBELLE = ("http://", "https://", "untitled", "sans titre",
                   "microsoft word", "document")
AUTEURS_POUBELLE = {"admin", "administrator", "unknown", "inconnu",
                    "camscanner", "pc", ""}


def mio(n):
    return n / 1024 / 1024


def sans_accents(texte):
    texte = unicodedata.normalize("NFKD", texte or "")
    return "".join(c for c in texte if not unicodedata.combining(c))


def titre_propre_depuis_nom(nom):
    stem = Path(nom).stem
    stem = re.sub(r"\(z-?lib[^)]*\)", " ", stem, flags=re.I)
    stem = re.sub(r"\[.*?\]", " ", stem)
    stem = re.sub(r"\bby\b.*$", " ", stem, flags=re.I)
    stem = stem.replace("_", " ").replace("-", " ")
    stem = re.sub(r"\s+", " ", stem).strip(" .,_")
    return stem


def titre_valide(titre):
    t = (titre or "").strip()
    if len(t) < 3:
        return ""
    if any(t.lower().startswith(p) for p in TITRES_POUBELLE):
        return ""
    if re.fullmatch(r"[\d\W_]+", t):
        return ""
    # Nettoyer les balises HTML frequentes dans les metadonnees.
    t = re.sub(r"<sup>(.*?)</sup>", r"\1", t, flags=re.I)
    t = re.sub(r"(\d)e(édition|edition)", r"\1e \2", t)
    t = re.sub(r"<[^>]+>", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def auteur_valide(auteur):
    a = re.sub(r"\s+", " ", (auteur or "")).strip()
    if a.lower() in AUTEURS_POUBELLE:
        return ""
    return a


def nom_charte(titre, auteur, extension, tome=""):
    """Titre_court__Auteur.ext, 60 caracteres max, coupe au mot entier."""
    base_titre = sans_accents(titre)
    base_titre = re.sub(r"[^A-Za-z0-9]+", "_", base_titre).strip("_")
    suffixe = ""
    if auteur:
        # Premier auteur, nom de famille = dernier mot.
        premier = re.split(r"[,;]|\bet\b", auteur)[0].strip()
        nom_famille = sans_accents(premier.split()[-1]) if premier.split() else ""
        nom_famille = re.sub(r"[^A-Za-z0-9]+", "", nom_famille)
        if nom_famille:
            suffixe = "__" + nom_famille
    if tome:
        suffixe += "__" + tome
    budget = LONGUEUR_NOM_MAX - len(extension) - len(suffixe)
    if len(base_titre) > budget:
        coupe = base_titre[:budget]
        if "_" in coupe:
            coupe = coupe.rsplit("_", 1)[0]
        base_titre = coupe.strip("_")
        # Eviter de finir sur un mot-outil ("..._cueilleur_de__Auteur").
        while "_" in base_titre and base_titre.rsplit("_", 1)[1].lower() in (
                "de", "du", "des", "la", "le", "les", "a", "au", "aux",
                "et", "en", "d", "l"):
            base_titre = base_titre.rsplit("_", 1)[0]
    return base_titre + suffixe + extension


def detecter_tome(chemin_relatif, titre):
    texte = sans_accents(chemin_relatif + " " + (titre or "")).lower()
    ordinaux = {"premier": 1, "second": 2, "deuxieme": 2, "troisieme": 3,
                "quatrieme": 4, "cinquieme": 5, "sixieme": 6,
                "septieme": 7, "huitieme": 8}
    m = re.search(r"tome[ _-]*(premier|second|deuxieme|troisieme|quatrieme|"
                  r"cinquieme|sixieme|septieme|huitieme|\d+)", texte)
    if m:
        v = m.group(1)
        n = ordinaux.get(v, None)
        if n is None:
            n = int(v)
        return f"Tome_{n:02d}"
    return ""


# ---------------------------------------------------------------- PDF

def pages_vraiment_vides(doc):
    vides = []
    for i, page in enumerate(doc):
        if page.get_text().strip():
            continue
        if page.get_images(full=True):
            continue
        if page.get_drawings():
            continue
        if page.get_links():
            continue
        if list(page.annots() or []) or list(page.widgets() or []):
            continue
        vides.append(i)
    return vides


def compter_mots(doc):
    total = 0
    for page in doc:
        total += len(page.get_text().split())
    return total


def tailles_affichees(doc):
    """xref image -> (largeur_pt, hauteur_pt) maximales affichees."""
    tailles = {}
    for page in doc:
        for info in page.get_image_info(xrefs=True):
            xref = info.get("xref", 0)
            if not xref:
                continue
            bbox = info["bbox"]
            w = abs(bbox[2] - bbox[0])
            h = abs(bbox[3] - bbox[1])
            ancien = tailles.get(xref, (0, 0))
            tailles[xref] = (max(ancien[0], w), max(ancien[1], h))
    return tailles


def filtre_image(doc, xref):
    try:
        _, valeur = doc.xref_get_key(xref, "Filter")
        return valeur or ""
    except Exception:
        return ""


def candidats_image(donnees, largeur_cible, hauteur_cible, ext_source=""):
    """Candidats JPEG q80 et JPEG2000 taux 35, plus petit d'abord."""
    try:
        im = Image.open(io.BytesIO(donnees))
        im.load()
    except Exception:
        return []
    if im.mode in ("1", "P"):
        return []
    if im.mode in ("RGBA", "LA") or (im.mode == "P" and "transparency" in im.info):
        return []
    if im.mode not in ("RGB", "L", "CMYK"):
        im = im.convert("RGB")
    if largeur_cible and (im.width > largeur_cible or im.height > hauteur_cible):
        im.thumbnail((max(1, largeur_cible), max(1, hauteur_cible)),
                     Image.LANCZOS)
    candidats = []
    if ext_source == "png":
        # Schema/graphique/capture : sans perte uniquement.
        buf = io.BytesIO()
        im.save(buf, "PNG", optimize=True)
        return [buf.getvalue()]
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=QUALITE_JPEG, optimize=True)
    candidats.append(buf.getvalue())
    if im.mode in ("RGB", "L"):
        try:
            buf = io.BytesIO()
            im.save(buf, "JPEG2000", quality_mode="rates",
                    quality_layers=[15])
            candidats.append(buf.getvalue())
        except Exception:
            pass  # Pillow sans OpenJPEG : JPEG seul
    return sorted(candidats, key=len)


def convertir_ccitt_jbig2(doc, xref, info, dossier_temp):
    """CCITT -> JBIG2 generique sans perte via jbig2enc. None si impossible."""
    jbig2 = shutil.which("jbig2") or shutil.which("jbig2enc")
    if not jbig2:
        return None
    entree = dossier_temp / f"_jb2_{xref}.png"
    try:
        # extract_image donne un PNG pour le CCITT ; sinon rendre le pixmap.
        if info.get("ext") == "png":
            entree.write_bytes(info["image"])
        else:
            pix = pymupdf.Pixmap(doc, xref)
            pix.save(entree)
        # Polarite : l'extraction CCITT peut sortir inverse (fond noir,
        # texte blanc). Une page est majoritairement blanche : si
        # l'image est majoritairement noire, on l'inverse avant JBIG2.
        try:
            from PIL import Image, ImageOps
            with Image.open(entree) as im:
                gris = im.convert("L")
                histo = gris.histogram()
                total = sum(histo)
                sombres = sum(histo[:128])
                if total and sombres > 0.55 * total:
                    ImageOps.invert(gris).save(entree)
        except Exception:
            pass
        r = subprocess.run([jbig2, "-p", str(entree)],
                           capture_output=True, timeout=300)
        if r.returncode != 0 or not r.stdout:
            return None
        return r.stdout
    except Exception:
        return None
    finally:
        entree.unlink(missing_ok=True)


def appliquer_jbig2(doc, xref, donnees_jb2, info):
    doc.update_stream(xref, donnees_jb2, new=0, compress=0)
    doc.xref_set_key(xref, "Filter", "/JBIG2Decode")
    doc.xref_set_key(xref, "DecodeParms", "null")
    doc.xref_set_key(xref, "BitsPerComponent", "1")
    doc.xref_set_key(xref, "ColorSpace", "/DeviceGray")
    # JBIG2 stocke noir=1, mais les lecteurs PDF inversent deja en
    # interne : Decode doit rester le defaut [0 1], sinon double
    # inversion selon le lecteur.
    doc.xref_set_key(xref, "Decode", "[0 1]")
    doc.xref_set_key(xref, "Width", str(info["width"]))
    doc.xref_set_key(xref, "Height", str(info["height"]))


def traiter_images_pdf(doc, dossier_temp):
    stats = {"images_vues": 0, "images_reduites": 0,
             "images_ignorees": 0, "octets_avant": 0, "octets_apres": 0,
             "jbig2": 0, "jpx": 0, "jpeg": 0, "png": 0}
    tailles = tailles_affichees(doc)
    page0 = doc[0] if len(doc) else None
    if page0 is None:
        return stats
    total = len(tailles)
    for rang, (xref, (w_pt, h_pt)) in enumerate(tailles.items(), 1):
        if rang % 100 == 0:
            print(f"   images {rang}/{total}...", flush=True)
        stats["images_vues"] += 1
        filtre = filtre_image(doc, xref)
        # Saut rapide : JBIG2/JPX deja optimaux, pas d'extraction.
        if "JBIG2Decode" in filtre or "JPXDecode" in filtre:
            try:
                brut0 = doc.xref_stream_raw(xref)
                if not brut0 or len(brut0) < 800 * 1024:
                    stats["images_ignorees"] += 1
                    continue
            except Exception:
                stats["images_ignorees"] += 1
                continue
        try:
            info = doc.extract_image(xref)
        except Exception:
            stats["images_ignorees"] += 1
            continue
        # Poids brut reel : flux brut si lisible, sinon taille extraite
        # (pour DCT/JPX l'extraction rend le flux d'origine).
        try:
            brut = doc.xref_stream_raw(xref)
            taille_brute = len(brut) if brut else 0
        except Exception:
            taille_brute = 0
        if info.get("ext") in ("jpeg", "jpx", "jp2"):
            taille_brute = max(taille_brute, len(info["image"]))
        if taille_brute < 30 * 1024:
            stats["images_ignorees"] += 1
            continue
        if info.get("smask"):
            stats["images_ignorees"] += 1
            continue
        if "Indexed" in str(info.get("cs-name", "")):
            stats["images_ignorees"] += 1
            continue
        # Noir et blanc CCITT : JBIG2 generique sans perte.
        if "CCITTFaxDecode" in filtre or info.get("bpc", 8) < 8:
            jb2 = convertir_ccitt_jbig2(doc, xref, info, dossier_temp)
            if jb2 and len(jb2) < 0.85 * taille_brute:
                try:
                    appliquer_jbig2(doc, xref, jb2, info)
                    stats["images_reduites"] += 1
                    stats["jbig2"] += 1
                    stats["octets_avant"] += taille_brute
                    stats["octets_apres"] += len(jb2)
                    continue
                except Exception:
                    pass
            stats["images_ignorees"] += 1
            continue
        # JBIG2 / JPEG2000 existants : intouches sauf monstrueux
        # (> 800 Kio pour une seule image affichee a plus de 300 DPI).
        dpi_affiche = (info["width"] / (w_pt / 72.0)) if w_pt else 0
        if ("JBIG2Decode" in filtre or "JPXDecode" in filtre) and \
                not (taille_brute > 800 * 1024 and dpi_affiche > 300):
            stats["images_ignorees"] += 1
            continue
        largeur_cible = int(w_pt / 72.0 * DPI_CIBLE) if w_pt else 0
        hauteur_cible = int(h_pt / 72.0 * DPI_CIBLE) if h_pt else 0
        largeur_cible = min(info["width"], int(largeur_cible * 1.05)) or info["width"]
        hauteur_cible = min(info["height"], int(hauteur_cible * 1.05)) or info["height"]
        nouveau = None
        for candidat in candidats_image(info["image"], largeur_cible,
                                       hauteur_cible, info.get("ext", "")):
            if len(candidat) < 0.90 * taille_brute:
                nouveau = candidat
                break
        if not nouveau:
            stats["images_ignorees"] += 1
            continue
        try:
            page0.replace_image(xref, stream=nouveau)
        except Exception:
            stats["images_ignorees"] += 1
            continue
        stats["images_reduites"] += 1
        # Classer sur la signature reelle : les captures Flate ressortent
        # en PNG sans perte, elles etaient comptees a tort comme JPX
        # (cas Programmation Android : "JPX 23" etaient 23 PNG).
        if nouveau[:2] == b"\xff\xd8":
            stats["jpeg"] += 1
        elif nouveau[:4] == b"\x89PNG":
            stats["png"] += 1
        else:
            stats["jpx"] += 1
        stats["octets_avant"] += taille_brute
        stats["octets_apres"] += len(nouveau)
    return stats


def decaler_sommaire(doc, pages_supprimees):
    if not pages_supprimees:
        return
    supprimees = sorted(pages_supprimees)
    nouveau = []
    for niveau, titre, page in doc.get_toc():
        # page est en base 1 ; compter les supprimees avant elle.
        avant = sum(1 for p in supprimees if p < page - 1)
        if (page - 1) in supprimees:
            # Entree pointant sur une page vide : la rattacher a la suivante.
            nouvelle_page = page - avant
        else:
            nouvelle_page = page - avant
        nouvelle_page = max(1, min(nouvelle_page, len(doc)))
        nouveau.append([niveau, titre, nouvelle_page])
    if nouveau:
        try:
            doc.set_toc(nouveau)
        except Exception:
            pass


def ouvrir_pdf(source, dossier_temp):
    """Ouvre le PDF ; si structure cassee, tente une reparation qpdf sur copie."""
    try:
        doc = pymupdf.open(source)
        # Forcer la lecture de la structure (le livre casse echoue ici).
        if len(doc) == 0:
            raise ValueError("zero page a l'ouverture")
        for i in range(min(len(doc), 5)):
            _ = doc[i].rect
        return doc, ""
    except Exception as e:
        repare = dossier_temp / (Path(source).stem + "_repare_qpdf.pdf")
        qpdf = shutil.which("qpdf")
        if not qpdf:
            raise
        r = subprocess.run([qpdf, "--warning-exit-0", str(source), str(repare)],
                           capture_output=True, text=True)
        if not repare.exists() or repare.stat().st_size == 0:
            raise RuntimeError(f"qpdf a echoue (code {r.returncode}) : "
                               f"{(r.stderr or r.stdout)[:300]}")
        doc = pymupdf.open(repare)
        if len(doc) == 0:
            raise RuntimeError(
                f"qpdf a produit un fichier de zero page "
                f"(erreur d'origine : {e}) ; sortie qpdf : "
                f"{(r.stderr or r.stdout)[:300]}")
        return doc, f"repare par qpdf (erreur d'origine : {e})"


def copie_structurelle(source, dossier_sortie, nom_sortie, titre, auteur):
    """Repli sans conversion d'images : pages vides retirees, boites
    normalisees, polices subsetees, finition qpdf si elle gagne.

    Sert quand la passe complete ressort plus lourde que l'original
    (cas Programmation Android, +0,5 %) : on ne livre jamais une copie
    plus lourde sans avoir essaye ce repli. Retourne (chemin, taille)
    d'un fichier temporaire verifie, ou (None, 0) si la verification
    (pages, mots, sommaire) echoue.
    """
    doc, _ = ouvrir_pdf(source, dossier_sortie)
    pages_avant = len(doc)
    mots_avant = compter_mots(doc)
    sommaire_avant = len(doc.get_toc())
    vides = pages_vraiment_vides(doc)
    if vides and len(vides) < len(doc):
        toc = doc.get_toc()
        doc.delete_pages(vides)
        if toc:
            supprimees = sorted(vides)
            nouveau = []
            for niveau, t, page in toc:
                avant = sum(1 for p in supprimees if p < page - 1)
                nouveau.append([niveau, t,
                                max(1, min(page - avant, len(doc)))])
            try:
                doc.set_toc(nouveau)
            except Exception:
                pass
    else:
        vides = []
    meta = dict(doc.metadata or {})
    meta["title"] = titre
    if auteur:
        meta["author"] = auteur
    try:
        doc.set_metadata(meta)
    except Exception:
        pass
    for page in doc:
        try:
            if page.mediabox != page.cropbox:
                page.set_mediabox(page.cropbox)
        except Exception:
            pass
    try:
        doc.subset_fonts()
    except Exception:
        pass
    temporaire = dossier_sortie / (nom_sortie + ".structurel.part")
    doc.save(temporaire, garbage=4, deflate=True, deflate_images=True,
             deflate_fonts=True, use_objstms=1)
    doc.close()
    qpdf = shutil.which("qpdf")
    if qpdf:
        candidat = dossier_sortie / (nom_sortie + ".structurel.qpdf.part")
        subprocess.run(
            [qpdf, "--warning-exit-0", "--object-streams=generate",
             "--compress-streams=y", "--recompress-flate",
             str(temporaire), str(candidat)],
            capture_output=True, text=True)
        if candidat.exists() and candidat.stat().st_size > 0:
            if candidat.stat().st_size < temporaire.stat().st_size:
                candidat.replace(temporaire)
            else:
                candidat.unlink()
    verif = pymupdf.open(temporaire)
    ok = (len(verif) == pages_avant - len(vides)
          and (not mots_avant
               or abs(compter_mots(verif) - mots_avant)
               <= max(10, mots_avant * 0.001))
          and (not sommaire_avant
               or len(verif.get_toc()) >= sommaire_avant))
    verif.close()
    if not ok:
        temporaire.unlink(missing_ok=True)
        return None, 0
    return temporaire, temporaire.stat().st_size


def traiter_pdf(source, chemin_relatif, dossier_sortie):
    debut = time.time()
    taille_avant = source.stat().st_size
    doc, note_reparation = ouvrir_pdf(source, dossier_sortie)
    meta = doc.metadata or {}
    titre = titre_valide(meta.get("title")) or titre_propre_depuis_nom(source.name)
    auteur = auteur_valide(meta.get("author"))
    pages_avant = len(doc)
    mots_avant = compter_mots(doc)
    sommaire_avant = len(doc.get_toc())
    if ECHANTILLON and len(doc) > 8:
        scores = []
        for i, page in enumerate(doc):
            poids = 0
            for img in page.get_images(full=True):
                try:
                    brut = doc.xref_stream_raw(img[0])
                    poids += len(brut) if brut else 0
                except Exception:
                    pass
            scores.append((poids, i))
        choisies = sorted({0} | {i for _, i in sorted(scores, reverse=True)[:5]})
        # Nouveau document : doc.select() garde les ressources partagees
        # du livre entier (echantillon Revivre a 130 Mio pour 6 pages).
        # insert_pdf ne copie que les ressources des pages choisies.
        nouveau = pymupdf.open()
        for i in choisies:
            nouveau.insert_pdf(doc, from_page=i, to_page=i)
        doc.close()
        doc = nouveau
        note_reparation = (note_reparation +
            f"; echantillon pages {[c + 1 for c in choisies]}").strip("; ")
        pages_avant = len(doc)
        mots_avant = compter_mots(doc)
        sommaire_avant = 0
    vides = pages_vraiment_vides(doc)
    if vides and len(vides) == len(doc):
        raise RuntimeError(
            "toutes les pages paraissent vides : structure cassee, "
            "reparation qpdf/mutool a tenter a part, rien supprime")
    stats_images = traiter_images_pdf(doc, dossier_sortie)
    if vides:
        # Sommaire decale avant suppression (pages encore en base d'origine).
        toc = doc.get_toc()
        doc.delete_pages(vides)
        if toc:
            supprimees = sorted(vides)
            nouveau = []
            for niveau, t, page in toc:
                avant = sum(1 for p in supprimees if p < page - 1)
                np_ = max(1, min(page - avant, len(doc)))
                nouveau.append([niveau, t, np_])
            try:
                doc.set_toc(nouveau)
            except Exception:
                pass
    # Metadonnees propres : titre complet conserve ici, pas dans le nom.
    nouvelles_meta = dict(meta)
    nouvelles_meta["title"] = titre
    if auteur:
        nouvelles_meta["author"] = auteur
    sujet = (meta.get("subject") or "").strip()
    if len(sujet) > 80 or sujet.lower().startswith("http"):
        nouvelles_meta["subject"] = ""
    try:
        doc.set_metadata(nouvelles_meta)
    except Exception:
        pass
    # Loups structurels (audit 2026-12-13) : pages recadrees dont la
    # MediaBox depasse la zone affichee (contenu hors cadre conserve),
    # polices embarquees completes non subsetees.
    boites = 0
    for page in doc:
        try:
            if page.mediabox != page.cropbox:
                page.set_mediabox(page.cropbox)
                boites += 1
        except Exception:
            pass
    if boites:
        note_reparation = (note_reparation +
            f"; boites normalisees {boites}").strip("; ")
    try:
        doc.subset_fonts()
        note_reparation = (note_reparation + "; polices subsetees").strip("; ")
    except Exception:
        pass
    tome = detecter_tome(chemin_relatif, titre)
    nom_sortie = nom_charte(titre, auteur, ".pdf", tome)
    if ECHANTILLON:
        nom_sortie = nom_sortie[:-4] + "__echantillon.pdf"
    chemin_sortie = dossier_sortie / nom_sortie
    temporaire = dossier_sortie / (nom_sortie + ".part")
    # garbage=4 : supprime les anciens flux d'images remplaces (bug V1).
    doc.save(temporaire, garbage=4, deflate=True, deflate_images=True,
             deflate_fonts=True, use_objstms=1)
    doc.close()
    # Finition qpdf structurelle : garder la plus petite des deux.
    qpdf = shutil.which("qpdf")
    if qpdf:
        candidat = dossier_sortie / (nom_sortie + ".qpdf.part")
        r = subprocess.run(
            [qpdf, "--warning-exit-0", "--object-streams=generate",
             "--compress-streams=y", "--recompress-flate",
             str(temporaire), str(candidat)],
            capture_output=True, text=True)
        if candidat.exists() and candidat.stat().st_size > 0:
            if candidat.stat().st_size < temporaire.stat().st_size:
                candidat.replace(temporaire)
                note_reparation = (note_reparation + "; finition qpdf").strip("; ")
            else:
                candidat.unlink()
    # Verification par reouverture avant acceptation.
    verif = pymupdf.open(temporaire)
    pages_apres = len(verif)
    mots_apres = compter_mots(verif)
    sommaire_apres = len(verif.get_toc())
    vides_restantes = len(pages_vraiment_vides(verif))
    verif.close()
    taille_apres = temporaire.stat().st_size
    # Copie plus lourde que l'original : repli structurel seul avant
    # de declarer A_VERIFIER (promis apres le cas Android +0,5 %).
    if (taille_apres >= taille_avant and not ECHANTILLON
            and stats_images["images_reduites"]):
        repli, taille_repli = copie_structurelle(
            source, dossier_sortie, nom_sortie, titre, auteur)
        if repli and taille_repli < taille_apres:
            repli.replace(temporaire)
            taille_apres = taille_repli
            stats_images["images_ignorees"] = stats_images["images_vues"]
            stats_images["images_reduites"] = 0
            for cle in ("jbig2", "jpx", "jpeg", "png"):
                stats_images[cle] = 0
            note_reparation = (note_reparation +
                "; repli structurel seul, passe images plus lourde"
                ).strip("; ")
            verif = pymupdf.open(temporaire)
            pages_apres = len(verif)
            mots_apres = compter_mots(verif)
            sommaire_apres = len(verif.get_toc())
            vides_restantes = len(pages_vraiment_vides(verif))
            verif.close()
        else:
            if repli:
                repli.unlink(missing_ok=True)
            note_reparation = (note_reparation +
                "; repli structurel essaye sans gain").strip("; ")
    problemes = []
    if pages_apres != pages_avant - len(vides):
        problemes.append(f"pages {pages_avant}->{pages_apres} "
                         f"(vides retirees {len(vides)})")
    if mots_avant and abs(mots_apres - mots_avant) > max(10, mots_avant * 0.001):
        problemes.append(f"mots {mots_avant}->{mots_apres}")
    if sommaire_avant and sommaire_apres < sommaire_avant:
        problemes.append(f"sommaire {sommaire_avant}->{sommaire_apres}")
    if taille_apres >= taille_avant and not ECHANTILLON:
        # Plus lourde que l'original : on conserve l'original tel quel,
        # sous le nom charte. Jamais de copie degradee plus grosse.
        temporaire.unlink(missing_ok=True)
        shutil.copyfile(source, chemin_sortie)
        taille_apres = taille_avant
        note_reparation = (note_reparation +
            "; original conserve, copie plus lourde").strip("; ")
        statut = "ORIGINAL_CONSERVE"
        problemes = []
    elif problemes:
        temporaire.rename(dossier_sortie / (nom_sortie[:-4] + "__a_verifier" + nom_sortie[-4:]))
        statut = "A_VERIFIER"
    else:
        temporaire.replace(chemin_sortie)
        statut = "ECHANTILLON" if ECHANTILLON else "OK"
    return {
        "source": chemin_relatif, "sortie": nom_sortie, "statut": statut,
        "titre": titre, "auteur": auteur,
        "taille_avant_mio": round(mio(taille_avant), 2),
        "taille_apres_mio": round(mio(taille_apres), 2),
        "gain_pourcent": round(100 * (1 - taille_apres / taille_avant), 1)
        if taille_avant else 0,
        "pages_avant": pages_avant, "pages_apres": pages_apres,
        "pages_vides_retirees": len(vides),
        "pages_vides_restantes": vides_restantes,
        "mots_avant": mots_avant, "mots_apres": mots_apres,
        "sommaire_avant": sommaire_avant, "sommaire_apres": sommaire_apres,
        "images_vues": stats_images["images_vues"],
        "images_reduites": stats_images["images_reduites"],
        "images_ignorees": stats_images["images_ignorees"],
        "duree_s": round(time.time() - debut, 1),
        "note": "; ".join(x for x in [
            note_reparation,
            f"formats: JBIG2 {stats_images.get('jbig2', 0)}, "
            f"JPX {stats_images.get('jpx', 0)}, "
            f"JPEG {stats_images.get('jpeg', 0)}, "
            f"PNG {stats_images.get('png', 0)}"] + problemes if x),
    }


# ---------------------------------------------------------------- EPUB

def traiter_epub(source, chemin_relatif, dossier_sortie):
    debut = time.time()
    taille_avant = source.stat().st_size
    titre, auteur = "", ""
    images_vues = images_reduites = 0
    with zipfile.ZipFile(source) as z:
        noms = z.namelist()
        for nom in noms:
            if nom.lower().endswith(".opf"):
                texte = z.read(nom).decode("utf-8", "ignore")
                m = re.search(r"<dc:title[^>]*>(.*?)</dc:title>", texte, re.S)
                if m:
                    titre = titre_valide(re.sub(r"<[^>]+>", "", m.group(1)))
                m = re.search(r"<dc:creator[^>]*>(.*?)</dc:creator>", texte, re.S)
                if m:
                    auteur = auteur_valide(re.sub(r"<[^>]+>", "", m.group(1)))
                break
        if not titre:
            titre = titre_propre_depuis_nom(source.name)
        nom_sortie = nom_charte(titre, auteur, ".epub",
                                detecter_tome(chemin_relatif, titre))
        chemin_sortie = dossier_sortie / nom_sortie
        temporaire = dossier_sortie / (nom_sortie + ".part")
        with zipfile.ZipFile(temporaire, "w", zipfile.ZIP_DEFLATED) as sortie:
            for item in z.infolist():
                if item.filename.lower().endswith(".js"):
                    continue  # JavaScript inutile et risque, retire
                donnees = z.read(item.filename)
                ext = Path(item.filename).suffix.lower()
                if ext in (".jpg", ".jpeg", ".png") and len(donnees) > 30 * 1024:
                    images_vues += 1
                    try:
                        im = Image.open(io.BytesIO(donnees))
                        im.load()
                        if im.mode not in ("1", "P", "RGBA", "LA"):
                            if max(im.size) > EPUB_COTE_MAX:
                                im.thumbnail((EPUB_COTE_MAX, EPUB_COTE_MAX),
                                             Image.LANCZOS)
                            buf = io.BytesIO()
                            if ext == ".png":
                                im.save(buf, "PNG", optimize=True)
                            else:
                                if im.mode not in ("RGB", "L", "CMYK"):
                                    im = im.convert("RGB")
                                im.save(buf, "JPEG", quality=80, optimize=True)
                            nouveau = buf.getvalue()
                            if len(nouveau) < 0.90 * len(donnees):
                                donnees = nouveau
                                images_reduites += 1
                    except Exception:
                        pass
                # mimetype doit rester non compresse et en premier.
                compression = (zipfile.ZIP_STORED
                               if item.filename == "mimetype" or ext in
                               (".jpg", ".jpeg", ".png", ".gif")
                               else zipfile.ZIP_DEFLATED)
                sortie.writestr(item.filename, donnees,
                                compress_type=compression)
    taille_apres = temporaire.stat().st_size
    problemes = []
    try:
        with zipfile.ZipFile(temporaire) as z:
            if z.testzip() is not None:
                problemes.append("zip corrompu")
            if "mimetype" not in z.namelist():
                problemes.append("mimetype absent")
    except Exception as e:
        problemes.append(f"reouverture impossible : {e}")
    if taille_apres >= taille_avant and not ECHANTILLON:
        # Plus lourde que l'original : on conserve l'original tel quel,
        # sous le nom charte. Jamais de copie degradee plus grosse.
        temporaire.unlink(missing_ok=True)
        shutil.copyfile(source, chemin_sortie)
        taille_apres = taille_avant
        statut = "ORIGINAL_CONSERVE"
        problemes = ["original conserve, copie plus lourde"]
    elif problemes:
        temporaire.rename(dossier_sortie / (nom_sortie[:-4] + "__a_verifier" + nom_sortie[-4:]))
        statut = "A_VERIFIER"
    else:
        temporaire.replace(chemin_sortie)
        statut = "ECHANTILLON" if ECHANTILLON else "OK"
    return {
        "source": chemin_relatif, "sortie": nom_sortie, "statut": statut,
        "titre": titre, "auteur": auteur,
        "taille_avant_mio": round(mio(taille_avant), 2),
        "taille_apres_mio": round(mio(taille_apres), 2),
        "gain_pourcent": round(100 * (1 - taille_apres / taille_avant), 1)
        if taille_avant else 0,
        "pages_avant": "", "pages_apres": "",
        "pages_vides_retirees": "", "pages_vides_restantes": "",
        "mots_avant": "", "mots_apres": "",
        "sommaire_avant": "", "sommaire_apres": "",
        "images_vues": images_vues, "images_reduites": images_reduites,
        "images_ignorees": images_vues - images_reduites,
        "duree_s": round(time.time() - debut, 1),
        "note": "; ".join(problemes),
    }


# ---------------------------------------------------------------- main

def _init_worker(echantillon):
    global ECHANTILLON
    ECHANTILLON = echantillon


def traiter_un(tache):
    source, rel, sortie = tache
    chemin = Path(source) / rel
    sortie = Path(sortie)
    if not chemin.exists():
        return {"source": rel, "statut": "INTROUVABLE"}
    try:
        if chemin.suffix.lower() == ".epub" and ECHANTILLON:
            return {"source": rel, "statut": "IGNORE_ECHANTILLON",
                    "note": "EPUB complet seulement"}
        if chemin.suffix.lower() == ".epub":
            return traiter_epub(chemin, rel, sortie)
        return traiter_pdf(chemin, rel, sortie)
    except Exception as e:
        try:
            shutil.copyfile(chemin, sortie / chemin.name)
        except Exception:
            pass
        return {"source": rel, "sortie": chemin.name,
                "statut": "ERREUR_ORIGINAL_CONSERVE",
                "note": f"{type(e).__name__}: {e}"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", default=str(SOURCE))
    ap.add_argument("--sortie", default=str(SORTIE))
    ap.add_argument("--complet", action="store_true",
                    help="livres entiers (defaut : echantillons)")
    ap.add_argument("--livres", nargs="*", default=None,
                    help="chemins relatifs a traiter (defaut : lot test)")
    ap.add_argument("--jobs", type=int, default=1,
                    help="livres en parallele (defaut 1, conseille 4)")
    ap.add_argument("--tous", action="store_true",
                    help="tous les PDF/EPUB de la source, sortie Bibliotheque_Laya")
    args = ap.parse_args()
    global ECHANTILLON
    ECHANTILLON = not args.complet
    print("Mode :", "ECHANTILLONS (6 pages/livre)" if ECHANTILLON
          else "COMPLET", flush=True)
    source = Path(args.source)
    sortie = Path(args.sortie)
    if args.tous and args.sortie == str(SORTIE):
        sortie = Path("/storage/emulated/0/Download/LayaOmni_dev/Bibliotheque_Laya")
    sortie.mkdir(parents=True, exist_ok=True)
    if args.tous:
        livres = sorted(str(p.relative_to(source)) for p in source.rglob("*")
                        if p.suffix.lower() in (".pdf", ".epub")
                        and ".cache" not in str(p))
        print(f"{len(livres)} livres trouves", flush=True)
    else:
        livres = args.livres or LOT_TEST

    # Espace libre : exiger au moins le plus gros livre + 500 Mio de marge.
    tailles = []
    for rel in livres:
        p = source / rel
        if p.exists():
            tailles.append(p.stat().st_size)
    libre = shutil.disk_usage(sortie).free
    besoin = (max(tailles) if tailles else 0) + 500 * 1024 * 1024
    print(f"Espace libre : {mio(libre):.0f} Mio ; "
          f"marge demandee : {mio(besoin):.0f} Mio", flush=True)
    if libre < besoin:
        print("ESPACE INSUFFISANT : libere de la place avant de lancer. "
              "Rien n'a ete fait.")
        return 2

    rapport_csv = sortie / "rapport_v3.csv"
    deja = {}
    if rapport_csv.exists():
        with open(rapport_csv, newline="", encoding="utf-8") as f:
            for ligne in csv.DictReader(f):
                if ligne.get("statut") in ("OK", "ORIGINAL_CONSERVE", "ERREUR_ORIGINAL_CONSERVE") and \
                        (sortie / ligne.get("sortie", "")).exists():
                    deja[ligne["source"]] = ligne
    resultats = list(deja.values())
    champs = ["source", "sortie", "statut", "titre", "auteur",
              "taille_avant_mio", "taille_apres_mio", "gain_pourcent",
              "pages_avant", "pages_apres", "pages_vides_retirees",
              "pages_vides_restantes", "mots_avant", "mots_apres",
              "sommaire_avant", "sommaire_apres", "images_vues",
              "images_reduites", "images_ignorees", "duree_s", "note"]

    def ecrire_rapport():
        with open(rapport_csv, "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=champs)
            w.writeheader()
            for r in resultats:
                w.writerow({c: r.get(c, "") for c in champs})

    a_faire = [rel for rel in livres if rel not in deja]
    print(f"{len(deja)} deja faits, {len(a_faire)} a traiter, "
          f"{args.jobs} en parallele", flush=True)
    faits = len(deja)
    try:
        if args.jobs > 1:
            with ProcessPoolExecutor(max_workers=args.jobs,
                                     initializer=_init_worker,
                                     initargs=(ECHANTILLON,)) as pool:
                futurs = {pool.submit(traiter_un,
                                      (str(source), rel, str(sortie))): rel
                          for rel in a_faire}
                for fut in as_completed(futurs):
                    r = fut.result()
                    faits += 1
                    resultats.append(r)
                    ecrire_rapport()
                    print(f"[{faits}/{len(livres)}] {r.get('statut')} "
                          f"{r.get('source')} -> {r.get('sortie','')} "
                          f"({r.get('taille_avant_mio','?')} -> "
                          f"{r.get('taille_apres_mio','?')} Mio)", flush=True)
        else:
            for rel in a_faire:
                r = traiter_un((str(source), rel, str(sortie)))
                faits += 1
                resultats.append(r)
                ecrire_rapport()
                print(f"[{faits}/{len(livres)}] {r.get('statut')} "
                      f"{r.get('source')} -> {r.get('sortie','')}", flush=True)
    except KeyboardInterrupt:
        print("\nInterrompu. Relance : reprise automatique.")
        ecrire_rapport()
        return 130

    ok = [r for r in resultats
          if r.get("statut") in ("OK", "ECHANTILLON")
          and r.get("source") in livres]
    avant = sum(float(r["taille_avant_mio"]) for r in ok)
    apres = sum(float(r["taille_apres_mio"]) for r in ok)
    print()
    print(f"TERMINE : {len(ok)}/{len(livres)} livres OK, "
          f"{avant:.1f} -> {apres:.1f} Mio "
          f"(-{100 * (1 - apres / avant):.1f} %)" if avant else "TERMINE")
    print(f"Copies dans : {sortie}")
    print(f"Rapport : {rapport_csv}")
    print("Originaux intacts. Verifie visuellement quelques copies "
          "(images, schémas, texte) avant de valider la methode.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
