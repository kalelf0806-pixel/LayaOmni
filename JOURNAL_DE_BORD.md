# LayaOmni — Journal de bord

> **À lire en premier, avant tout travail sur LayaOmni.**
>
> Ce fichier existe parce qu'une discussion de développement a déjà été perdue.
> Si la discussion est à nouveau perdue, Kal peut repasser ce journal à Muse :
> il contient le contexte, la structure du projet, les liens et l'emplacement
> de chaque document.
>
> **Règle : à chaque arrêt du développement, mettre ce journal à jour**, puis
> le synchroniser aux trois endroits : GitHub (racine du dépôt), téléphone
> (`Download/Sauvegarde_pour_Laya/Cahier_des_charges/JOURNAL_DE_BORD.md`) et
> Dropbox (`Cahier_des_charges/JOURNAL_DE_BORD.md`).

Dernière mise à jour : 13 décembre 2026, 14 h 55 (Europe/Paris), par Muse
avec Kal. Structure unique `Cahier_des_charges/` partout, GitHub fait foi,
script de synchronisation `sync-layaomni.sh`, voir sections 2, 5, 6 et 7.

## 1. Le projet

LayaOmni est un assistant Android tout-en-un : orchestrateur IA, carrière
isolée, recherche scientifique, RAG local et Skill Factory. À terme, système
cognitif personnel, multimodal et indépendant des modèles d'IA, utilisable sur
téléphone, ordinateur, serveur et éventuellement robot humanoïde.

Documents de conception de référence :

- `Cahier_des_charges/memoire/LayaOmni_Architecture_Cognitive_v0.2.md` : architecture
  cognitive de référence, version 0.2, « à relire et valider avant adoption
  comme référence officielle ». Elle cite la v0.1 comme archive historique.
- `Cahier_des_charges/memoire/LayaOmni_Plan_Directeur_Memoire_Cognitive_v0.1.md` :
  plan directeur mémoire cognitive, orientations approuvées en conversation.
- `Cahier_des_charges/Navigation/LayaOmni_Charte_Capacite_Navigation_v0.1.md` : charte
  de capacité de navigation (localisation, perception spatiale, planification
  spatio-temporelle, autonomie énergétique).
- `Cahier_des_charges/Navigation/LayaOmni_Plan_Directeur_Navigation_v0.1.md` : plan
  directeur navigation, perception spatiale et autonomie énergétique.
- `docs/COGNITIVE_MODEL_CONTRACT_V1.md` et les 13 autres documents de contrat
  dans `docs/` (persistance, sérialisation, audit mémoire, safety-core, etc.).

Studio TikTok est un projet séparé (dépôt `Studio-tiktok`), hors périmètre
de ce journal.

## 2. Où se trouve quoi

### GitHub

- Dépôt : https://github.com/kalelf0806-pixel/LayaOmni
- Compte : `kalelf0806-pixel`. L'application Meta Muse AI doit avoir le dépôt
  sélectionné dans ses autorisations, sinon l'accès renvoie 404.
- Permissions connues de l'application : métadonnées en lecture, code, issues
  et pull requests en lecture-écriture. **Pas de permission Workflows** : les
  fichiers `.github/workflows/` ne peuvent pas être créés ou modifiés par
  Muse, Kal doit les créer manuellement si besoin.
- Structure de la version la plus aboutie :
  - `app/` : application Android
  - `cognition-core/` : noyau cognitif
  - `safety-core/` : noyau de sécurité
  - `docs/` : 14 documents de contrat
  - `Cahier_des_charges/` : même structure que téléphone et Dropbox —
    `memoire/` (Architecture v0.1 et v0.2, plan directeur mémoire,
    `Sources/` avec analyses, `txt/` 7 sources, JSON), `Navigation/`
    (charte, plan directeur, `Cartes/`), `BDDs/` et `Keys/` (README
    d'emplacement seulement, voir section 5), `scripts/` (scripts Termux
    et `sync-layaomni.sh`)
  - Ancien `docs/architecture/` : en cours de suppression après unification,
    il ne doit rester que `Cahier_des_charges/`
  - `.github/workflows/` : `build_apk.yml`, `cognition-tests.yml`,
    `release-apk.yml`
  - `JOURNAL_DE_BORD.md` : ce fichier, à la racine

### Téléphone

Dossier : `/storage/emulated/0/Download/Sauvegarde_pour_Laya/Cahier_des_charges/`

