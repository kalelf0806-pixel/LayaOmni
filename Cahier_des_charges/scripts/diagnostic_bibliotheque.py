#!/usr/bin/env python3
# diagnostic_bibliotheque.py
# Diagnostic EN LECTURE SEULE de la bibliotheque IA_Pirate.
# Ne deplace, ne renomme, ne modifie et ne supprime aucun livre.
#
# Usage sur le telephone (Termux) :
#   python3 Cahier_des_charges/scripts/diagnostic_bibliotheque.py
#
# Sorties dans Download/LayaOmni_dev/ :
#   bibliotheque_diagnostic.csv
#   bibliotheque_resume.txt
#
# Diagnostic complet, page par page pour les PDF : taille, type reel,
# metadonnees (dont categorie/sujet quand elle existe), texte ou scan,
# pages vides et quasi vides, nombre/poids/densite (DPI) des images,
# encodages, polices, structure et cause probable du poids.
# Il peut prendre du temps sur 557 fichiers : progression affichee et
# CSV sauvegarde tous les 25 fichiers. La reduction (densite des images,
# suppression des pages vides) se fera ensuite sur des COPIES, jamais
# sur les originaux IA_Pirate.
# Mode rapide optionnel (echantillon de pages) : ajouter "rapide" en
# troisieme argument, apres la source et le dossier de sortie.

import csv
import hashlib
import io
import os
import re
import sys
import time
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(
    "/storage/emulated/0/Download/IA_Pirate/data/Livres"
)
OUT_DIR = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(
    "/storage/emulated/0/Download/LayaOmni_dev"
)
CSV_OUT = OUT_DIR / "bibliotheque_diagnostic.csv"
TXT_OUT = OUT_DIR / "bibliotheque_resume.txt"
RAPIDE = len(sys.argv) > 3 and sys.argv[3].lower() == "rapide"

FIELDS = [
    "chemin_relatif", "dossier_actuel", "nom", "extension", "type_reel",
    "taille_octets", "taille_mio", "sha256_si_meme_taille",
    "titre_metadonnee", "auteur", "categorie_metadonnee", "mots_cles",
    "langue", "editeur", "date", "identifiant",
    "pages_ou_chapitres", "sommaire_entrees", "fichiers_embarques",
    "pages_vides", "pages_quasi_vides", "caracteres_total", "mots_total",
    "caracteres_par_page_moyen", "nature_probable", "cause_poids_probable",
    "images_uniques", "images_occurrences", "taille_images_flux_octets",
    "part_images_pourcent", "dpi_max", "images_plus_200dpi",
    "images_plus_300dpi", "images_plus_2000px", "plus_grande_image",
    "encodages_images",
    "polices_internes", "taille_polices_internes_octets",
    "taille_texte_interne_octets", "protege", "erreur",
]


def clean(value):
    if value is None:
        return ""
    return re.sub(r"\s+", " ", str(value)).strip()


def magic_type(path):
    try:
        with path.open("rb") as f:
            head = f.read(16)
    except OSError as exc:
        return "illisible", str(exc)
    if head.startswith(b"%PDF"):
        return "PDF", ""
    if head.startswith(b"PK\x03\x04"):
        return "ZIP", ""
    if head.startswith(b"AT&TFORM"):
        return "DJVU", ""
    if head.startswith(b"\xff\xd8\xff"):
        return "JPEG", ""
    if head.startswith(b"\xd0\xcf\x11\xe0"):
        return "OLE/XLS ancien", ""
    return "inconnu:" + head[:8].hex(), ""


def sample_indexes(count, maximum=8):
    if count <= maximum:
        return list(range(count))
    # Echantillon reparti dans tout le livre, sans lire toutes les pages.
    return sorted({round(i * (count - 1) / (maximum - 1)) for i in range(maximum)})


