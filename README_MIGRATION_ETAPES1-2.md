# LayaOmni — Étapes 1 & 2 (Secrets + Stockage / Config)

## Ce qui a changé

### Étape 1 — Secrets (`SecretVault.kt`)
- **Le coffre chiffré AndroidKeystore (AES-256-GCM) est désormais l'unique
  source des clés à l'exécution.** Aucun getter ne lit plus un fichier en clair.
- **Zéro export en clair :** `syncToConfigTxt()` n'écrit plus jamais de secret
  dans `config_laya.txt`. Il importe ce qui traîne en clair, puis persiste
  uniquement les paramètres non secrets. `loadFromConfigTxtIfPresent()` est
  conservé comme alias de compatibilité vers l'import sécurisé.
- **Import puis effacement sécurisé :** une clé déposée dans
  `Download/LayaOmni/Keys/` (`Agnes.txt`, `groq.txt`, `openrouter.txt`,
  `here.txt`, `hf.txt`, `horde.txt`, `pollinations.txt`, `cf.txt`, `fal.txt`,
  `segmind.txt`) ou dans l'ancien `config_laya.txt` est chiffrée dans le
  coffre, puis le fichier en clair est écrasé (zéros) et supprimé
  (`StorageGuard.secureWipe()`). Un fichier `Keys/` déposé explicitement
  fait foi (rotation de clé). `hf.txt` fusionne ses tokens avec ceux du coffre.
- Les 18 clés de `config_laya.txt` sont migrées (Gemini, France Travail,
  Outlook, GitHub, HF, Horde, Pollinations, Together, Cloudflare, FAL,
  Segmind, HERE, Groq, OpenRouter, Agnès) ; ses paramètres non secrets
  migrent vers `laya_settings.json`. Le fichier est ensuite effacé.
- Les anciens paramètres en clair des SharedPreferences `laya_vault_enc`
  migrent aussi vers `laya_settings.json`, puis sont supprimés.
- `AGNES_BASE_URL` n'est plus un secret : elle migre vers les paramètres.
- `getHordeKey()` : clé personnelle du coffre, sinon clé anonyme **publique**
  définie dans `defaults.json` (plus de `0000000000` codé en dur en Kotlin).
- Les constantes `DEFAULT_*` (URL, chemins `/storage/emulated/0/...`,
  modèles, moteurs) ont été **supprimées** de `SecretVault.kt`.
- API publique conservée : tous les getters/setters existants gardent leur
  signature (ajouts seulement : `importLegacySecretsIfPresent()`,
  `persistNonSecretSettings()`, `hasSecret()`, `deleteSecret()`,
  `setHordeKey()` / `setPollinationsKey()` / `setTogetherKey()` /
  `setCfAccountId()` / `setCfApiToken()` / `setFalKey()` / `setSegmindKey()` /
  `setHfTokens()`, et `SecretImportReport`).

### Étape 2 — Stockage & Config
- `StorageGuard.kt` — trois espaces stricts :
  - **Système** `LayaOmni/System/` : `laya_settings.json`, `prompts/`, `laya_debug.log`.
  - **Sandbox** `LayaOmni/Sandbox/` (+ `Sandbox/Staging/`, quarantaine).
  - **Connaissances** `LayaOmni/Memoire/` (`knowledgeDir`, alias de `memoireDir`).
  - `Keys/` = canal d'import uniquement. `config_laya.txt` = fichier hérité
    (lecture de migration uniquement, propriété `configTxtFile` dépréciée,
    alias `legacyConfigTxtFile`).
  - `secureWipe()` / `secureWipeDirectoryContents()` ajoutés.
  - Le prompt persona n'est plus codé en dur : il est copié depuis
    l'asset `laya/prompts/persona.md` au premier lancement.
- **Nouveau `LayaSettings.kt`** (`core/storage/`) : modèle `@Serializable`
  des paramètres non secrets + `LayaSettingsStore` (lecture à chaud :
  le JSON est relu dès que sa date/taille change ; un JSON invalide n'est
  jamais écrasé, les défauts de l'asset sont servis en repli).
- **Nouveau `assets/laya/config/defaults.json`** : source unique des valeurs
  par défaut (URL Groq/OpenRouter/Agnès, chemins Gemma/medical, modèles,
  ordre des moteurs d'image, skills épinglés, hyperparamètres LLM et leurs
  bornes, voix TTS, clé anonyme Horde). Copié dans
  `System/laya_settings.json` au premier lancement, modifiable à chaud.
- **Nouveau `assets/laya/prompts/persona.md`** : texte persona externalisé.
- `LayaLogger.kt` : `laya_debug.log` déplacé dans `System/`.
- `SettingsScreen.kt` : libellés « coffre chiffré » (plus de `.txt`).
- `OutlookImapEngine.kt` : message « persisté dans le coffre chiffré ».
- `AdvancedUtilitySkills.kt` : `laya_settings.json` ajouté aux fichiers protégés.

## Fichiers modifiés / créés
- Modifiés : `core/security/SecretVault.kt`, `core/storage/StorageGuard.kt`,
  `core/storage/LayaLogger.kt`, `ui/screens/SettingsScreen.kt`,
  `skills/outlook/OutlookImapEngine.kt`,
  `skills/nativeimpl/AdvancedUtilitySkills.kt`
- Créés : `core/storage/LayaSettings.kt`,
  `assets/laya/config/defaults.json`, `assets/laya/prompts/persona.md`,
  ce README.

## Migration au premier lancement (automatique)
1. `laya_settings.json` est créé dans `System/` depuis `defaults.json`.
2. Les secrets de `config_laya.txt` et de `Keys/` sont chiffrés dans le coffre.
3. `config_laya.txt` et les fichiers de clés en clair sont effacés.
4. Les paramètres en clair des SharedPreferences migrent vers le JSON.

Vérifier après lancement : `Keys/` doit être vide, `config_laya.txt` absent,
`System/laya_settings.json` présent et **sans aucune clé API**.

## Vérifications effectuées
- Aucune référence restante aux constantes `DEFAULT_*` supprimées.
- Toutes les méthodes `vault.*` et `storageGuard.*` utilisées dans le projet
  existent dans les fichiers réécrits (aucune méthode manquante).
- Aucune URL ni aucun chemin `/storage/...` codé en dur dans
  `SecretVault.kt`, `StorageGuard.kt`, `LayaSettings.kt`.
- `defaults.json` valide et conforme aux 30 champs de `LayaSettings`.
- Équilibre accolades/parenthèses vérifié sur les fichiers réécrits.
- **Non vérifié ici :** le build Gradle complet (`./gradlew assembleDebug`)
  n'a pas pu tourner dans cet environnement (pas de JDK / Android SDK
  installé). À lancer dans Android Studio avant de signer l'étape.

## Étapes suivantes (non traitées ici)
- Étape 3 : `DynamicSkillFactory` (staging, approbation, anti-SSRF).
- Étape 4 : migrations Room + synchro `deleteTrace()` / `memoire_journal.md`.
- Étape 5 : `HardwareProfiler` / `LocalGemmaEngine` 100 % dynamiques, zéro fond.
- Étape 6 : `UnifiedAiRouter` / `LayaViewModel`, orchestration algorithmique d'abord.