- `memoire/` : `LayaOmni_Architecture_Cognitive_v0.1.md`,
  `LayaOmni_Architecture_Cognitive_v0.2.md`, `Sources/`
- `memoire/Sources/` : PDF/EPUB originaux, copies allégées de
  Cognitive_Neuroscience, analyses et inventaires `.txt`,
  `loterre_memoire_complet.json`, `test_compression_v5/` (images PNG),
  `txt/` (les 7 sources en texte)
- `Navigation/` : `LayaOmni_Charte_Capacite_Navigation_v0.1.md`, `Cartes/`
  (vide au 13 décembre 2026)
- `BDDs/` : `annuaire_rom.db`, `cognition_ref.db`, `lexicon_fr.db`,
  `medical_fts.db` (372,3 Mo au total)
- `Keys/` : 6 fichiers de clés. **Ne jamais les lire, les copier ni les
  synchroniser en clair, nulle part.**
- Total du dossier hors `Keys/` : 3 043 522 247 octets au 13 décembre 2026.

Autres emplacements téléphone : `~/dropbox-html/` dans Termux (les deux plans
directeurs `.html` téléchargés depuis Dropbox) et `Download/` (copies des
fichiers échangés avec Muse).

### Dropbox

Accès par rclone dans Termux, remote `dropbox:`.

- Quota vérifié le 13 décembre 2026 : **2 Gio au total**, presque vide.
  Livres originaux (551 Mo) + BDDs (372 Mo) = 0,86 Gio, ça tient. Les cinq
  copies allégées (1,94 Gio) ne tiennent pas en plus : elles restent sur le
  téléphone.
- Ancien emplacement : `dropbox:LayaOmni_Audit_Cognitif/01_Architecture/`
  (deux plans `.html` originaux, Architecture v0.2, Charte). Les plans
  directeurs Markdown n'y sont pas, contrairement à ce qui avait été
  rapporté : vérifié par inventaire rclone le 13 décembre 2026.
- Emplacement cible, en cours de mise en place par `sync-layaomni.sh` :
  `dropbox:Cahier_des_charges/` même arborescence que téléphone et GitHub,
  plus `dropbox:JOURNAL_DE_BORD.md` et `dropbox:LayaOmni-main-dernier.zip`
  (instantané du code). Horodatages Dropbox en UTC, téléphone en heure de
  Paris : ne pas comparer les dates telles quelles.

## 3. Branches : état au 13 décembre 2026 et décision

Trois branches existent. Audit fait le 13 décembre 2026 :

| Branche | Dernier commit | État |
|---|---|---|
| `main` | `0f30b103a0d8` (13 déc. 2026) | **Version de référence**, après fusion de la branche audit (pull request n° 2) |
| `cognitive-foundation-v1` | `529b844e8b2d` (10 déc. 2026) | Supprimée le 13 déc. 2026, contenu repris et étendu dans `main` |
| `cognitive-memory-audit-v1` | `e01d5b909f30` (13 déc. 2026) | Fusionnée dans `main`, puis supprimée le 13 déc. 2026 |

Faits vérifiés :

- `cognitive-memory-audit-v1` descend de `main` : le commit de tête de
  `main` figure dans son historique (962 commits scannés).
- Le document de `cognitive-foundation-v1` existe dans
  `cognitive-memory-audit-v1` en version reprise et étendue (45 916 octets,
  début identique, ancienne section 12 remplacée par une feuille de route).
  Son contenu n'est donc pas perdu, même si le commit `529b844e8b2d` n'est pas
  un ancêtre de la branche audit.
- Dernier commit de la version aboutie au moment de l'audit :
  `83a4dccf24ed33fb227dfc000ecbc29d11d93b87`, « docs: add cognitive memory
  and navigation master plans v0.1 », 13 décembre 2026 à 14 h 08.
  **Ne pas perdre ce commit ni ceux qui le précèdent.** Il est bien présent
  dans l'historique de `main` après fusion, vérifié le 13 décembre 2026.

Décision de Kal, 13 décembre 2026 : **la version la plus aboutie devient le
véritable `main`, et on supprime les branches en trop.** Une seule branche de
référence : `main`.

Exécution, 13 décembre 2026 :

1. Journal de bord ajouté à la racine de la branche audit
   (commit `e01d5b909f304a385aaf54d8d60d130b0fe87a81`), README mis à jour
   pour y renvoyer.
