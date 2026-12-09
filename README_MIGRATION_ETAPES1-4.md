# LayaOmni — Migration Étapes 1 à 4 (+ correctif critique de démarrage)

Date : 2026-12-09. Archive : projet complet patché (Étapes 1, 2, 3, 4).
Build : via GitHub Actions (`gradle assembleDebug`). **Le build Gradle complet
n'a pas été exécuté dans l'environnement de préparation (pas de JDK / Android SDK).**
Les vérifications faites ici sont : références croisées `vault.*` / `storageGuard.*`
(aucune méthode manquante), `defaults.json` valide (33 clés), équilibre
accolades/parenthèses des fichiers réécrits, suppression des écritures en clair
et du `fallbackToDestructiveMigration()`.

---

## 0. Correctif critique du crash au démarrage

Symptôme : l'APK compilait, mais l'application crashait immédiatement au
lancement (« LayaOmni s'arrête systématiquement »), sans même créer
`System/laya_debug.log`, même après suppression de `Download/LayaOmni` et
réinstallation à neuf.

### Ce qui a été changé

- **`LayaApplication.kt`** : `Thread.setDefaultUncaughtExceptionHandler` est
  installé **tout en haut** de `onCreate()`, avant `PDFBoxResourceLoader` et
  avant `AppContainer`. Toute exception synchrone du conteneur est consignée
  dans `filesDir/crash_boot.txt` (repli de diagnostic, voir §1) avant que
  le handler précédent ne soit appelé. `PDFBoxResourceLoader.init` et
  `WorkManager.cancelAllWork()` sont isolés par `runCatching`.
  `onTrimMemory` ne touche plus au conteneur s'il n'est pas initialisé.
- **`SecretVault.kt`** : `init` entièrement blindé (`runCatching` par étape :
  paramètres, puis import des clés). Un Keystore indisponible ou un fichier
  de clé illisible ne fait plus crasher le démarrage : le coffre démarre
  en mode dégradé (vide) au lieu de mourir dans `AppContainer()`.
  `putSecret` / `deleteSecret` / `importLegacySecretsIfPresent` sont
  également isolés par `runCatching`.
- **`StorageGuard.secureWipe()`** : plus aucun `RandomAccessFile("rw")` —
  sur un stockage `media_rw` sans `MANAGE_EXTERNAL_STORAGE`, l'ouverture
  en écriture pouvait lever et faire crasher le démarrage. L'effacement
  est désormais un simple `delete()` (le secret ne survit que chiffré
  dans le coffre Keystore).
- **`LayaSettingsStore`** : `@Serializable` / `kotlinx.serialization`
  remplacés par `org.json.JSONObject` natif Android (lecture + écriture).
  Aucune `SerializationException` possible au démarrage. Un JSON invalide
  (édition manuelle en cours) n'est jamais écrasé : cache ou défauts
  de l'asset sont servis en repli.
- **`AppContainer.kt`** : chaque étape du démarrage en arrière-plan
  (`cleanOrphanedTempFiles`, seeder, `syncSkillsFromDisk`, import emploi,
  profil carrière, log de boot) est isolée par `runCatching`.

### Comment diagnostiquer si ça crashe encore

Lire `Android/data/com.bennoura.laya/files/crash_boot.txt` (c'est le seul
fichier de diagnostic dans le stockage privé, et uniquement en cas de
crash précoce) ou `Download/LayaOmni/System/laya_debug.log` une fois
l'application démarrée.

---

## 1. Règle stricte : zéro fichier dans `Android/data/` (tout dans `Download/LayaOmni/`)

- `StorageGuard.rootDir()` retourne **toujours**
  `/storage/emulated/0/Download/LayaOmni/` et ne crée **aucun** dossier
  tant que `MANAGE_EXTERNAL_STORAGE` n'est pas accordée. L'ancien repli
  `getExternalFilesDir()` est supprimé.
- **Tant que la permission n'est pas accordée, rien n'est écrit :**
  `StorageGuard` ne crée aucun dossier, `LayaSettingsStore` garde les
  paramètres **en RAM uniquement** (initialisés depuis l'asset, et
  persistés dès que la permission arrive — seuls les réglages modifiés
  par l'utilisateur sont persistés, jamais les seuls défauts de l'asset),
  `LayaDatabase` utilise une **base Room en mémoire**. Dès que la
  permission est accordée (bannière déjà présente dans `MainActivity`,
  `refreshOnResume()` détecte le changement), tout s'écrit exclusivement
  dans `Download/LayaOmni/`.
- `LayaLogger` n'écrit rien sans stockage prêt.
- Exceptions **imposées par Android** (pas des fichiers utilisateur) :
  Keystore + SharedPreferences chiffrées du coffre (`laya_vault_enc`),
  et `filesDir/crash_boot.txt` (diagnostic de crash précoce uniquement).
- Exceptions connues, **à traiter à l'Étape 5** (matériel / Local LLM) :
  `LocalGemmaEngine` utilise `cacheDir` comme repli de cache LiteRT,
  `HardwareProfiler` crée `filesDir/npu_libs/`. `WavAudioRecorder`
  utilise encore `RandomAccessFile("rw")` pour ses propres fichiers WAV
  (pas des secrets). `DynamicModelDiscovery` et `MedicalAkinatorEngine`
  contiennent encore des chemins de repli en dur (lecture seule).

---

## 2. Étapes 1-2 (rappel)

- **Étape 1 — Secrets** : le coffre AndroidKeystore AES-GCM est la seule
  source des clés à l'exécution. Plus aucun getter ne lit `Keys/` ou
  `config_laya.txt` en clair. Au premier lancement, les clés de `Keys/`
  et les 18 clés de `config_laya.txt` sont chiffrées puis les fichiers
  en clair sont effacés (écrasement + suppression). `syncToConfigTxt()`
  n'exporte plus rien en clair. Toutes les méthodes publiques existantes
  gardent leur signature.
- **Étape 2 — Stockage & Config** : trois espaces stricts — **Système**
  `LayaOmni/System/` (paramètres, prompts, logs), **Sandbox**
  `LayaOmni/Sandbox/` (+ `Sandbox/Staging/`), **Connaissances**
  `LayaOmni/Memoire/`. `LayaSettings.kt` (JSON, relu à chaud),
  `assets/laya/config/defaults.json` (source unique des défauts),
  `assets/laya/prompts/persona.md` (persona externalisé).

---

## 3. Étape 3 — Compétences & Sécurité (Option A, validée)

**Décision validée par l'utilisateur : Option A** — le statut d'une
compétence vit dans un **manifeste JSON** dans `Sandbox/Staging/<id>/`,
pas dans une colonne Room. Les compétences restent portables (un dossier
+ son manifeste suffisent) et les migrations Room restent groupées
dans l'Étape 4.

### Fichiers créés

- `core/security/SsrfUrlValidator.kt` — validateur anti-SSRF central.
- `skills/core/SkillStaging.kt` — `SkillKind` (`NATIVE` / `WORKFLOW` /
  `CONNECTOR` / `PROMPT_ONLY`), `SkillStatus` (`DRAFT` / `STAGED` /
  `VALIDATION_FAILED` / `APPROVED` / `REJECTED` / `QUARANTINED`),
  `SkillManifest` (id, nom, domaine, description, type, statut, version,
  provenance, dates, erreurs de validation) et `SkillStagingStore`
  (lecture/écriture des manifestes, déplacement staging → production).

### Ce qui a changé

- **`DynamicSkillFactory.kt`** :
  - `createSkillFromIntent()` et `modifySkillFromIntent()` écrivent
    dans `Sandbox/Staging/<id>/` (SKILL.md + mcp_connector.json +
    manifest.json) et **ne touchent plus à Room**. Une modification crée
    toujours une nouvelle version en staging, jamais en production.
  - `syncSkillsFromDisk()` ne met **plus** en Room un dossier déposé
    dans `Skills/` : il le **déplace en staging** (DRAFT, ou
    VALIDATION_FAILED si la validation échoue). Les compétences déjà
    en Room avant l'Étape 3 sont « grand-père » : elles reçoivent un
    manifeste APPROVED en production, sans changer de comportement.
  - `approveSkill(id)` : seul chemin vers la production — re-validation,
    déplacement staging → `Skills/`, puis upsert Room.
  - `rejectSkill(id, raison)` : refuse l'activation en gardant la trace
    en staging (statut REJECTED). `deleteStagedSkill(id)` : suppression
    définitive du staging. `listStagedSkills()` / `getStagedSkill(id)`
    alimentent l'écran d'approbation.
  - Validation technique avant approbation : identifiant valide, nom /
    description présents, **aucun secret** dans SKILL.md (regex
    `api_key`, `sk-…`, `Bearer`, `password`, `token`), types d'étapes
    limités à ceux implémentés (`ALLOWED_WORKFLOW_STEP_TYPES` dans
    `SkillContracts.kt`), URLs des étapes HTTP/RSS validées par
    l'anti-SSRF, `GITHUB_API` en endpoint relatif uniquement.
- **`SkillRegistry`** :
  - Verrou d'approbation dans `executeSkillById()` (donc aussi pour
    `routeAndExecute()`) : une compétence dynamique avec workflow n'est
    exécutable que si son manifeste de production est APPROVED, ou si
    c'est un connecteur livré avec l'application, ou si c'est un héritage
    pré-Étape 3 sans manifeste. Sinon : erreur explicite renvoyant vers
    l'écran Assistant. Les compétences natives et les prompt-only sans
    workflow ne sont pas concernées.
  - Anti-SSRF à l'exécution (`HTTP_GET`, `HTTP_POST_JSON`, `RSS_FEED`) :
    validation de l'URL (y compris l'URL fournie par l'utilisateur pour
    RSS), client HTTP **sans suivi automatique des redirections**,
    chaque `Location` re-validée (5 redirections max). `GITHUB_API`
    inchangé (URL fixe `https://api.github.com/`).
  - `SQLITE_READ` : plus de chemin en dur, le chemin médical vient
    des paramètres (`getMedicalDbPath()`), erreur claire si absent.
