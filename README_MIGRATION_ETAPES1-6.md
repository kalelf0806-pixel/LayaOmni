# LayaOmni — Migration Étapes 1 à 6 (+ auto-restauration)

Date : 2026-12-09. Archive : projet complet patché (Étapes 1 à 6).
Build : via GitHub Actions (`gradle assembleDebug`). **Le build Gradle complet
n'a pas été exécuté dans l'environnement de préparation (pas de JDK / Android SDK).**
Vérifications faites ici : références croisées (aucune méthode manquante),
`defaults.json` valide (34 clés), équilibre accolades/parenthèses des fichiers
réécrits, suppression de WorkManager / `JobRadarWorker`, suppression des
plafonds fixes (5 images, paliers RAM/SoC), aucun fichier `.py` / `.sh` dans
l'archive (100 % Kotlin natif).

---

## 0. Auto-restauration permanente depuis `Download/Sauvegarde_pour_Laya/`

**Règle absolue : le dossier source est en LECTURE SEULE — jamais modifié,
jamais effacé.** L'effacement sécurisé ne s'applique qu'aux fichiers déposés
temporairement dans `Download/LayaOmni/Keys/` ou `Download/LayaOmni/config_laya.txt`.

`core/storage/BackupRestore.kt`, déclenché à chaque démarrage (dans
`AppContainer`, avant l'import emploi) et à chaque reprise avec permission
(dans `LayaViewModel.refreshOnResume()`) — idempotent, donc sans risque
à chaque lancement :

1. **Base médicale** : si `Sauvegarde_pour_Laya/medical_fts.db` existe et que
   `Download/LayaOmni/Memoire/medical_fts.db` manque, copie. Le chemin par
   défaut est désormais `Download/LayaOmni/Memoire/medical_fts.db`
   (`defaults.json` → `medicalDbPath`).
2. **Emploi / Carrière** : `Corpus_Carriere_Consolide_Ali_Bennoura.txt` et
   `suivi_candidatures.csv` copiés vers `Download/LayaOmni/Emploi/` s'ils
   manquent, puis l'import `LegacyImporter` existant est déclenché
   (il cherchait déjà ces noms de fichiers).
3. **Clés API & Config** : `SecretVault.importFromBackupDir()` lit
   `config_laya.txt` et `Keys/` de la sauvegarde, chiffre les clés dans le
   coffre **sans jamais écraser une clé existante** (les multi-clés HF et
   Gemini sont fusionnées par union, sans doublon ; les paramètres non
   secrets ne sont complétés que s'ils sont encore vides). Cas spécial
   **Gemini** : fichier sans extension (`Gemini`), `Gemini.txt`, ou dossier
   `Gemini/` contenant plusieurs clés — tous pris en charge. Les fichiers
   `Agnes.txt`, `groq.txt`, `openrouter.txt`, `hf.txt`, `horde.txt`,
   `pollinations.txt`, `cf.txt`, `fal.txt`, `segmind.txt` sont importés
   comme avant.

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
  ni `WorkRequest`). `JobRadarEngine.scanAndStore()` reste disponible —
  il ne s'exécute que sur demande explicite, dans une session active.

## 6. Étape 6 — Orchestration algorithmique & architecture robot

### Pipeline officiel : algorithmique d'abord, cloud seulement si besoin

1. **Règles locales déterministes** (`LayaViewModel.evaluateLocalDecisionEngine`,
   inchangées) : calcul, zip, agriculture, navigation, météo, santé système...
2. **Correspondance sur le catalogue validé** — nouveau
   `core/ai/AlgorithmicSkillMatcher.kt` (0 token, 0 réseau) : score
   déterministe sur identifiant (+10), mots-clés (+6), nom (+3), domaine
   (+2), épinglé (+2). Dispatch uniquement si score >= 8, déclencheur fort
   (identifiant ou mot-clé) et marge >= 3 sur le deuxième score — sinon le
   cloud arbitre. Seules les compétences **validées** sont éligibles
   (natives, catalogue livré, manifeste de production APPROVED, héritage
   pré-Étape 3) ; une compétence en staging ne peut jamais être dispatchée.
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

## Fichiers modifiés / créés (Étapes 1-6)

**Créés :** `core/security/SsrfUrlValidator.kt`, `skills/core/SkillStaging.kt`,
`core/storage/BackupRestore.kt`, `core/ai/AlgorithmicSkillMatcher.kt`,
`core/robot/RobotContracts.kt`, `core/robot/android/AndroidRobotBody.kt`,
`assets/laya/prompts/persona.md`, ce README.

**Supprimés :** `workers/JobRadarWorker.kt` (et la dépendance WorkManager).

**Modifiés :** `LayaApplication.kt`, `core/di/AppContainer.kt`,
`core/security/SecretVault.kt`, `core/storage/StorageGuard.kt`,
`core/storage/LayaSettings.kt`, `core/storage/LayaLogger.kt`,
`core/db/LayaDatabase.kt`, `core/db/CognitiveMemoryVault.kt`,
`core/hardware/HardwareProfiler.kt`, `core/ai/LocalGemmaEngine.kt`,
`core/ai/UnifiedAiRouter.kt`, `skills/core/DynamicSkillFactory.kt`,
`skills/core/SkillContracts.kt`, `skills/core/SkillCatalogSeeder.kt`,
`ui/LayaViewModel.kt`, `ui/screens/AssistantScreen.kt`,
`ui/screens/SettingsScreen.kt`, `skills/outlook/OutlookImapEngine.kt`,
`skills/nativeimpl/AdvancedUtilitySkills.kt`,
`assets/laya/config/defaults.json`, `app/build.gradle.kts`.