2. Pull request n° 2 créée, `cognitive-memory-audit-v1` vers `main`
   (790 commits, 163 fichiers), puis fusionnée. Commit de fusion sur
   `main` : `0f30b103a0d891c966ab06f4e63a0a87b44d6d99`.
3. Vérifié après fusion : `main` contient `e01d5b909f30`, `83a4dccf24ed`
   et tout l'historique audit ; racine avec `JOURNAL_DE_BORD.md`, `app/`,
   `cognition-core/`, `safety-core/`, `docs/`.
4. Kal a supprimé `cognitive-memory-audit-v1` et
   `cognitive-foundation-v1` dans l'interface GitHub. Vérifié ensuite par
   Muse : il ne reste qu'une seule branche, `main`, à
   `6f6fd82a3f9f628fcc9ef37bbfbbf50cc599677c` au moment de la vérification.

## 4. Documents : emplacements et empreintes vérifiées

Empreintes SHA-256 vérifiées le 13 décembre 2026 :

| Document | Téléphone | GitHub | Dropbox | SHA-256 |
|---|---|---|---|---|
| Architecture cognitive v0.2 `.md` | oui | oui | oui | `9a3a3ac6be2d65c2ee1f0b56ec1e4a3fb6e9a5a75e6d63317a1eac70d28cad8e` |
| Charte navigation v0.1 `.md` | oui | oui | oui | `4b64a12e36ba363c266d3ff58e2c8cfc35ac46f18f0a46b239653de551907b97` |
| Architecture cognitive v0.1 `.md` | oui | oui | à synchroniser | `deaa9b379a949485c266cb89ad682bcea2af3e7a109e851666c08c197d5ddfb0` (26 194 octets) |
| Plan directeur mémoire v0.1 `.md` | à synchroniser | oui | à synchroniser | `2bdfd6889053cca42986e8111acf6572deb53ca0dcaf5265d13bfb01de7a0ffe` |
| Plan directeur navigation v0.1 `.md` | à synchroniser | oui | à synchroniser | `b7cf121b9278ca588a9c20db73e82d8a7eb9736c9ffb4c65f0ef65090e5bbc04` |
| Plan directeur mémoire v0.1 `.html` | oui (Termux) | non, par décision | oui, original | `f196b482fe353902a00650ed692301b227977bcdd288f2bf527e68447976959e` |
| Plan directeur navigation v0.1 `.html` | oui (Termux) | non, par décision | oui, original | `d1ff82b57796673d087cdfbf2ef579957ab1bd655440ea1b966da37cd8a970ed` |
| Sources `txt/` (7 fichiers) | oui | 5 sur 7 dans `Cahier_des_charges/`, 2 gros fichiers à pousser depuis Termux | à synchroniser | empreintes téléphone = GitHub vérifiées sur les 5 copiés |
| `loterre_memoire_complet.json` | oui | ancien emplacement, à pousser dans `Cahier_des_charges/` depuis Termux | à synchroniser | 8 597 310 octets, empreinte téléphone `f97cb7f3...` |
| Sources PDF/EPUB et copies allégées | oui | non | non | 2 635,9 Mo au total, voir section 5 |
| Analyses et inventaires `.txt` | oui | oui | à synchroniser | reçus en zip le 13 déc., manifeste vérifié, 24 fichiers sans écart |
| Images de test `test_compression_v5/` | oui | non | à synchroniser | PNG dans `memoire/Sources/` du téléphone |
| Scripts Termux `.sh` | oui | oui, `Cahier_des_charges/scripts/` | à synchroniser | aucun secret en clair ; références de branche mises à jour vers `main` |
| BDDs | oui | non | à faire | 372,3 Mo, voir section 5 |
| Keys | oui | jamais | jamais | ne pas lire, ne pas copier |

Les deux plans directeurs Markdown sont des transcriptions des `.html`
Dropbox, réalisées le 13 décembre 2026 sans modification du contenu (seule
correction : astérisques de A\*, D\* Lite et RRT\* échappés, l'export Dropbox
ayant transformé « A\* … D\* » en italique). Chaque fichier Markdown porte un
en-tête de provenance avec le nom et l'empreinte du `.html` source.

## 5. Règles de synchronisation décidées par Kal

Décisions du 13 décembre 2026 :

- **Documents `.md` du cahier des charges** : identiques aux trois endroits
  (téléphone, GitHub, Dropbox), vérifiés par empreinte SHA-256.