- **Anti-SSRF configuré** (`defaults.json` / `laya_settings.json`,
  jamais en dur) : `allowedSkillHosts` (par défaut :
  `export.arxiv.org`, `api.github.com`, `en.wikipedia.org`,
  `api.open-meteo.com`), `allowHttpForSkills: false`,
  `allowPrivateNetworkForSkills: false`. Le validateur exige `https`,
  un hôte dans l'allowlist (exact ou sous-domaine), résout le DNS et
  bloque loopback, lien-local, site-local, multicast, réservé, CGNAT
  (100.64/10) et métadonnées cloud (169.254/16). Les IP littérales sont
  rejetées. Pour autoriser un nouvel hôte, ajoute-le dans
  `System/laya_settings.json` (relu à chaud).
- **`SkillCatalogSeeder`** : les 4 connecteurs livrés
  (`conn_github_explorer`, `conn_rss_reader`, `conn_rest_json`,
  `conn_memory_fts`) sont approuvés par construction (code livré, workflows
  fixes) et reçoivent un manifeste APPROVED quand le stockage est prêt.
- **`LayaViewModel`** : nouveau `stagedSkills` (StateFlow),
  `refreshStagedSkills()`, `approveStagedSkill()`, `rejectStagedSkill()`,
  `deleteStagedSkill()`. Les messages du chat ne disent plus jamais
  « créé et activé » : un outil forgé est annoncé **en staging, en
  attente d'approbation**. `deleteDynamicSkill()` supprime aussi le
  dossier de production.