def diagnose_pdf(path, row):
    try:
        import pymupdf
    except Exception:
        try:
            import fitz as pymupdf  # ancien nom du module
        except Exception as exc:
            row["erreur"] = "PyMuPDF indisponible: %s" % exc
            row["nature_probable"] = "non_diagnostique"
            return

    doc = None
    try:
        doc = pymupdf.open(path)
        meta = doc.metadata or {}
        row["titre_metadonnee"] = clean(meta.get("title"))
        row["auteur"] = clean(meta.get("author"))
        row["categorie_metadonnee"] = clean(meta.get("subject"))
        row["mots_cles"] = clean(meta.get("keywords"))
        row["editeur"] = clean(meta.get("producer") or meta.get("creator"))
        row["date"] = clean(meta.get("creationDate") or meta.get("modDate"))
        row["pages_ou_chapitres"] = doc.page_count
        row["protege"] = "oui" if getattr(doc, "needs_pass", False) else "non"
        try:
            row["sommaire_entrees"] = len(doc.get_toc(simple=True))
        except Exception:
            row["sommaire_entrees"] = ""
        try:
            row["fichiers_embarques"] = doc.embfile_count()
        except Exception:
            row["fichiers_embarques"] = ""

        if row["protege"] == "oui":
            row["nature_probable"] = "protege_par_mot_de_passe"
            return

        def stream_length(xref):
            # Poids compresse du flux image, sans charger l'image.
            try:
                kind, value = doc.xref_get_key(xref, "Length")
                return int(value) if kind == "int" else 0
            except Exception:
                return 0

        indexes = sample_indexes(doc.page_count) if RAPIDE else range(doc.page_count)
        if doc.page_count > 800 and not RAPIDE:
            print("  gros PDF: %s (%d pages)" % (path.name, doc.page_count), flush=True)

        fonts = set()
        font_sample = set(sample_indexes(doc.page_count))
        total_chars = 0
        total_words = 0
        blank_pages = 0
        near_blank_pages = 0
        image_occurrences = 0
        unique_images = {}          # xref -> (largeur, hauteur, encodage)
        image_stream_bytes = 0
        encodings = Counter()
        dpi_max = 0
        over_200dpi = 0
        over_300dpi = 0
        over_2000px = 0
        largest = (0, 0)

        for index in indexes:
            if not RAPIDE and doc.page_count > 500 and index and index % 250 == 0:
                print("  %s : page %d/%d" % (path.name, index, doc.page_count), flush=True)
            page = doc.load_page(index)
            text = page.get_text("text") or ""
            stripped = text.strip()
            total_chars += len(text)
            total_words += len(text.split())

            try:
                page_images = page.get_images(full=True)
            except Exception:
                page_images = []
            image_occurrences += len(page_images)

            # Densite via get_image_info sans xrefs : beaucoup plus rapide
            # que get_image_rects image par image (qui bloquait plusieurs
            # minutes sur un dictionnaire visuel de 960 pages).
            try:
                for info in page.get_image_info(xrefs=False):
                    bbox = info.get("bbox") or (0, 0, 0, 0)
                    width = info.get("width") or 0
                    height = info.get("height") or 0
                    dpi = 0
                    if bbox[2] > bbox[0] and width:
                        dpi = max(dpi, width / ((bbox[2] - bbox[0]) / 72.0))
                    if bbox[3] > bbox[1] and height:
                        dpi = max(dpi, height / ((bbox[3] - bbox[1]) / 72.0))
                    if dpi:
                        dpi_max = max(dpi_max, round(dpi))
                        if dpi > 200:
                            over_200dpi += 1
                        if dpi > 300:
                            over_300dpi += 1
            except Exception:
                pass

            if len(stripped) <= 2 and not page_images:
                # Candidate vide : verifier dessins vectoriels, liens,
                # annotations avant de la declarer vraiment vide.
                has_content = False
                try:
                    has_content = bool(page.get_drawings())
                except Exception:
                    pass
                if not has_content:
                    try:
                        has_content = bool(page.get_links())
                    except Exception:
                        pass
                if not has_content:
                    try:
                        has_content = page.first_annot is not None or page.first_widget is not None
                    except Exception:
                        pass
                if has_content:
                    near_blank_pages += 1
                else:
                    blank_pages += 1
            elif len(stripped) < 50 and not page_images:
                # Titre de chapitre, page de garde... a ne pas supprimer
                # automatiquement, seulement signalee.
                near_blank_pages += 1

            if index in font_sample:
                try:
                    for font in page.get_fonts(full=True):
                        fonts.add(font[3] if len(font) > 3 else str(font))
                except Exception:
                    pass

            for image in page_images:
                if not image:
                    continue
                xref = image[0]
                if xref in unique_images:
                    continue
                width = image[2] if len(image) > 2 else 0
                height = image[3] if len(image) > 3 else 0
                encoding = image[8] if len(image) > 8 and image[8] else "?"
                unique_images[xref] = (width, height, encoding)
                encodings[encoding] += 1
                image_stream_bytes += stream_length(xref)
                smask = image[1] if len(image) > 1 else 0
                if smask:
                    image_stream_bytes += stream_length(smask)
                if width * height > largest[0] * largest[1]:
                    largest = (width, height)
                if max(width, height) > 2000:
                    over_2000px += 1

        scanned_pages = len(sample_indexes(doc.page_count)) if RAPIDE else doc.page_count
        average = round(total_chars / scanned_pages, 1) if scanned_pages else 0
        prefix = "echantillon:" if RAPIDE else ""
        row["pages_vides"] = "%s%d" % (prefix, blank_pages)
        row["pages_quasi_vides"] = "%s%d" % (prefix, near_blank_pages)
        row["caracteres_total"] = "%s%d" % (prefix, total_chars)
        row["mots_total"] = "%s%d" % (prefix, total_words)
        row["caracteres_par_page_moyen"] = average
        row["images_uniques"] = "%s%d" % (prefix, len(unique_images))
        row["images_occurrences"] = "%s%d" % (prefix, image_occurrences)
        row["taille_images_flux_octets"] = "%s%d" % (prefix, image_stream_bytes)
        if row["taille_octets"] and not RAPIDE:
            row["part_images_pourcent"] = round(
                100.0 * image_stream_bytes / row["taille_octets"], 1)
        row["dpi_max"] = dpi_max or ""
        row["images_plus_200dpi"] = over_200dpi
        row["images_plus_300dpi"] = over_300dpi
        row["images_plus_2000px"] = over_2000px
        row["plus_grande_image"] = "%dx%d" % largest if largest[0] else ""
        row["encodages_images"] = ", ".join(
            "%s:%d" % item for item in encodings.most_common())
        row["polices_internes"] = "echantillon:%d" % len(fonts)

        if average >= 800:
            row["nature_probable"] = "texte"
        elif average >= 100:
            row["nature_probable"] = "mixte_texte_et_images"
        elif average > 0:
            row["nature_probable"] = "scan_avec_peu_de_texte_ou_OCR_faible"
        else:
            row["nature_probable"] = "scan_sans_texte_probable"

        share = row["part_images_pourcent"]
        if isinstance(share, (int, float)) and share >= 50:
            row["cause_poids_probable"] = "images_majoritaires"
        elif isinstance(share, (int, float)) and share >= 25:
            row["cause_poids_probable"] = "images_et_structure"
        elif unique_images:
            row["cause_poids_probable"] = "structure_polices_ou_texte"
        else:
            row["cause_poids_probable"] = "texte_polices_ou_structure"
    except Exception as exc:
        row["erreur"] = "%s: %s" % (type(exc).__name__, exc)
        row["nature_probable"] = "erreur_ouverture"
    finally:
        if doc is not None:
            try:
                doc.close()
            except Exception:
                pass