- **Sources texte et JSON** : téléphone et GitHub, Dropbox à ajouter.
- **PDF** : ils restent sur le téléphone pour l'instant, sauf si on peut
  réduire leur taille. `Cognitive_Neuroscience.pdf` fait 434,7 Mo et ses cinq
  copies allégées font encore 405,9 à 423,5 Mo chacune. GitHub refuse les
  fichiers de plus de 100 Mo : les PDF ne vont pas sur GitHub.
- **BDDs** : téléphone et Dropbox. Pas sur GitHub. Attention,
  `medical_fts.db` (241,9 Mo) est sensible : dossier Dropbox privé, et
  chiffrement à envisager.
- **Keys** : téléphone uniquement, jamais en clair ailleurs.
- **Même structure partout** : `Cahier_des_charges/` identique sur
  téléphone, GitHub et Dropbox (`memoire/`, `Navigation/`, `BDDs/`,
  `Keys/`, `scripts/`). Dans GitHub et Dropbox, `Keys/` ne contient qu'un
  README disant que les clés restent sur le téléphone ; `BDDs/` idem pour
  l'emplacement des bases.
- **GitHub fait foi** : le codage de Muse sur GitHub `main` est la
  référence. Tests et bricolages Termux sont sauvegardés dans une branche
  `bricolage-<date>` par le script de synchronisation, jamais écrasés en
  silence.
- **Script de fin de développement** : `Cahier_des_charges/scripts/sync-layaomni.sh`,
  alias `sync-laya` dans Termux. Il normalise les noms de fichiers
  (espaces remplacés par `_`), récupère `main`, copie vers le téléphone
  (Keys préservé), puis sauvegarde téléphone vers Dropbox sans les clés et
  sans les copies allégées, dépose un instantané zip du code et vérifie
  les empreintes Markdown.
- **Noms de fichiers propres** : aucun espace, documentation en `.md`
  propre, jamais de documentation en `.txt`. Muse dépose la documentation
  directement dans GitHub ou Dropbox, plus de fichiers à télécharger dans
  la discussion.
- **Journal de bord** : mis à jour à chaque arrêt du développement, puis
  synchronisé aux trois endroits.

## 6. Plan de développement décidé par Kal le 13 décembre 2026

1. **Nettoyer tous les fichiers sources** : dégraissage PDF en v6,
   vérification fidélité/doublons des textes extraits, structure unique
   synchronisée téléphone/GitHub/Dropbox.
2. **Constituer la ou les BDD** selon la mémoire hybride (section 5 du
   journal, Architecture v0.2 section 8), en regardant le code de LayaOmni
   et ses écrans (screens). La structure doit s'adapter au but final :
   robot humanoïde qui apprend, comprend, analyse, évolue, et gardera sa
   structure bien après la mort de Kal (Architecture v0.2, sections 1,
   2.10, 19 : Charte fondamentale de continuité, valeurs conservées
   au-delà de sa vie, évolution intellectuelle sans abandon des valeurs).
3. **Développer LayaOmni** selon les cahiers des charges et la vision du
   projet de Kal.

## 7. Reste à faire, dans l'ordre

1. Installer l'alias `sync-laya` dans Termux et lancer
   `sync-layaomni.sh` une première fois : téléphone et Dropbox passent à
   la structure unique, BDDs et livres originaux sauvegardés dans Dropbox.
2. Pousser depuis le clone Termux les deux gros fichiers que le connecteur
   Muse refuse (413) : `The_Oxford_Handbook_of_Human_Memory.txt` et
   `loterre_memoire_complet.json` dans `Cahier_des_charges/memoire/Sources/`.
3. Supprimer l'ancien `docs/architecture/` de GitHub une fois le point 2
   vérifié, pour ne garder que `Cahier_des_charges/`.
4. Identifier le contrôle automatique en échec (« Check status » rouge
   0/1 sur `main`).
5. Dégraisser `Cognitive_Neuroscience.pdf` en v6 : 881 images, 398,7 Mo,
   dont 829 images sans perte pour 390,7 Mo (inventaire v5). Remplacer par
   JPEG qualité 80 plafonné à 200 ppi, test d'abord sur les pages 608,
   629, 630, 799 et 1288. Script `degraisser_pdf.sh` à créer dans
   `Cahier_des_charges/scripts/`.