- **`AssistantScreen`** : section « En staging — approbation requise »
  dans la modale Outils, avec boutons **Approuver / Rejeter /
  Supprimer** par compétence, et affichage des erreurs de validation.

### Premier lancement après mise à jour

Les compétences dynamiques existantes continuent de fonctionner
(manifeste APPROVED écrit automatiquement). Tout nouveau dossier déposé
dans `Skills/` arrive en staging et doit être approuvé dans
Assistant → Outils.

---

## 4. Étape 4 — Base de données & Mémoire

### `LayaDatabase.kt`

- `fallbackToDestructiveMigration()` est **supprimé**. Version de la base
  : **3 → 4**, avec des migrations Room enregistrées :
  `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`.
- Le schéma des entités n'a pas changé entre les versions 1 et 4
  (aucun schéma livré, aucune migration écrite jusque-là) : les migrations
  sont des transitions de version sans modification de structure. Room
  vérifie le schéma résultant après chaque migration — une base ancienne
  incompatible échoue proprement au lieu d'être détruite.
- **Sauvegarde préalable** : avant chaque ouverture par Room (quand le
  stockage est prêt), la base est copiée dans
  `Download/LayaOmni/Memoire/backups/laya_unified_v<version>_<date>.db`
  (+ `-wal` / `-shm`), avec rétention des 5 plus récentes.
