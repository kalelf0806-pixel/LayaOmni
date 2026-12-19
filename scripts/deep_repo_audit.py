import os, re, sys, json, ast, xml.etree.ElementTree as ET

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
errors = []

# A. Audit XML strings.xml vs references R.string.* / @string/*
strings_xml = os.path.join(ROOT, "app/src/main/res/values/strings.xml")
declared_strings = set()
if os.path.exists(strings_xml):
    tree = ET.parse(strings_xml)
    for el in tree.findall("string"):
        name = el.attrib.get("name", "")
        if name:
            declared_strings.add(name)

used_strings = set()
kt_files, py_files, json_files = [], [], []
for r, dirs, fs in os.walk(ROOT):
    dirs[:] = [d for d in dirs if d not in {".git", ".gradle", "build"}]
    for f in fs:
        p = os.path.join(r, f)
        if f.endswith(".kt"): kt_files.append(p)
        elif f.endswith(".py"): py_files.append(p)
        elif f.endswith(".json"): json_files.append(p)
        if f.endswith((".kt", ".xml")) and p != strings_xml:
            txt = open(p, encoding="utf-8", errors="ignore").read()
            used_strings.update(re.findall(r"R\.string\.([a-zA-Z0-9_]+)", txt))
            used_strings.update(re.findall(r"@string/([a-zA-Z0-9_]+)", txt))

unused = sorted(declared_strings - used_strings)
if unused:
    errors.append(f"[XML UnusedResources] Chaines inutilisees dans strings.xml : {unused}")

# B. Audit AST syntaxique de tous les fichiers Python
for p in py_files:
    try:
        ast.parse(open(p, encoding="utf-8").read(), filename=p)
    except SyntaxError as e:
        errors.append(f"[Python SyntaxError] {os.path.relpath(p, ROOT)}:{e.lineno} -> {e.msg}")

# C. Audit syntaxique de tous les fichiers JSON
for p in json_files:
    try:
        json.load(open(p, encoding="utf-8"))
    except Exception as e:
        errors.append(f"[JSON Invalid] {os.path.relpath(p, ROOT)} -> {e}")

# D. Audit code mort, stubs, TODO et secrets en dur dans tout le code source
secret_rx = re.compile(r"(AIza[0-9A-Za-z\-_]{30,}|sk-[0-9A-Za-z]{20,}|ghp_[0-9A-Za-z]{30,}|tvly-[0-9A-Za-z]{20,})")
forbidden_legacy_rx = re.compile(r"\b(HereNavigationSkill|laya_memory_fts\.db|MedicalScreen|ScienceScreen)\b")
stub_rx = re.compile(r"\b(TODO|FIXME|NotImplementedError|TODO\s*\()\b")

for p in kt_files + py_files:
    rel = os.path.relpath(p, ROOT)
    if rel.startswith("scripts/") or "/test/" in rel or "/androidTest/" in rel: continue
    for idx, line in enumerate(open(p, encoding="utf-8", errors="ignore"), 1):
        if secret_rx.search(line):
            errors.append(f"[SECRET LEAK] {rel}:{idx}")
        if forbidden_legacy_rx.search(line) and "SkillCatalogSeeder.kt" not in rel:
            errors.append(f"[LEGACY REF] {rel}:{idx} -> {line.strip()[:80]}")
        if stub_rx.search(line) and "PolyglotCoderEngine.kt" not in rel:
            errors.append(f"[STUB/TODO] {rel}:{idx} -> {line.strip()[:80]}")

print(f"Audit profond : {len(kt_files)} Kotlin | {len(py_files)} Python | {len(json_files)} JSON | {len(declared_strings)} strings XML")
if errors:
    for err in errors:
        print("  ERREUR:", err)
    sys.exit(1)
print("AUDIT PROFOND 100% VALIDÉ -> 0 erreur, 0 ressource inutilisée, 0 stub, 0 secret, 0 référence obsolète !")
