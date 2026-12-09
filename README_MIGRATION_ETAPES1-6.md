# LayaOmni — Migration Étapes 1 à 6 (+ auto-restauration)

Date : 2026-12-09. Archive : projet complet patché (Étapes 1 à 6),
+ extraction du module Emploi / Carrière / Outlook IMAP (§7, base Room v5),
+ **correction `MathCalc` et pipeline sémantique 100 % langage naturel,
zéro mot-clé (§8, base Room v6)**.
Build : via GitHub Actions (`gradle assembleDebug`). **Le build Gradle complet
n'a pas été exécuté dans l'environnement de préparation (pas de JDK / Android SDK).**
Vérifications faites ici : références croisées (aucune méthode manquante,
aucune référence aux symboles supprimés), `defaults.json` valide (34 clés),
équilibre accolades/parenthèses des fichiers réécrits, suppression de
WorkManager / `JobRadarWorker`, suppression des plafonds fixes (5 images,
paliers RAM/SoC), aucun fichier `.py` / `.sh` dans l'archive
(100 % Kotlin natif).

---

## 0. Auto-restauration permanente depuis `Download/Sauvegarde_pour_Laya/`

**Règle absolue : le dossier source est en LECTURE SEULE — jamais modifié,
jamais effacé.** L'effacement sécurisé ne s'applique qu'aux fichiers déposés
temporairement dans `Download/LayaOmni/Keys/` ou `Download/LayaOmni/config_laya.txt`.

`core/storage/BackupRestore.kt`, déclenché à chaque démarrage (dans
`AppContainer`) et à chaque reprise avec permission
(dans `LayaViewModel.refreshOnResume()`) — idempotent, donc sans risque
à chaque lancement :

1. **Base médicale** : si `Sauvegarde_pour_Laya/medical_fts.db` existe et que
   `Download/LayaOmni/Memoire/medical_fts.db` manque, copie. Le chemin par
   défaut est désormais `Download/LayaOmni/Memoire/medical_fts.db`
   (`defaults.json` → `medicalDbPath`).
