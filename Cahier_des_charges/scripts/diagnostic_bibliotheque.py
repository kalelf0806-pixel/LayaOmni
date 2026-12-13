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
# Premiere passe volontairement legere : taille, type reel, metadonnees
# (dont categorie/sujet quand elle existe), pages/chapitres, presence de
# texte ou scan probable, structure, erreurs. Le diagnostic lourd
# (images page par page) se fera ensuite seulement sur les plus gros.

import csv
import hashlib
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

FIELDS = [
    "chemin_relatif", "dossier_actuel", "nom", "extension", "type_reel",
    "taille_octets", "taille_mio", "sha256_si_meme_taille",
    "titre_metadonnee", "auteur", "categorie_metadonnee", "mots_cles",
    "langue", "editeur", "date", "identifiant",
    "pages_ou_chapitres", "sommaire_entrees", "fichiers_embarques",
    "texte_echantillon_caracteres_par_page", "nature_probable",
    "images_internes", "taille_images_internes_octets",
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

        chars = []
        fonts = set()
        images = set()
        for index in sample_indexes(doc.page_count):
            page = doc.load_page(index)
            chars.append(len(page.get_text("text") or ""))
            try:
                for font in page.get_fonts(full=True):
                    fonts.add(font[3] if len(font) > 3 else str(font))
            except Exception:
                pass
            try:
                for image in page.get_images(full=True):
                    if image:
                        images.add(image[0])
            except Exception:
                pass

        average = round(sum(chars) / len(chars), 1) if chars else 0
        row["texte_echantillon_caracteres_par_page"] = average
        row["images_internes"] = "echantillon:%d" % len(images)
        row["polices_internes"] = "echantillon:%d" % len(fonts)
        if average >= 800:
            row["nature_probable"] = "texte"
        elif average >= 100:
            row["nature_probable"] = "mixte_texte_et_images"
        elif average > 0:
            row["nature_probable"] = "scan_avec_peu_de_texte_ou_OCR_faible"
        else:
            row["nature_probable"] = "scan_sans_texte_probable"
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
            row["images_internes"] = len(images)
            row["taille_images_internes_octets"] = sum(i.file_size for i in images)
            row["polices_internes"] = len(fonts)
            row["taille_polices_internes_octets"] = sum(i.file_size for i in fonts)
            row["taille_texte_interne_octets"] = sum(i.file_size for i in texts)
            row["fichiers_embarques"] = len(infos)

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
    rows = []

    for number, path in enumerate(files, 1):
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

        rows.append(row)
        if number % 25 == 0 or number == len(files):
            write_csv(rows)
            print("%d/%d - %s ecoulees" % (
                number, len(files), time.strftime("%H:%M:%S", time.gmtime(time.time() - started))
            ), flush=True)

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
        lines.append("- %s | %s | %s | %s" % (
            human_size(row["taille_octets"]), row["nature_probable"],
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