def local_name(tag):
    return tag.rsplit("}", 1)[-1].lower()


def diagnose_epub(path, row):
    try:
        with zipfile.ZipFile(path) as zf:
            infos = zf.infolist()
            names = [info.filename for info in infos]
            row["type_reel"] = "EPUB" if "mimetype" in names else "ZIP_sans_mimetype_EPUB"

            image_ext = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".bmp", ".tif", ".tiff"}
            font_ext = {".ttf", ".otf", ".woff", ".woff2", ".eot"}
            text_ext = {".xhtml", ".html", ".htm", ".xml", ".txt"}
            images = [i for i in infos if Path(i.filename).suffix.lower() in image_ext]
            fonts = [i for i in infos if Path(i.filename).suffix.lower() in font_ext]
            texts = [i for i in infos if Path(i.filename).suffix.lower() in text_ext]
            image_bytes = sum(i.compress_size for i in images)
            row["images_uniques"] = len(images)
            row["images_occurrences"] = len(images)
            row["taille_images_flux_octets"] = image_bytes
            if row["taille_octets"]:
                row["part_images_pourcent"] = round(
                    100.0 * image_bytes / row["taille_octets"], 1)
            row["polices_internes"] = len(fonts)
            row["taille_polices_internes_octets"] = sum(i.compress_size for i in fonts)
            row["taille_texte_interne_octets"] = sum(i.file_size for i in texts)
            row["fichiers_embarques"] = len(infos)

            # Dimensions reelles des images (en-tete seulement, via Pillow)
            # et chapitres quasi vides.
            largest = (0, 0)
            over_2000px = 0
            formats = Counter()
            try:
                from PIL import Image
            except Exception:
                Image = None
            if Image is not None:
                for info in images:
                    if Path(info.filename).suffix.lower() == ".svg":
                        formats["svg"] += 1
                        continue
                    try:
                        with Image.open(io.BytesIO(zf.read(info.filename))) as img:
                            formats[img.format or "?"] += 1
                            if img.width * img.height > largest[0] * largest[1]:
                                largest = (img.width, img.height)
                            if max(img.width, img.height) > 2000:
                                over_2000px += 1
                    except Exception:
                        formats["illisible"] += 1
            row["images_plus_2000px"] = over_2000px
            row["plus_grande_image"] = "%dx%d" % largest if largest[0] else ""
            row["encodages_images"] = ", ".join(
                "%s:%d" % item for item in formats.most_common())

            near_blank = 0
            total_chars = 0
            for info in texts:
                if Path(info.filename).suffix.lower() not in {".xhtml", ".html", ".htm"}:
                    continue
                try:
                    raw = zf.read(info.filename).decode("utf-8", "ignore")
                except Exception:
                    continue
                plain = re.sub(r"<[^>]+>", " ", raw)
                plain = re.sub(r"\s+", " ", plain).strip()
                total_chars += len(plain)
                if len(plain) < 50:
                    near_blank += 1
            row["pages_quasi_vides"] = near_blank
            row["caracteres_total"] = total_chars

            share = row["part_images_pourcent"]
            if isinstance(share, (int, float)) and share >= 50:
                row["cause_poids_probable"] = "images_majoritaires"
            elif row["taille_polices_internes_octets"] > image_bytes and fonts:
                row["cause_poids_probable"] = "polices_embarquees"
            elif isinstance(share, (int, float)) and share >= 25:
                row["cause_poids_probable"] = "images_et_structure"
            else:
                row["cause_poids_probable"] = "texte_ou_structure"

            # container.xml -> chemin du fichier OPF (metadonnees + spine).
            opf_name = ""
            if "META-INF/container.xml" in names:
                root = ET.fromstring(zf.read("META-INF/container.xml"))
                for element in root.iter():
                    if local_name(element.tag) == "rootfile":
                        opf_name = element.attrib.get("full-path", "")
                        break
            if not opf_name:
                candidates = [n for n in names if n.lower().endswith(".opf")]
                opf_name = candidates[0] if candidates else ""
            if not opf_name:
                row["erreur"] = "OPF introuvable"
                row["nature_probable"] = "epub_sans_OPF"
                return

            opf = ET.fromstring(zf.read(opf_name))
            values = defaultdict(list)
            spine_count = 0
            for element in opf.iter():
                name = local_name(element.tag)
                if name == "itemref":
                    spine_count += 1
                elif name in {"title", "creator", "subject", "language",
                              "publisher", "date", "identifier", "description"}:
                    text = clean(element.text)
                    if text:
                        values[name].append(text)

            row["titre_metadonnee"] = " | ".join(values["title"])
            row["auteur"] = " | ".join(values["creator"])
            row["categorie_metadonnee"] = " | ".join(values["subject"])
            row["langue"] = " | ".join(values["language"])
            row["editeur"] = " | ".join(values["publisher"])
            row["date"] = " | ".join(values["date"])
            row["identifiant"] = " | ".join(values["identifier"])
            row["pages_ou_chapitres"] = spine_count
            row["nature_probable"] = "epub_texte_structure"
    except Exception as exc:
        row["erreur"] = "%s: %s" % (type(exc).__name__, exc)
        row["nature_probable"] = "erreur_ouverture"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def write_csv(rows):
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    temporary = CSV_OUT.with_suffix(".csv.tmp")
    with temporary.open("w", newline="", encoding="utf-8-sig") as f:
        writer = csv.DictWriter(f, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(rows)
    temporary.replace(CSV_OUT)


def human_size(size):
    value = float(size)
    for unit in ("o", "Kio", "Mio", "Gio"):
        if value < 1024 or unit == "Gio":
            return "%.1f %s" % (value, unit)
        value /= 1024


def main():
    if not ROOT.is_dir():
        print("ERREUR: dossier introuvable:", ROOT)
        return 1

    files = sorted(
        (p for p in ROOT.rglob("*") if p.is_file()),
        key=lambda p: str(p).lower(),
    )
    print("Livres/fichiers trouves:", len(files))
    print("Lecture seule. Aucun livre ne sera modifie.")
    started = time.time()

    # Reprise : les lignes deja dans le CSV ne sont pas refaites. On peut
    # donc interrompre (Ctrl+C), mettre le script a jour et relancer.
    rows_by_path = {}
    if CSV_OUT.is_file():
        try:
            with CSV_OUT.open(newline="", encoding="utf-8-sig") as f:
                for old in csv.DictReader(f):
                    if old.get("chemin_relatif"):
                        row = {field: old.get(field, "") for field in FIELDS}
                        for field in ("taille_octets",):
                            try:
                                row[field] = int(row[field])
                            except Exception:
                                row[field] = 0
                        for field in ("taille_mio", "part_images_pourcent"):
                            try:
                                row[field] = float(row[field])
                            except Exception:
                                pass
                        rows_by_path[row["chemin_relatif"]] = row
        except Exception as exc:
            print("CSV existant illisible, reprise ignoree:", exc)
            rows_by_path = {}
    current = {str(p.relative_to(ROOT)) for p in files}
    rows_by_path = {k: v for k, v in rows_by_path.items() if k in current}
    todo = [p for p in files if str(p.relative_to(ROOT)) not in rows_by_path]
    if rows_by_path:
        print("Reprise: %d deja diagnostiques, %d restants" % (
            len(rows_by_path), len(todo)))

    def ordered_rows():
        return [rows_by_path[str(p.relative_to(ROOT))]
                for p in files if str(p.relative_to(ROOT)) in rows_by_path]

    done_this_run = 0
    for path in todo:
        relative = path.relative_to(ROOT)
        size = path.stat().st_size
        real_type, magic_error = magic_type(path)
        row = {field: "" for field in FIELDS}
        row.update({
            "chemin_relatif": str(relative),
            "dossier_actuel": str(relative.parent),
            "nom": path.name,
            "extension": path.suffix.lower(),
            "type_reel": real_type,
            "taille_octets": size,
            "taille_mio": round(size / 1024 / 1024, 3),
            "erreur": magic_error,
        })

        if real_type == "PDF":
            diagnose_pdf(path, row)
        elif real_type == "ZIP":
            diagnose_epub(path, row)
        elif real_type == "DJVU":
            row["nature_probable"] = "djvu_a_traiter_separement"
        elif real_type in {"JPEG", "OLE/XLS ancien"}:
            row["nature_probable"] = "annexe_pas_un_livre"
        else:
            row["nature_probable"] = "type_a_identifier"

        rows_by_path[str(relative)] = row
        done_this_run += 1
        done = len(rows_by_path)
        if done_this_run % 10 == 0 or done == len(files):
            write_csv(ordered_rows())
        if done_this_run % 25 == 0 or done == len(files):
            elapsed = time.time() - started
            eta = ""
            if done_this_run and done < len(files):
                remaining = elapsed / done_this_run * (len(files) - done)
                eta = ", reste estime %s" % time.strftime(
                    "%H:%M:%S", time.gmtime(remaining))
            print("%d/%d - %s ecoulees%s" % (
                done, len(files),
                time.strftime("%H:%M:%S", time.gmtime(elapsed)), eta,
            ), flush=True)

    rows = ordered_rows()

    # Empreinte seulement pour les fichiers de meme taille : c'est la seule
    # preuve d'un doublon exact, sans hacher toute la bibliotheque.
    by_size = defaultdict(list)
    for row, path in zip(rows, files):
        if row["taille_octets"]:
            by_size[row["taille_octets"]].append((row, path))
    candidates = [item for group in by_size.values() if len(group) > 1 for item in group]
    if candidates:
        print("Verification des doublons exacts:", len(candidates), "fichiers de meme taille")
    for row, path in candidates:
        if row["sha256_si_meme_taille"]:
            continue
        try:
            row["sha256_si_meme_taille"] = sha256(path)
        except OSError as exc:
            row["erreur"] = (row["erreur"] + " | sha256: %s" % exc).strip(" |")

    write_csv(rows)

    total = sum(r["taille_octets"] for r in rows)
    by_ext = Counter(r["extension"] or "(sans extension)" for r in rows)
    by_folder = Counter()
    size_by_folder = Counter()
    for row in rows:
        top = row["chemin_relatif"].split(os.sep)[0] if os.sep in row["chemin_relatif"] else "(racine)"
        by_folder[top] += 1
        size_by_folder[top] += row["taille_octets"]
    by_nature = Counter(r["nature_probable"] for r in rows)
    categories = Counter(r["categorie_metadonnee"] for r in rows if r["categorie_metadonnee"])
    errors = [r for r in rows if r["erreur"]]
    protected = [r for r in rows if r["protege"] == "oui"]

    by_hash = defaultdict(list)
    for row in rows:
        if row["sha256_si_meme_taille"]:
            by_hash[row["sha256_si_meme_taille"]].append(row)
    exact_duplicates = [group for group in by_hash.values() if len(group) > 1]

    lines = []
    lines.append("BIBLIOTHEQUE DE LAYA - DIAGNOSTIC LECTURE SEULE")
    lines.append("Source: %s" % ROOT)
    lines.append("Fichiers: %d" % len(rows))
    lines.append("Poids total: %s" % human_size(total))
    lines.append("")
    lines.append("PAR EXTENSION")
    for ext, count in by_ext.most_common():
        lines.append("- %s: %d" % (ext, count))
    lines.append("")
    lines.append("PAR DOSSIER PRINCIPAL")
    for folder, count in by_folder.most_common():
        lines.append("- %s: %d fichiers, %s" % (folder, count, human_size(size_by_folder[folder])))
    lines.append("")
    lines.append("NATURE PROBABLE")
    for nature, count in by_nature.most_common():
        lines.append("- %s: %d" % (nature, count))
    lines.append("")
    lines.append("CAUSE PROBABLE DU POIDS")
    for cause, count in Counter(r["cause_poids_probable"] for r in rows if r["cause_poids_probable"]).most_common():
        lines.append("- %s: %d" % (cause, count))

    def int_value(row, field):
        try:
            return int(str(row[field]).split(":")[-1])
        except Exception:
            return 0

    total_pages = sum(int_value(r, "pages_ou_chapitres") for r in rows if r["type_reel"] == "PDF")
    total_blank = sum(int_value(r, "pages_vides") for r in rows)
    books_blank = sum(1 for r in rows if int_value(r, "pages_vides") > 0)
    lines.append("")
    lines.append("PAGES ET IMAGES (PDF, diagnostic %s)" % ("rapide" if RAPIDE else "complet"))
    lines.append("- pages PDF au total: %d" % total_pages)
    lines.append("- pages vraiment vides: %d, dans %d livres" % (total_blank, books_blank))
    lines.append("- livres avec images de plus de 300 DPI: %d" % sum(
        1 for r in rows if int_value(r, "images_plus_300dpi") > 0))
    lines.append("- livres dont les images font au moins la moitie du poids: %d" % sum(
        1 for r in rows if isinstance(r["part_images_pourcent"], (int, float))
        and r["part_images_pourcent"] >= 50))
    lines.append("- plus forte densite rencontree: %s DPI" % (
        max([int_value(r, "dpi_max") for r in rows] or [0]) or "inconnue"))
    lines.append("")
    lines.append("20 LIVRES AVEC LE PLUS DE PAGES VIDES")
    for row in sorted(rows, key=lambda r: int_value(r, "pages_vides"), reverse=True)[:20]:
        if int_value(row, "pages_vides"):
            lines.append("- %s pages vides / %s | %s" % (
                row["pages_vides"], row["pages_ou_chapitres"], row["chemin_relatif"]))
    lines.append("")
    lines.append("METADONNEES")
    lines.append("- avec categorie/sujet: %d/%d" % (sum(categories.values()), len(rows)))
    lines.append("- avec titre: %d/%d" % (sum(bool(r["titre_metadonnee"]) for r in rows), len(rows)))
    lines.append("- avec auteur: %d/%d" % (sum(bool(r["auteur"]) for r in rows), len(rows)))
    if categories:
        lines.append("- categories les plus frequentes:")
        for category, count in categories.most_common(40):
            lines.append("  * %s: %d" % (category, count))
    lines.append("")
    lines.append("50 PLUS GROS FICHIERS")
    for row in sorted(rows, key=lambda r: r["taille_octets"], reverse=True)[:50]:
        lines.append(
            "- %s | %s | cause: %s | images: %s%%, DPI max %s | "
            "pages vides: %s | categorie: %s | %s" % (
                human_size(row["taille_octets"]), row["nature_probable"],
                row["cause_poids_probable"] or "?",
                row["part_images_pourcent"] if row["part_images_pourcent"] != "" else "?",
                row["dpi_max"] or "?",
                row["pages_vides"] if row["pages_vides"] != "" else "?",
                row["categorie_metadonnee"] or "sans categorie",
                row["chemin_relatif"],
            ))
    lines.append("")
    lines.append("DOUBLONS EXACTS PROUVES PAR SHA256: %d groupes" % len(exact_duplicates))
    for group in exact_duplicates:
        lines.append("- %s, %d copies:" % (human_size(group[0]["taille_octets"]), len(group)))
        for row in group:
            lines.append("  * %s" % row["chemin_relatif"])
    lines.append("")
    lines.append("PROTEGES: %d" % len(protected))
    for row in protected:
        lines.append("- %s" % row["chemin_relatif"])
    lines.append("")
    lines.append("ERREURS: %d" % len(errors))
    for row in errors:
        lines.append("- %s | %s" % (row["chemin_relatif"], row["erreur"]))

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    TXT_OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("Termine en", time.strftime("%H:%M:%S", time.gmtime(time.time() - started)))
    print("CSV:", CSV_OUT)
    print("Resume:", TXT_OUT)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