2. **Clés API & Config** : `SecretVault.importFromBackupDir()` lit
   `config_laya.txt` et `Keys/` de la sauvegarde, chiffre les clés dans le
   coffre **sans jamais écraser une clé existante** (les multi-clés HF et
   Gemini sont fusionnées par union, sans doublon ; les paramètres non
   secrets ne sont complétés que s'ils sont encore vides). Cas spécial
   **Gemini** : fichier sans extension (`Gemini`), `Gemini.txt`, ou dossier
   `Gemini/` contenant plusieurs clés — tous pris en charge. Les fichiers
   `Agnes.txt`, `groq.txt`, `openrouter.txt`, `hf.txt`, `horde.txt`,
   `pollinations.txt`, `cf.txt`, `fal.txt`, `segmind.txt` sont importés
   comme avant.

> **Extraction du module Emploi (§7)** : le corpus carrière et
> `suivi_candidatures.csv` ne sont **plus** restaurés — ils appartiennent
> à l'application Emploi séparée. La sauvegarde reste en lecture seule.

Une réinstallation à neuf est donc immédiatement prête ; un élément supprimé
ensuite est restauré au lancement suivant.

---

## 1. Correctif critique du crash au démarrage (Étapes 1-2)

- `LayaApplication` : handler de crash installé tout en haut de `onCreate()`,
  avant `AppContainer`, avec repli `filesDir/crash_boot.txt`.
- `SecretVault.init` blindé par `runCatching` ; `secureWipe()` sans
  `RandomAccessFile("rw")` ; `LayaSettingsStore` en `org.json.JSONObject`
  natif (plus de `SerializationException`).
- **Zéro fichier dans `Android/data/`** : tant que `MANAGE_EXTERNAL_STORAGE`
  n'est pas accordée, rien n'est écrit (paramètres en RAM, base Room en
  mémoire) ; ensuite, tout dans `Download/LayaOmni/`. Exceptions imposées
  par Android : Keystore + SharedPreferences chiffrées, `crash_boot.txt`.
  Le cache LiteRT utilise le dossier du modèle, sinon `Download/LayaOmni/Temp/`
  (le `cacheDir` Android n'est plus qu'un dernier repli si le stockage
  n'est pas prêt) ; les binaires NPU sont dans `System/npu_libs/`.

## 2. Étapes 1-2 (rappel)

- **Étape 1 — Secrets** : coffre AndroidKeystore AES-GCM, seule source des
  clés à l'exécution ; import puis effacement des fichiers en clair de
  `Keys/` et `config_laya.txt`.
- **Étape 2 — Stockage & Config** : trois espaces stricts — **Système**
  `LayaOmni/System/`, **Sandbox** `LayaOmni/Sandbox/` (+ `Sandbox/Staging/`),
  **Connaissances** `LayaOmni/Memoire/` ; `LayaSettings` JSON relu à chaud,
  `assets/laya/config/defaults.json`, `assets/laya/prompts/persona.md`.

## 3. Étape 3 — Compétences & Sécurité (Option A)

- Tout outil généré ou déposé arrive dans `Sandbox/Staging/<id>/` avec un
  manifeste JSON (statut, version, provenance, type `NATIVE` / `WORKFLOW` /
  `CONNECTOR` / `PROMPT_ONLY`). Validation technique, approbation explicite
  dans Assistant → Outils, verrou d'exécution dans `SkillRegistry`.
- Anti-SSRF central (`SsrfUrlValidator`) piloté par `allowedSkillHosts`
  dans `defaults.json` / `laya_settings.json` (https obligatoire, DNS
  résolu, IP privées / localhost / métadonnées cloud bloquées, redirections
  re-validées).

## 4. Étape 4 — Base de données & Mémoire

- `fallbackToDestructiveMigration()` supprimé, base version 4 avec vraies
  migrations Room, **sauvegarde préalable** dans `Memoire/backups/`
  (5 dernières conservées). `deleteTrace()` consigne `[SUPPRIMÉ]` dans
  `memoire_journal.md`.
- **Base version 5** depuis l'extraction du module Emploi (§7) :
  `MIGRATION_4_5` supprime les tables `jobs`, `career_profile` et
  `mail_events` ainsi que les 7 compétences du module dans `skills`.

---

## 5. Étape 5 — Matériel 100 % dynamique & zéro tâche de fond

### Capacité calculée, plus aucun plafond fixe

- **`HardwareProfiler.computeCapacity(modèle, backend, config)`** remplace
  tous les paliers : `DynamicCapacity(maxTokens, maxPromptChars, maxImages,
  autoUnloadSec, thermalDerate, kvBytesPerToken, ramBudgetMb, backend,
  reason)`. Formules documentées dans le code :
  - `thermalDerate = 1 - 0.18 × niveau thermique` (0..5, Android), borné
    à [0.1, 1.0] ;
  - cache KV estimé à ~2 octets par Mo de poids + 2 Ko de plancher par
    token, budget KV = 40 % de la RAM libre ;
  - vision : chaque image coûte ~10 % de la taille du modèle + 32 Mo,
    budget vision = 30 % de la RAM libre — **le nombre d'images n'est
    plus plafonné à 5**, il suit la RAM, le modèle et la température ;
  - déchargement plus tôt quand ça chauffe (`autoUnloadSec × derate`).
- **`LocalGemmaEngine`** : `maxNumImages` et `maxNumTokens` de LiteRT-LM
  viennent de la capacité (la signature du moteur chargé suit la capacité,
  donc un changement de RAM/température recharge le moteur avec le bon
  budget) ; réserve système = 25 % du budget tokens ; 256 tokens par image
  (constante d'architecture de l'encodeur vision Gemma-3, pas un plafond).
- **Correspondance SoC → dossier NPU** externalisée dans `defaults.json` /
  `laya_settings.json` (`npuSocFolders`) : c'est une table de compatibilité
  des binaires, pas un palier de capacité. Les binaires NPU sont stockés
  dans `System/npu_libs/`.
- **`inspect()`** retourne aussi la `capacity` calculée maintenant, et la
  recommandation en découle.

### Zéro tâche de fond

- **`JobRadarWorker.kt` supprimé**, dépendance `work-runtime-ktx` retirée
  de `app/build.gradle.kts`, `WorkManager` retiré de `LayaApplication`.
  Aucune autre programmation en arrière-plan n'existe dans le code
  (vérifié : pas d'`AlarmManager`, `JobScheduler`, service de premier plan
  ni `WorkRequest`). (Depuis l'extraction §7, `JobRadarEngine` lui-même
  est supprimé avec le module Emploi.)

## 6. Étape 6 — Orchestration algorithmique & architecture robot

### Pipeline officiel : algorithmique d'abord, cloud seulement si besoin

1. **Règles locales déterministes** (`LayaViewModel.evaluateLocalDecisionEngine`,
   inchangées) : calcul, zip, agriculture, navigation, météo, santé système...
2. **Décision sémantique** — voir §8 (remplace le matcher algorithmique
   supprimé le 2026-12-09) : le modèle décisionnel (Gemini Decision en
   cloud, Gemma Decision en local) analyse le sens de la phrase et
   choisit l'intention, le skill APPROVED et son argument propre. Seules
   les compétences **validées** sont éligibles (natives, catalogue livré,
   manifeste de production APPROVED, héritage pré-Étape 3) ; une
   compétence en staging ne peut jamais être dispatchée.
3. **Cloud (Gemini Decision)** — `UnifiedAiRouter.classifyWithChosenOrchestrator`,
   inchangé, mais désormais appelé uniquement si les deux étapes locales
   n'ont rien trouvé (le routeur vérifie le matcher avant l'orchestrateur,
   et le ViewModel fait de même avant d'appeler le routeur).

### Architecture Plug-and-Play pour un futur robot

- **`core/robot/RobotContracts.kt`** : contrats propres, sans aucune API
  Android — `VisionSensor`, `AudioSensor`, `SpeechActuator`,
  `MobilityActuator` (+ `VisionFrame`, `MobilityCommand`,
  `MobilityDirection`) et `RobotBody` qui les regroupe. Le cerveau
  (routeur, mémoire, compétences) ne connaît que ces interfaces.
- **`core/robot/android/AndroidRobotBody.kt`** : adaptateur Android —
  parole via `VoiceBriefingEngine`, audio via `WavAudioRecorder`
  (WAV temporaire dans `Temp/`, supprimé après lecture), vision
  indisponible (`isAvailable = false`, aucun pipeline caméra dans
  l'application), mobilité absente sur téléphone. La sortie vocale du
  cerveau (`LayaViewModel` : réponses du chat, `speakLastAnswer()`) passe
  désormais par `robotBody.speech` ; l'arrêt/libération reste du cycle
  de vie Android.
- Pour passer au robot : fournir une autre implémentation de `RobotBody`
  (capteurs/actionneurs du robot) — le cerveau, la mémoire et les
  compétences ne changent pas.

---

## 7. Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09)

Le module est déporté dans une application Android séparée. Retrait propre,
sans perte pour les autres données :

**Fichiers supprimés :** `skills/career/JobRadarEngine.kt`,
`skills/career/CareerApplicationGenerator.kt`,
`skills/outlook/OutlookImapEngine.kt`, `core/storage/LegacyImporter.kt`
(100 % emploi : corpus + CSV + jobs), `ui/screens/CareerScreen.kt`,
et les dossiers `skills/career/` et `skills/outlook/`.

**Base Room v4 → v5** : `MIGRATION_4_5` (`LayaDatabase.kt`) fait
`DROP TABLE IF EXISTS jobs / career_profile / mail_events` (les index
partent avec) et `DELETE FROM skills` pour les 7 compétences du module
(`job_radar`, `imap_sync`, `voice_briefing`, `cv_ats_diff`,
`recruiter_reply`, `interview_coach`, `linkedin_opt`). Les autres tables
(`science_reports`, `saved_chats`, `ai_quota_state`, `skills`) ne sont
jamais touchées ; `fallbackToDestructiveMigration()` reste interdit.
Entités `JobEntity`, `CareerProfileEntity`, `MailEventEntity` (+ `JobStatus`)
et DAO `JobDao`, `CareerProfileDao`, `MailEventDao` supprimés.

**Câblage retiré :** onglet Emploi de `MainActivity` (Laya / Science /
Médical / Système), skills natifs `JobRadarNativeSkill`,
`ImapSyncNativeSkill`, `VoiceBriefingNativeSkill` (briefing vocal des
candidatures), champs `jobRadar` / `appGenerator` de `SkillContext`,
fonctions emploi/Outlook du `LayaViewModel` (radar, PDF CV/LM, finalisation,
authentification Outlook, import corpus/CSV, `saveConfig` simplifié),
section Corpus + champs France Travail / Outlook de `SettingsScreen`,
clés `FT_CLIENT_ID`, `FT_CLIENT_SECRET`, `OUTLOOK_EMAIL`,
`OUTLOOK_REFRESH_TOKEN` dans `SecretVault` (leurs valeurs chiffrées déjà
présentes restent inertes dans le coffre, jamais lues), dossiers
`Emploi/` dans `StorageGuard` (`deleteApplicationArtifacts` supprimé
aussi — il touchait `filesDir/applications/`), restauration corpus/CSV
dans `BackupRestore`.

**Non effacé :** le dossier `Download/LayaOmni/Emploi/` existant sur le
téléphone n'est pas supprimé — il appartient désormais à l'application
Emploi séparée. Les compétences génériques « Vente & CRM » du catalogue
(`negotiation_prep`, `lead_research`, `crm_hygiene`, `rfp_responder`,
`support_draft`, `voc_analyzer`, `pricing_model`, `ecommerce_merch`,
`churn_retention`, `outreach_seq`) sont conservées : ce sont des skills
de rédaction/vente indépendants des tables emploi.

**À la première ouverture après mise à jour :** la sauvegarde préalable
dans `Memoire/backups/` (Étape 4) contient encore la base v4 avec les
tables emploi — la migration ne s'applique qu'à l'ouverture par Room,
et la sauvegarde permet un retour en arrière manuel si besoin.

---

## 8. Correctif `MathCalc` + ZÉRO mot-clé : pipeline sémantique 100 % langage naturel (2026-12-09)

### 8.1 Bug `MathCalc` corrigé

`MathCalcNativeSkill` supprimait le préfixe `^(calc|calcule|calculer)` :
l'alternance regex essayait `calc` d'abord, donc « calcule 42 * 18 »
devenait « ule 42 * 18 » → erreur `Fonction inconnue : ule`. Désormais
**aucun préfixe n'est coupé** : l'expression est extraite par sa forme —
seuls les jetons de la grammaire de l'évaluateur sont retenus, dans
l'ordre (nombres, opérateurs, parenthèses, fonctions `sqrt`/`sin`/...,
constantes `pi`/`e`). « calcule 42 * 18 » donne « 42 * 18 » → **756**.
La conversion (`20 dBm en mW`) est détectée par sa forme structurelle
`<nombre> <unité> en <unité>` ; une simple liste de nombres (>= 2)
devient des statistiques. Aucun mot-clé.

### 8.2 Règle absolue : zéro mot-clé hardcodé pour deviner une intention

Supprimés :

- **`core/ai/AlgorithmicSkillMatcher.kt`** (fichier entier) + ses
  références dans `AppContainer` et `LayaViewModel`.
- **`LayaViewModel.evaluateLocalDecisionEngine`** : toutes les branches
  par mots-clés (zip, agriculture, navigation, météo, système, fichiers).
  Il ne reste que `evaluatePureMathDecision` — la SEULE exception
  autorisée : une expression mathématique pure (chiffres + opérateurs,
  ex. `42 * 18`, sans aucun mot) ou une conversion structurelle.
- **`UnifiedAiRouter`** : `isVideoGenerationIntent`,
  `isImageGenerationIntent`, `isTtsAudioIntent` supprimés.
- **`CognitiveMemoryVault.isExplicitRecallQuery`** supprimé.
- **Raccourcis du `LayaViewModel`** : créer/modifier un outil par regex
  et compter les images demandées par regex — remplacés par la décision
  (`CREATE_TOOL` / `MODIFY_TOOL` / `IMAGE_GEN` + `imageCount`).
- **Colonne `keywords` de la table `skills`** : base Room **v5 → v6**,
  `MIGRATION_5_6` = `ALTER TABLE skills DROP COLUMN keywords`. Le
  catalogue (`SkillCatalogSeeder`), la fabrique (`DynamicSkillFactory`)
  et le choix de profil du codeur (`PolyglotCoderEngine`, désormais
  choisi par le sens via un appel JSON léger) n'ont plus aucune liste
  de mots-clés.
- **Skills** : suppression des effacements de préfixes par mots-clés
  (`TikTokStudio`, `ZipArchive`, `AgriFarm`, `HereNavigation`,
  `WeatherNativeSkill`, `FileVaultNativeSkill`). Les skills reçoivent
  désormais `cleanArg` (argument propre extrait par la décision) et
  l'utilisent tel quel ; les paramètres structurels restent extraits
  par leur forme (coordonnées GPS, chemins de fichiers, nombres).

Ce qui reste (et n'est PAS de la détection d'intention) : la grammaire
du convertisseur d'unités, l'extraction de coordonnées GPS / chemins /
URL, la classification des ID de modèles du catalogue fournisseur
(`DynamicModelDiscovery`), la recherche FTS5/BM25 dans la mémoire
(récupération, pas intention), et les formats documentés de chaque
skill (`parcelle <nom> <lat>, <lon>`, `ajouter <Nom> | ...`).

### 8.3 Pipeline de décision sémantique en 2 passes (identique Cloud et Local)

**Passe 1 — Décision** (`UnifiedAiRouter.decide()`, `SemanticDecision`) :

- **Cloud** : orchestrateur / modèle décisionnel configuré (Gemini
  Decision ou modèle choisi) — API de décision structurée quand elle
  existe (avec une question `needs_memory` ajoutée), sinon un appel
  JSON unique avec le prompt externalisé
  `assets/laya/prompts/router_cloud_decision.md`. Quand l'API
  structurée choisit un skill, un second appel léger extrait `cleanArg`
  (+ `imageCount`) avec `router_cloud_extract.md`.
- **Local (`LOCAL_ONLY` ou sans clé Gemini)** : **Gemma Decision**
  (`core/ai/LocalGemmaDecision.kt`) — Gemma 4 local est interrogé avec
  le prompt externalisé `assets/laya/prompts/router_local.md` (copié
  dans `System/prompts/router_local.md`, modifiable à chaud, zéro prompt
  en dur) + la liste dynamique des skills **APPROVED** (même règle
  d'approbation que le registre d'exécution, factorisée dans
  `SkillStaging.kt`). Il renvoie un mini-JSON très court : intention
  (`TEXT_CHAT`, `IMAGE_GEN`, `VIDEO_GEN`, `TTS_AUDIO`, `CREATE_TOOL`,
  `MODIFY_TOOL`, `CLARIFY_NEEDED`, `SKILL`), `skillId`, `cleanArg`
  extrait en langage naturel (ex. `"42 * 18"`), `needsMemory`,
  `imageCount`. Un `skillId` absent de la liste APPROVED est ignoré.

**Passe 2 — Exécution** : si un skill APPROVED est sélectionné, il est
exécuté avec `cleanArg` (le `LayaViewModel` passe `cleanArg` à
`executeSkillById`, `routeAndExecute` aussi) ; sinon, génération
complète — en local, avec Gemma 4 sur le moteur **déjà chargé en RAM**
(même signature, pas de rechargement entre les deux passes ; la
conversation de décision est neuve, sans contexte conservé).

**Mémoire** : `NEEDS_MEMORY` est décidé par la Passe 1. Le `LayaViewModel`
rappelle la mémoire si elle est activée, ou si la décision dit
`needsMemory` — le rappel lui-même reste FTS5/BM25.

**Images multiples** : `imageCount` (1..20) vient de la décision, pas
d'une regex. La boucle multi-images appelle désormais `generate()` avec
la décision fournie, ce qui corrige aussi l'ancien flux qui ne
produisait que du texte.

**Navigation** : la décision préfixe `cleanArg` par `voiture:` si la
voiture est demandée explicitement, sinon `marche:` (protocole
structuré, pas de mot-clé dans le code).

---

## Fichiers modifiés / créés (Étapes 1-6 + extraction + §8)

**Créés :** `core/security/SsrfUrlValidator.kt`, `skills/core/SkillStaging.kt`,
`core/storage/BackupRestore.kt`, `core/ai/LocalGemmaDecision.kt`,
`core/robot/RobotContracts.kt`, `core/robot/android/AndroidRobotBody.kt`,
`assets/laya/prompts/persona.md`,
`assets/laya/prompts/router_local.md`,
`assets/laya/prompts/router_cloud_decision.md`,
`assets/laya/prompts/router_cloud_extract.md`, ce README.

**Supprimés :** `workers/JobRadarWorker.kt` (et la dépendance WorkManager),
`skills/career/JobRadarEngine.kt`,
`skills/career/CareerApplicationGenerator.kt`,
`skills/outlook/OutlookImapEngine.kt`, `core/storage/LegacyImporter.kt`,
`ui/screens/CareerScreen.kt`, `core/ai/AlgorithmicSkillMatcher.kt`.

**Modifiés :** `LayaApplication.kt`, `core/di/AppContainer.kt`,
`core/security/SecretVault.kt`, `core/storage/StorageGuard.kt`,
`core/storage/BackupRestore.kt`, `core/storage/LayaSettings.kt`,
`core/storage/LayaLogger.kt`, `core/db/LayaDatabase.kt`,
`core/db/Entities.kt`, `core/db/Daos.kt`,
`core/db/CognitiveMemoryVault.kt`, `core/hardware/HardwareProfiler.kt`,
`core/ai/LocalGemmaEngine.kt`, `core/ai/UnifiedAiRouter.kt`,
`skills/core/DynamicSkillFactory.kt`,
`skills/core/SkillContracts.kt`, `skills/core/SkillCatalogSeeder.kt`,
`skills/core/SkillStaging.kt`,
`skills/nativeimpl/BuiltInNativeSkills.kt`,
`skills/nativeimpl/AgriFarmNativeSkill.kt`,
`skills/nativeimpl/HereNavigationSkill.kt`,
`skills/nativeimpl/TikTokStudioNativeSkill.kt`,
`skills/nativeimpl/ZipArchiveNativeSkill.kt`,
`skills/coder/PolyglotCoderEngine.kt`, `ui/LayaViewModel.kt`,
`ui/MainActivity.kt`, `ui/screens/AssistantScreen.kt`,
`ui/screens/SettingsScreen.kt`, `skills/nativeimpl/AdvancedUtilitySkills.kt`,
`assets/laya/config/defaults.json`, `app/build.gradle.kts`.

---

## §9 — Correctif compilation + conformité stricte + agent autonome + cockpit (2026-12-09)

### 9.1 Correctif compilation `PolyglotCoderEngine.kt:180`

Le build GitHub Actions échouait sur une seule erreur : `Unresolved
reference 'contentOrNull'` sur `JsonPrimitive` à la ligne 180.
Cause : `contentOrNull` est une extension du package
`kotlinx.serialization.json` ; `UnifiedAiRouter.kt` et
`LayaViewModel.kt` l'obtenaient via `import kotlinx.serialization.json.*`,
mais `PolyglotCoderEngine.kt` n'importait que `Json`, `jsonArray`,
`jsonObject` et `jsonPrimitive`. Correctif : ajout de
`import kotlinx.serialization.json.contentOrNull` (aucun autre
changement de logique).

### 9.2 Conformité stricte zéro-regex (`UnifiedAiRouter.kt`)

Les nettoyages/style restants après la décision sont supprimés :

- Vidéo (`generateVideoViaAgnes`) : plus de retrait par regex
  (« génère/crée/fais une vidéo... ») — le sujet vient de
  `cleanArg` (Passe 1).
- TTS (`generateAudioViaCloud`) : plus de retrait par regex — le
  script vient de `cleanArg` (Passe 1).
- Images (`generateImageViaCloud`) : `isFantasy` / `isPhotoReal` et
  la détection de langue par liste de mots anglais sont supprimés.
  Le sujet vient de `cleanArg`, le style vient d'un nouveau champ de
  décision `visualStyle` (`SemanticDecision.visualStyle`,
  enum `VisualStyle` : `PHOTOREALISTIC`, `ILLUSTRATION`, `CINEMATIC`,
  `MINIMAL`, `UNSPECIFIED`), décidé par le SENS en Passe 1
  (question `visual_style` de l'API de décision structurée, champ
  `visualStyle` du JSON de décision cloud et local, prompts
  `router_local.md` / `router_cloud_decision.md` mis à jour, replis
  `StorageGuard` alignés). `VisualStyle.fromModelValue` n'est qu'un
  appariement exact avec les noms de l'enum (repli `UNSPECIFIED`).
  Les suffixes de prompt par style vivent dans `defaults.json` /
  `laya_settings.json` (`imageStyleSuffixes`, lu via
  `SecretVault.getImageStyleSuffix`) : aucun fragment anglais en dur
  dans le routeur. La traduction du sujet vers l'anglais reste
  confiée au modèle texte (`refineVisualPromptViaGoogleText`).
- La boucle multi-images du `LayaViewModel` n'ajoute plus le préfixe
  « Génère une image : » : elle passe le sujet (`cleanArg`) avec la
  décision déjà calculée.

Restent des regex structurelles (hors intention) : parsing d'URL /
de réponses d'API, extraction de version, `retryDelay`, grammaires
mathématiques / GPS / chemins de fichiers, FTS5. Elles ne devinent
aucune intention et ne lisent pas la phrase de l'utilisateur.
La classification des IDs de modèles fournisseurs dans
`DynamicModelDiscovery` (qui classe des identifiants de modèles,
pas des phrases) est inchangée.

### 9.3 Agent autonome (Kotlin natif, `core/agent/`)

- **Boucle d'observation & auto-correction**
  (`SelfCorrectionLoop.kt`, style Claude Code) : en cas d'échec d'un
  skill, le cerveau observe l'erreur (bus d'événements), demande au
  modèle une correction (argument ajusté ou autre outil APPROVED)
  via le prompt externalisé `assets/laya/prompts/agent_correction.md`
  (copié dans `System/prompts/agent_correction.md`, modifiable à
  chaud), puis réessaie. Budget dynamique borné par la capacité
  matérielle réelle (`DynamicCapacity` : thermique < 0.5 → 0 essai
  supplémentaire, < 1024 tokens → 1, sinon 2 ; plafond absolu 3).
  Branchée dans `LayaViewModel.sendChatMessage` sur la dispatch
  principale de skill.
- **Bus d'événements cognitifs unifié**
  (`CognitiveEventStream.kt`, style OpenHands) : perceptions
  (`RobotBody`), décisions (Passe 1), actions (Passe 2), observations
  et corrections sont consignées (horodatées, phases
  `PERCEPTION / DECISION / ACTION / OBSERVATION / CORRECTION /
  MEMORY / CAPITALIZATION`), consultables dans le cockpit
  (`cognitiveSteps` / `cognitiveEvents` du ViewModel), rejouables
  (`replay()`), persistées en `System/cognitive_events.jsonl`
  (`saveSnapshot` / `loadSnapshot`, 200 événements max en mémoire).
- **Mémoire auto-éditable & compaction**
  (`MemoryAgent.kt`, style Letta / MemGPT) : primitives
  `memoryUpdate` (contenu d'une trace, journalisé `[MIS À JOUR]`),
  `memoryArchive` (`[ARCHIVÉ]`), `consolidate(budget)` (archive les
  traces anciennes / faible valence jusqu'à revenir sous le budget,
  puis ajoute une trace de synthèse du modèle). Méthodes ajoutées au
  coffre : `CognitiveMemoryVault.updateTraceContent`,
  `archiveTrace`. Skills natifs routables `memory_update` et
  `memory_consolidate` (`skills/nativeimpl/MemoryAgentSkills.kt`,
  inscrits au catalogue et au registre) ; `consolidateMemory()` du
  ViewModel calcule son budget depuis la fenêtre de prompt dynamique
  (`maxPromptChars × 3`).
- **Capitalisation des réussites** (`SuccessCapitalizer.kt`, style
  Voyager) : un tour réussi en ≥ 2 étapes devient un candidat
  proposé dans le cockpit ; l'approbation explicite forge la
  compétence EN STAGING via `DynamicSkillFactory` (validation +
  manifeste, activation seulement après approbation dans Outils).
  Rien n'est jamais activé automatiquement.

Câblage (`AppContainer`) : `eventStream`, `memoryAgent`,
`selfCorrection`, `capitalizer` ; `LayaViewModel` expose
`cognitiveSteps`, `cognitiveEvents`, `capitalizationCandidates`,
`robotStatus` (disponibilité vision / audio / parole / mobilité du
`RobotBody`) et `approveCapitalization` / `dismissCapitalization` /
`updateMemoryTrace` / `archiveMemoryTrace` / `consolidateMemory`.

### 9.4 Cockpit cognitif (Material 3)

`ui/theme/LayaTheme.kt` (palettes sombre/clair à fort contraste,
formes arrondies), `ui/screens/CockpitUi.kt` (composants partagés :
`CockpitCard`, `StatusBadge`, `TelemetryBar`, `ThinkingCard`,
`StagingApprovalCard`, `CapitalizationCard`), réécriture de
`AssistantScreen.kt` (télémétrie en tête, carte de réflexion
dépliable Passe 1 → Passe 2 → capteurs, approbations staging avec
aperçu `SKILL.md` et manifeste, candidats de capitalisation) et
restyle de `ScienceScreen.kt`, `MedicalScreen.kt`,
`SettingsScreen.kt` (cartes + télémétrie). Libellés du cockpit
externalisés dans `app/src/main/res/values/strings.xml`
(`stringResource`). Les textes dynamiques (noms de skills, contenus
du modèle, chemins) restent dynamiques. Les libellés historiques des
messages de statut du ViewModel et des skills ne sont pas tous
externalisés dans cette passe (travail restant, sans impact sur la
décision sémantique).

### 9.5 Tests à refaire (après le correctif §9.1)

1. Build GitHub Actions : `:app:compileDebugKotlin` passe (erreur
   `contentOrNull` corrigée).
2. `calcule 42 * 18` (Cloud et `LOCAL_ONLY`) : `math_calc`,
   `cleanArg` « 42 * 18 », résultat 756.
3. Image : une demande en langage naturel génère l'image avec le
   style décidé en Passe 1 (vérifier `visualStyle` dans les logs de
   décision si besoin) ; plus aucun style deviné par liste de mots.
4. Auto-correction : provoquer un échec de skill (argument invalide)
   et vérifier la tentative corrigée puis l'abandon propre.
5. Mémoire : `memory_update` / `memory_consolidate` via langage
   naturel ; vérifier les entrées `[MIS À JOUR]` / `[ARCHIVÉ]` dans
   `memoire_journal.md`.
6. Capitalisation : un tour multi-étapes réussi propose un candidat ;
   l'approuver le dépose en `Sandbox/Staging/` (non actif).
7. Cockpit : télémétrie (RAM, thermique, mode, capteurs),
   carte de réflexion dépliable, approbations staging.
8. Migration Room v5→v6 et auto-restauration inchangées
   (re-vérifier au premier lancement sur l'installation existante).

**Fichiers créés (§9) :** `core/agent/CognitiveEventStream.kt`,
`core/agent/SelfCorrectionLoop.kt`, `core/agent/MemoryAgent.kt`,
`core/agent/SuccessCapitalizer.kt`,
`skills/nativeimpl/MemoryAgentSkills.kt`,
`ui/theme/LayaTheme.kt`, `ui/screens/CockpitUi.kt`,
`app/src/main/res/values/strings.xml`,
`assets/laya/prompts/agent_correction.md`.

---

## §9.6 — Corrections post-tests téléphone (2026-12-09, 5 points)

### 1. Passe 1 Cloud robuste (`UnifiedAiRouter.kt`)

- `decide()` : si aucun modèle orchestrateur n'est configuré
  (`chosenOrchestrator` vide), ne retombe plus en `TEXT_CHAT` par
  défaut — sélection automatique du premier modèle de nature
  `DECISION` sain découvert, sinon du premier `TEXT_CHAT` rapide
  (sain d'abord) sur les clés.
- `classifyWithChosenOrchestrator()` : si le modèle choisi est
  introuvable sur la clé ou en mauvaise santé, ou si l'appel
  `createDecision` échoue (HTTP != 200 / timeout), bascule
  immédiatement sur le fallback JSON (`router_cloud_decision.md`,
  nouveau `classifyViaJsonDecision`, meilleur `TEXT_CHAT` de la clé
  via `bestTextChatSpec`) au lieu de sauter la décision. Une demande
  comme « dessine un renard réaliste dans la forêt » renvoie donc
  toujours `IMAGE_GEN` + `cleanArg` + `visualStyle = PHOTOREALISTIC`.
  De plus, la branche structurée renvoie désormais `cleanArg` = la
  demande elle-même pour `IMAGE_GEN` / `TTS_AUDIO` (zéro-regex :
  rien à retirer).

### 2. Coupure immédiate hors-ligne

Dans la boucle des candidats Gemini de `generate()`, une
`UnknownHostException` / `ConnectException` coupe la boucle
immédiatement (`break`, drapeau `offlineDetected`) au lieu de tester
les 7 clés, et saute aussi les fallbacks Groq / OpenRouter pour
tomber directement sur Gemma 4 local. Même détection dans le chemin
de découpage des longs prompts.

### 3. Thème sombre Gemini (`LayaTheme.kt`)

Nouvelle palette sombre inspirée de Google Gemini (thème clair
inchangé) : `background` `#131314`, `surface` `#1E1F20`,
`surfaceVariant` `#282A2C`, `primary` `#A8C7FA` /
`onPrimary` `#062E6F`, `primaryContainer` `#004A77` /
`onPrimaryContainer` `#D3E3FD`, `secondaryContainer` `#2B2D30` /
`onSecondaryContainer` `#E3E3E3`, `onBackground` /
`onSurface` `#E3E3E3`, `onSurfaceVariant` `#C4C7C5`,
`outline` `#444746`.

### 4. Mise en page UX

- `SettingsScreen.kt` : en-tête *Hyperparamètres & Matériel* —
  `Modifier.weight(1f)` sur le titre et `maxLines = 1` sur le
  bouton « Config Recommandée » (plus d'écrasement vertical).
- `AssistantScreen.kt` : barre d'envoi — le large bouton texte
  « Envoyer » devient un `FilledIconButton` compact avec
  `Icons.AutoMirrored.Filled.Send`, plus un bouton micro rapide
  (dictée vocale, même logique que la puce Dictée) ; le champ de
  saisie garde toute la largeur sur une ligne.
- `AssistantScreen.kt` : `contentPadding = PaddingValues(end = 16.dp)`
  sur la `LazyRow` des puces (défilement net, plus de texte coupé).

### 5. Mémoire auto-éditable — vérifié, rien à changer

`memory_update` et `memory_consolidate` sont bien enregistrés dans
`AppContainer.nativeSkills` (donc exécutables via `SkillRegistry`)
et semés par `SkillCatalogSeeder.seedCatalog` avec `insertIgnore`
(`seedIfEmpty` appelle `seedCatalog` à chaque lancement : les deux
lignes sont insérées aussi sur les installations existantes, sans
toucher aux autres skills). Exposition en Passe 1 : Cloud —
`LayaViewModel` passe les skills natifs/dynamiques en `routableTools`
à `decide()` (`SKILL_memory_update` / `SKILL_memory_consolidate`
dans les critères structurés et le bloc JSON) ; Local —
`LocalGemmaDecision` charge les skills depuis Room, applique la
règle APPROVED (les natifs sont exécutables) et les propose au
modèle Gemma Decision. L'IA peut donc mettre à jour un souvenir
existants directement en langage naturel.

**Fichiers modifiés (§9.6) :** `core/ai/UnifiedAiRouter.kt`,
`ui/theme/LayaTheme.kt`, `ui/screens/SettingsScreen.kt`,
`ui/screens/AssistantScreen.kt`, ce README.

## §9.7 — Correctif routage DECISION + Noir Pur OLED + capsule Gemini (2026-12-09, tests téléphone)

Build OK après le correctif `offlineDetected` (§9.6), mais 4 tests
(Image, Vidéo, Création d'outil, Mémoire) tombaient en `TEXT_CHAT`
(« En tant qu'intelligence artificielle textuelle, je ne peux
pas... ») avec `gemini-decision-1` sélectionné.

### 1. Passe 1 Cloud : le fallback JSON ne touche plus jamais un modèle DECISION

Cause : `gemini-decision-1` (`ModelNature.DECISION`) n'utilise que
`:createDecision` et ne supporte pas `:generateContent`. Quand
`createDecision` échouait (timeout 5 s), le fallback JSON appelait
`:generateContent` sur ce même modèle (HTTP 400/404) puis retombait
sur `TEXT_CHAT`.

- `UnifiedAiRouter.classifyViaJsonDecision()` : garde définitive —
  si `spec.nature == DECISION`, le helper substitue le meilleur
  modèle `TEXT_CHAT` sain découvert sur la clé
  (`bestTextChatSpec`, ex. `gemini-2.5-flash` /
  `gemini-3.5-flash-lite`) et abandonne (`return null`, clé
  suivante) si aucun `TEXT_CHAT` n'existe. Aucun appel
  `:generateContent` ne peut plus viser un modèle DECISION, quel
  que soit le site d'appel (échec structuré, modèle manquant,
  modèle sans API de décision structurée).
- `fastClient` (décision structurée, fallback JSON, extraction
  d'argument) : `readTimeout` 5 s → **12 s**, `callTimeout` 7 s →
  **15 s** (connexion 3 s inchangée).
- `assets/laya/prompts/persona.md` : nouvelle section
  « Capacités multimodales » — LayaOmni est un système multimodal
  complet (images, vidéos, audio, fichiers, création d'outils,
  édition de sa propre mémoire) et ne doit JAMAIS dire « En tant
  qu'IA textuelle, je ne peux pas... ».
- Migration `StorageGuard.personaFile` : la section multimodale est
  ajoutée une seule fois aux personas déjà copiées sur les
  installs existantes (test sur le marqueur « Capacités
  multimodales »), sans toucher aux personnalisations.

### 2. Vrai Noir Pur OLED + capsule de saisie Gemini

- `LayaTheme.kt` (sombre, clair inchangé) : `background` `#000000`,
  `surface` `#141414`, `surfaceVariant` `#1E1F20`,
  `primary` `#A8C7FA` / `onPrimary` `#041E49`,
  `primaryContainer` `#0842A0` / `onPrimaryContainer` `#D3E3FD`,
  `secondaryContainer` `#2C2D30` / `onSecondaryContainer` `#F1F3F4`,
  `onBackground` / `onSurface` `#F1F3F4`,
  `onSurfaceVariant` `#9AA0A6`, `outline` `#2C2D30`,
  `outlineVariant` `#1E1F20`.
- `AssistantScreen.kt` : la rangée d'icônes dispersées devient une
  capsule flottante `RoundedCornerShape(28.dp)` sur fond `#171717`
  contenant, dans l'ordre : bouton `+` (menu compact « Joindre
  fichiers » / « Caméra directe », badge du nombre de pièces
  jointes), champ sans bordure (`BasicTextField`,
  `Modifier.weight(1f)`, placeholder « Demande en langage
  naturel... »), micro (dictée), bouton rond bleu pastel `#A8C7FA`
  Envoyer (Stop pendant la génération).

### 3. Diagnostic matériel sans répétition

- `HardwareProfiler.kt` : `adviceSummary` ne répète plus
  « SoC détecté... / RAM libre... / 8 cœurs » (déjà affichés sur
  les lignes dédiées de l'écran Système et dans
  `capacity.reason`) — il ne reste que la note NPU (si pertinente)
  + le diagnostic dynamique.

### 4. Agent autonome visible dans « Réflexion du cerveau » — vérifié et renforcé

Vérification : `SelfCorrectionLoop` est bien câblé dans
`LayaViewModel.sendChatMessage` (branche skill routé, budget
dynamique), `MemoryAgent` via `memory_update` /
`memory_consolidate` (natifs enregistrés, routables en Passe 1
Cloud et Local, + fonctions VM édition/archive/consolidation) et
`SuccessCapitalizer` (candidat proposé en fin de tour dès 2 étapes
réussies, jamais activé sans approbation). La carte
« Réflexion du cerveau » (`ThinkingCard`) affiche déjà les étapes
et les 5 derniers événements du flux cognitif.
Renfort §9.7 : chaque tour enregistre désormais des étapes
visibles — PERCEPTION (demande reçue), Passe 1 Décision
sémantique (nature → skill, ou SKIPPED si pièces jointes/échec),
Passe 2 Génération / Génération d'images (modèle utilisé), et
Mathématique pure (événement Décision, 0 token). Les échecs de
génération marquent l'étape FAILED.

**Fichiers modifiés (§9.7) :** `core/ai/UnifiedAiRouter.kt`,
`assets/laya/prompts/persona.md`,
`core/storage/StorageGuard.kt`, `ui/theme/LayaTheme.kt`,
`ui/screens/AssistantScreen.kt`,
`core/hardware/HardwareProfiler.kt`,
`ui/LayaViewModel.kt`, ce README.

## §9.8 — Passe 1 : IMAGE_GEN enfin déclenché (2026-12-09, tests téléphone)

Le thème OLED et la capsule étaient validés, mais « dessine un renard
réaliste dans la forêt » classait encore `TEXT_CHAT` en Passe 1
(carte « Réflexion du cerveau » : `Passe 1 : TEXT_CHAT`), et le
modèle répondait « *(Génération de l'image en cours...)* » en texte.

### 1. `createDecision` : 8 intentions seulement, skills séparés

Cause : la question `nature` mélangeait `TEXT_CHAT`, `IMAGE_GEN` et
23 choix `SKILL_...` — `gemini-decision-1` se perdait en français.

- `UnifiedAiRouter.classifyWithChosenOrchestrator()` : la question
  `nature` ne porte plus que sur les 8 intentions principales
  (`TEXT_CHAT`, `IMAGE_GEN`, `VIDEO_GEN`, `TTS_AUDIO`,
  `CREATE_TOOL`, `MODIFY_TOOL`, `CLARIFY_NEEDED`, `USE_SKILL`).
- Si `USE_SKILL` est choisi : second temps JSON léger
  (`selectSkillViaJson`, remplace `extractCleanArgCloud`) qui
  sélectionne le skill exact + `cleanArg` + `imageCount` sur le
  meilleur `TEXT_CHAT` de la clé (`responseMimeType =
  "application/json"`, 256 tokens) — jamais sur le modèle DECISION,
  qui ne fait pas de `:generateContent`. Échec de sélection →
  bascule sur le JSON de décision (même clé).
- `router_cloud_extract.md` devient le prompt de sélection +
  extraction (avec migration §9.8 pour les installs existantes).

### 2. Passe 1 JSON fiable

Cause : `classifyViaJsonDecision()` n'utilisait pas
`responseMimeType = "application/json"` et plafonnait à 128 tokens
— le modèle épuisait son budget avant le `{` et `parseDecision`
retombait sur `TEXT_CHAT`.

- `generationConfig` : `responseMimeType = "application/json"`,
  `maxOutputTokens` 128 → **512**.
- La décision brute de Passe 1 est désormais consignée dans
  `LayaLogger` (`CloudRouter`, `System/laya_debug.log`) — succès
  comme échec — pour être toujours traçable.
- `router_cloud_decision.md` renforcé (marqueur §9.8, exemples
  concrets par intention : « dessine... » → `IMAGE_GEN`) avec
  migration pour les installs existantes dont le fichier est encore
  l'ancien défaut ; un prompt personnalisé n'est jamais écrasé.
  Le repli en ligne du routeur porte la même règle image.

### 3. Interdiction de simuler une génération

- `persona.md` (section multimodale) : règle stricte — ne JAMAIS
  simuler une génération d'image ou de vidéo entre parenthèses
  comme « (Génération en cours...) » ; en mode texte, répondre
  directement. Migration §9.8 : la ligne est ajoutée une seule
  fois aux personas existantes qui ont déjà la section (§9.7).

### 4. Cosmétique (capture)

- `LayaViewModel` : l'étape de perception s'affiche « Perception —
  Demande reçue » au lieu de « Perception — Perception ».

**Fichiers modifiés (§9.8) :** `core/ai/UnifiedAiRouter.kt`,
`assets/laya/prompts/router_cloud_decision.md`,
`assets/laya/prompts/router_cloud_extract.md`,
`core/storage/StorageGuard.kt`,
`assets/laya/prompts/persona.md`,
`ui/LayaViewModel.kt`, ce README.

## §9.9 — 4 finitions de l'audit complet (2026-12-09)

Base : §9.8 (Passe 1 : 8 intentions, `selectSkillViaJson`,
`responseMimeType` + 512 tokens, log `LayaLogger`) + les 4
finitions ci-dessous, dans la même archive.

### 1. Mémoire auto-éditable

- Nouvelle primitive native **`memory_save`** (`MemorySaveNativeSkill`,
  enregistrée dans `AppContainer.nativeSkills` et
  `SkillCatalogSeeder`) : extrait `domaine`, `entites` et `contenu`
  du sens de la phrase (JSON léger) et appelle
  `MemoryAgent.memorySave()` → `cognitiveMemory.addTrace(...)` +
  `eventStream.record(...)`.
- `memory_update` : le modèle ne devine plus le `rowId` — les 30
  dernières traces (`rowId` + `domaine` + `contenu`, via
  `vault.listAll(30)`) sont injectées dans le prompt pour qu'il
  choisisse le vrai `rowId` à modifier.
- `persona.md` : mention obsolète « Corpus Carrière » retirée
  (l'Emploi est une app séparée) ; la persona existante sur le
  téléphone est nettoyée une fois par la migration
  `StorageGuard.personaFile`.

### 2. Cascade image complète & TikTok Studio

- `UnifiedAiRouter.generate()` : restriction `size <= 3` supprimée
  sur `shouldRunWeb` — le Web est décidé uniquement par
  `dec.needsWeb` (compréhension sémantique, même sur un seul mot).
- `generateImageViaCloud()` — cascade en 3 étapes : (1) moteurs
  externes configurés dans l'ordre utilisateur (`CF_FLUX`,
  `FAL_FLUX`, `SEGMIND_FLUX`, `HF_API_FLUX` + autres moteurs HF) ;
  (2) en cas d'absence ou d'échec, modèles Google Image
  (`IMAGE_GEN`) ; (3) `POLLI_SANA` puis `AI_HORDE` en derniers
  recours. La restriction « Google seulement si aucune clé rapide »
  disparaît : Google sert désormais de filet de sécurité.
- `TikTokStudioNativeSkill` : les 12 images passent directement
  `decision = SemanticDecision(IMAGE_GEN, "SIMPLE", cleanArg =
  sc.visualPrompt)` et l'audio `TTS_AUDIO` (avec
  `enableOrchestrator = false`) — zéro Passe 1 relancée (12 appels
  en moins par dossier).

### 3. Zéro texte ni seuil hardcodé dans le Kotlin

- `LayaViewModel.startClarificationFunnel()` : questions/options
  hardcodées supprimées ; les questions sont générées
  dynamiquement par `aiRouter.generate(..., jsonOutput = true)`
  selon la demande ambiguë (un entonnoir provisoire s'affiche
  aussitôt, remplacé quand le modèle répond).
- `PolyglotCoderEngine` : seuil `size < 6` mots supprimé ; le
  modèle juge sémantiquement (`isUnderspecified`, JSON) s'il
  manque une cible technique ou s'il peut coder directement.
- `AdvancedUtilitySkills` : prompts externalisés dans
  `assets/laya/prompts/agent_chain.md` et `file_command.md`
  (copiés dans `System/prompts/`, modifiables à chaud) ;
  `AgentChainNativeSkill` est alimenté dynamiquement avec la
  liste réelle des skills APPROVED en base Room
  (`SkillRegistry.listApprovedSkills()`) — aucune liste d'outils
  en dur.
- `StorageGuard` : les prompts de repli codés en dur sont
  supprimés de `readRouter*Prompt()` / `readAgentCorrectionPrompt()`
  (lecture stricte : `System/prompts/` puis `assets/`, sinon
  chaîne vide) ; les appelants renoncent proprement sans prompt
  (`LocalGemmaDecision` → `TEXT_CHAT`, JSON cloud → `null`,
  auto-correction → pas de correction).
- `MedicalAkinatorEngine.resolveDbPath()` : les chemins en dur
  (`Download/BDDs/...`, `Download/medical_fts.db`) sont remplacés
  par `File(storageGuard.memoireDir, "medical_fts.db")` (le chemin
  configuré dans les réglages reste prioritaire).

### 4. Bascule immédiate de Room sur disque dès l'octroi

- Si l'app démarre avant `MANAGE_EXTERNAL_STORAGE`, Room vit en
  RAM (`inMemoryDatabaseBuilder`). Dès que la permission est
  accordée, `LayaViewModel.refreshOnResume()` appelle
  `AppContainer.switchDatabaseToDiskIfReady()` : la base est
  reconstruite sur `Download/LayaOmni/Memoire/laya_unified.db`,
  les DAO sont rebranchés sans reconstruire les détenteurs
  (`rebindQuotaDao` / `rebindSkillDao` / `rebindReportDao` sur
  routeur, décision locale, registre, fabrique et moteur
  scientifique), l'ancienne base RAM est fermée et le catalogue
  est réensemencé sur le disque. Aucun redémarrage nécessaire.
- Les flux Room du ViewModel (`scienceReports`, `savedChats`,
  `allSkills`) suivent la base courante via `_dbVersion` +
  `flatMapLatest` : ils se réabonnent sur la nouvelle base dès
  la bascule.

**Fichiers modifiés (§9.9) :** `core/agent/MemoryAgent.kt`,
`skills/nativeimpl/MemoryAgentSkills.kt`,
`core/di/AppContainer.kt`, `skills/core/SkillCatalogSeeder.kt`,
`assets/laya/prompts/persona.md`, `core/storage/StorageGuard.kt`,
`core/ai/UnifiedAiRouter.kt`,
`skills/nativeimpl/TikTokStudioNativeSkill.kt`,
`ui/LayaViewModel.kt`, `skills/coder/PolyglotCoderEngine.kt`,
`skills/nativeimpl/AdvancedUtilitySkills.kt`,
`assets/laya/prompts/agent_chain.md` (nouveau),
`assets/laya/prompts/file_command.md` (nouveau),
`core/ai/LocalGemmaDecision.kt`,
`core/agent/SelfCorrectionLoop.kt`,
`skills/science/MedicalAkinatorEngine.kt`,
`skills/core/DynamicSkillFactory.kt`,
`skills/science/SciencePipelineEngine.kt`, ce README.