- **Zéro `Android/data/`** : sans `MANAGE_EXTERNAL_STORAGE`, Room utilise
  une base **en mémoire**. La migration automatique sans perte depuis
  `/data/data/.../databases/laya_unified.db` vers
  `Download/LayaOmni/Memoire/` est conservée (quand le stockage est prêt).
- Toute future évolution de schéma devra ajouter une migration avec ses
  `ALTER TABLE` / `CREATE TABLE` explicites (et une nouvelle version).

### `CognitiveMemoryVault.kt` — `deleteTrace()`

Avant, la suppression d'une trace effaçait la ligne FTS sans laisser
aucune trace dans `memoire_journal.md` : base et journal divergeaient
silencieusement. Désormais `deleteTrace()` lit d'abord la trace
(identifiant, domaine, contenu), la supprime, puis **ajoute une entrée
`[SUPPRIMÉ]` au journal** (même format que le changement de statut de
`toggleStatus()`). Le journal reste un historique en ajout seul : on
n'y réécrit pas le passé, on y consigne la suppression.

---

## Fichiers modifiés / créés (Étapes 1-4)

**Modifiés :** `LayaApplication.kt`, `core/di/AppContainer.kt`,
`core/security/SecretVault.kt`, `core/storage/StorageGuard.kt`,
`core/storage/LayaSettings.kt`, `core/storage/LayaLogger.kt`,
`core/db/LayaDatabase.kt`, `core/db/CognitiveMemoryVault.kt`,
`skills/core/DynamicSkillFactory.kt`, `skills/core/SkillContracts.kt`,
`skills/core/SkillCatalogSeeder.kt`, `ui/LayaViewModel.kt`,
`ui/screens/AssistantScreen.kt`, `ui/screens/SettingsScreen.kt`,
`skills/outlook/OutlookImapEngine.kt`,
`skills/nativeimpl/AdvancedUtilitySkills.kt`,
`assets/laya/config/defaults.json`.

**Créés :** `core/security/SsrfUrlValidator.kt`,
`skills/core/SkillStaging.kt`, `assets/laya/prompts/persona.md`,
`README_MIGRATION_ETAPES1-4.md` (ce fichier).

## Étapes restantes

- **Étape 5** : `HardwareProfiler.kt` / `LocalGemmaEngine.kt` 100 %
  dynamiques, zéro tâche de fond (incl. `npu_libs` et le cache LiteRT
  hors `Android/data/`).
- **Étape 6** : `UnifiedAiRouter.kt` / `LayaViewModel.kt`, pipeline
  algorithmique d'abord.