6. Refaire/optimiser les BDD selon la mémoire hybride choisie :
   Architecture v0.2 section 8 (relationnel transactionnel, graphe,
   lexical, sémantique/vectoriel, documentaire, provenance/versionnement,
   index reconstructibles), rappel hybride de
   `docs/COGNITIVE_RETRIEVAL_AND_LOTERRE_IMPORT_V1.md` (cosinus, lexical,
   conceptuel, mode dégradé), défauts listés dans
   `docs/COGNITIVE_MEMORY_AUDIT_V1.md`. D'abord inventaire et audit des
   schémas des 4 BDD actuelles, avant toute reconstruction.
7. Vérification finale : inventaire et empreintes aux trois endroits,
   fichier par fichier, et mise à jour de ce journal.

## 8. Historique des sessions

### 13 décembre 2026

- Discussion LayaOmni recréée dans Muse, l'ancienne ayant été perdue.
- Accès GitHub rétabli : le dépôt `LayaOmni` n'était pas sélectionné dans les
  autorisations de l'application Meta Muse AI (erreur 404), Kal l'a ajouté,
  accès vérifié par lecture.
- Comparaison GitHub/Dropbox : les deux `.md` de référence sont identiques
  des deux côtés, empreintes vérifiées. Dropbox ne contenait que 4 fichiers.
- Les deux plans directeurs `.html` de Dropbox ont été examinés, convertis en
  Markdown, committés sur `cognitive-memory-audit-v1`
  (commit `83a4dccf24ed`), relus et vérifiés sur GitHub, puis copiés dans
  Dropbox par Kal en rclone.
- Inventaire du dossier téléphone `Cahier_des_charges` relevé par Kal.
- Audit des trois branches : `cognitive-memory-audit-v1` est la version la
  plus aboutie et descend de `main`.
- Décisions de Kal : `main` doit devenir la version aboutie, suppression des
  branches en trop, synchronisation téléphone/GitHub/Dropbox avec la même
  structure, PDF sur le téléphone pour l'instant, BDDs téléphone et Dropbox,
  journal de bord à jour à chaque arrêt.
- Journal de bord créé à la racine, README mis à jour pour y renvoyer
  (commit `e01d5b909f30` sur la branche audit).
- Pull request n° 2 fusionnée : `main` est maintenant la version la plus
  aboutie, commit de fusion `0f30b103a0d8`, présence des commits
  `e01d5b909f30` et `83a4dccf24ed` vérifiée dans `main`.
- Kal a supprimé les deux branches en trop dans l'interface GitHub ;
  vérification par Muse : seule `main` subsiste.
- Point repéré sur la capture de Kal : « Check status » en rouge, 0/1, sur
  `main`. Un contrôle automatique échoue, à identifier (Muse n'a pas accès
  aux résultats des checks par le connecteur, erreur 403).
- Structure unique décidée et commencée : `Cahier_des_charges/` créé sur
  `main` (commits `012d589986d3`, `27041ff49b1b`, `c1e2bed8f7c1`,
  `f6d29c765ad0`) avec documents, analyses, 5 sources texte sur 7, scripts
  et README d'emplacement Keys/BDDs/livres/scripts.
- Kal a envoyé un zip des `.md`, `.txt`, JSON et scripts du téléphone avec
  manifeste : 24 fichiers, empreintes toutes conformes, aucun fichier de
  `Keys/`. Le téléphone était le plus abouti pour les analyses, les
  scripts et l'Architecture v0.1 ; GitHub pour les plans directeurs et le
  code. Tout est unifié dans `Cahier_des_charges/` sur `main`.
- Dropbox vérifié : 2 Gio au total, plans directeurs Markdown absents,
  horodatages en UTC.
- `sync-layaomni.sh` créé : GitHub fait foi, alias `sync-laya`, noms sans
  espaces, documentation `.md` propre déposée directement dans GitHub ou
  Dropbox, plus de téléchargement de fichiers dans la discussion.

## 9. Reprise rapide pour Muse

Si tu reprends ce projet sans contexte :

1. Lis ce journal en entier.
2. Vérifie l'état réel avant d'affirmer quoi que ce soit : branches et
   derniers commits sur GitHub, inventaire Dropbox par rclone via Kal,
   inventaire téléphone via Kal. Les dates et empreintes ci-dessus sont un
   état au 13 décembre 2026, pas une vérité permanente.
3. Ne touche jamais au dossier `Keys/` du téléphone.
4. Ne perds aucun commit : avant toute fusion ou suppression de branche,
   note les SHA de tête et vérifie après coup que `main` les contient.
5. À la fin de la session, mets ce journal à jour et synchronise-le aux
   trois endroits.
