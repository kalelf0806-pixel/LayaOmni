# LayaOmni — Plan Directeur de la Mémoire Cognitive et Contrat de Persistance (v0.3)

**Date :** 15 décembre 2026  
**Version :** 0.3 (Durcissement cryptographique, continuité de séquence, reprise fichiers et purge déterministe)  
**Statut :** Document de référence technique pour conception, audit et prototypage — Validation humaine souveraine requise avant toute modification du dépôt ou du code  
**Documents précédents :** `LayaOmni_Plan_Directeur_Memoire_Cognitive_v0.1.md` et `v0.2.md` (conservés intacts comme archives historiques)  
**Destinataire :** Agents d'ingénierie logicielle, auditeurs architecturaux et développeurs intervenant sur LayaOmni.

---

## 0. Instructions impératives pour l'agent IA ou le développeur destinataire

1. **Souveraineté du décisionnaire humain :** L'utilisateur est et reste l'autorité souveraine et le décisionnaire final de son vivant. Aucune modification de code de production, de branche `main`, de schéma existant (`CognitiveMemoryVault.kt`) ou de base SQLite réelle ne peut être exécutée sans autorisation humaine explicite.
2. **Ne jamais réécrire les archives :** Les documents antérieurs (`v0.1`, `v0.2`, `v0.2` d'architecture cognitive, `Journal v1.2`, `Audit v1.0`) sont des archives historiques immuables. Toute évolution produit un nouveau document versionné.
3. **Ne pas confondre spécification et code existant :** Ce document définit le contrat cible. Avant toute implémentation, vous devez confronter ces spécifications au code réel du dépôt (tests de conformité code/document) et isoler tout prototype dans un environnement sandbox.
4. **Principe transversal — Autonomie vs Autorité :** L'autonomie opérationnelle progressive accordée à Laya sur une tâche ne lui confère jamais automatiquement le droit d'élargir ses permissions ou d'altérer sa Charte fondamentale.
5. **Absence de tâches autonomes en arrière-plan par défaut :** Tout processus de maintenance, réconciliation, détection d'orphelins ou synchronisation est désactivé par défaut en arrière-plan et doit être déclenché explicitement (au démarrage, à la demande humaine ou en clôture d'une transaction autorisée).

---

## 1. Vision, finalité et frontière documentaire

### 1.1. Finalité de la mémoire cognitive
La mémoire de LayaOmni doit lui permettre d'acquérir, relier, vérifier, réviser et mobiliser des connaissances issues de sources hétérogènes (documents scientifiques, interactions humaines, observations sensorielles, expérimentations en sandbox) de manière **100 % souveraine, locale, inspectable et indépendante des modèles d'IA** (Gemini, Gemma ou tout modèle futur) ainsi que des plateformes matérielles (Android Realme GT2 aujourd'hui ; architecture robotique distribuée NVIDIA Thor + Jetson + FPGA à terme).

### 1.2. Frontière stricte entre Mémoire Canonique et Bases Documentaires Externes
L'architecture distingue deux périmètres étanches qui ne doivent jamais être fusionnés silencieusement :

| Périmètre | Contenu | Rôle et droits d'accès |
|---|---|---|
| **Corpus & Bases externes (Lecture seule)** | Les ~500 ouvrages de connaissances générales, les bases externes (`lexicon_fr.db`, `annuaire_rom.db`, `cognition_ref.db`, `medical_fts.db`) et le thésaurus `loterre_memoire_complet.json`. | **Sources de référence passives en lecture seule.** Montées à la demande (*lazy loading*) pour préserver la RAM. Elles ne constituent pas les croyances ou connaissances validées de Laya. |
| **Mémoire Canonique de Laya (Écriture contrôlée)** | Épisodes vécus, affirmations extraites et sourcées, preuves vérifiées, inférences, hypothèses étiquetées, méthodes validées, historique d'évolution et Charte fondamentale. | **Mémoire active et souveraine.** Une information issue d'une base externe n'entre dans la mémoire canonique qu'après extraction traçable, passage par l'espace de réflexion critique, constitution d'un dossier de validation et respect des règles de gouvernance. |

---

## 2. Autorité canonique unique et topologie de persistance

### 2.1. SQLite comme unique source de vérité canonique
Afin d'éviter toute concurrence d'autorité entre moteurs de stockage :
* **SQLite détient exclusivement l'état canonique :** La base transactionnelle locale SQLite est l'unique source de vérité pour le journal d'événements, l'état courant des connaissances, les révisions, les preuves, les permissions et les métadonnées des fichiers sources.
* **Index FTS5 intégré :** Lorsque l'index lexical plein texte (`FTS5` / BM25) est hébergé dans la même base SQLite que les tables canoniques, il participe directement aux transactions ACID SQLite et ne doit pas être traité comme un moteur externe désynchronisé.
* **Projections secondaires reconstruisibles :** Le **Graphe de connaissances** (exploité en mémoire ou via un moteur graphique dédié), les **index vectoriels** (embeddings quantifiés) et les éventuels index externes sont strictement des **projections dérivées asynchrones**. Ils ne détiennent aucune vérité propre et doivent pouvoir être intégralement détruits et reconstruits à partir de SQLite.

### 2.2. Conservation transactionnelle des fichiers sources et reprise bidirectionnelle *(Résolution Problématique 5)*
Une transaction SQLite ne garantissant pas l'atomicité des opérations sur le système de fichiers, tout fichier source (PDF, livre, image, capture capteur) suit un protocole déterministe en 5 étapes avec gestion de l'état intermédiaire `pending_file` :
1. **Zone temporaire isolée :** Le fichier entrant est écrit dans un répertoire temporaire (`tmp_ingest/`) hors du stockage canonique.
2. **Validation d'intégrité :** Calcul de l'empreinte cryptographique **SHA-256**, vérification du format et contrôle de lisibilité.
3. **Pré-enregistrement transactionnel (`pending_file`) :** Une transaction SQLite enregistre les métadonnées du document, son SHA-256, son chemin temporaire et son chemin cible définitif (`archive_sha256/<prefix>/<sha256>`) avec le statut `pending_file`.
4. **Déplacement atomique et passage à `committed` :** Le fichier est déplacé vers son chemin cible définitif, puis une seconde transaction SQLite valide le chemin définitif et passe le statut à `committed`.
5. **Reprise bidirectionnelle et détection des orphelins (déclenchement explicite) :** Si l'application s'interrompt entre l'étape 3 et l'étape 4, le fichier temporaire peut avoir déjà été déplacé vers le stockage définitif alors que la base affiche encore `pending_file`. Lors de la reprise au démarrage, le `RecoveryManager` inspecte toute entrée `pending_file` selon la matrice déterministe suivante :
   * **Cas A — Fichier présent au chemin définitif et SHA-256 valide :** Le déplacement a réussi avant la panne. Le `RecoveryManager` finalise simplement l'enregistrement SQLite en passant son statut à `committed` (sans déclarer le fichier absent).
   * **Cas B — Fichier présent uniquement en zone temporaire et SHA-256 valide :** Le déplacement n'a pas eu lieu. Le `RecoveryManager` exécute le déplacement vers le stockage définitif, vérifie le SHA-256 puis passe le statut à `committed`.
   * **Cas C — Fichier absent des deux emplacements ou SHA-256 invalide :** L'ingestion est annulée proprement (`aborted`), tout résidu corrompu est supprimé et une anomalie est journalisée.
   * **Détection des orphelins :** Une tâche déclenchée explicitement compare l'inventaire disque des originaux avec les entrées `committed` de SQLite afin d'isoler tout fichier orphelin.

---

## 3. Contrat complet d'Event Sourcing, d'ancrage et d'immuabilité

### 3.1. Structure de l'enveloppe événementielle et continuité stricte de séquence *(Résolution Problématique 1)*
L'attribut `AUTOINCREMENT` de SQLite garantit uniquement la monotonie, mais ne garantit pas l'absence de trous en cas d'échec ou de rollback d'insertion. L'architecture distingue donc formellement :
* la **monotonie** (garantie par la clé primaire croissante) ;
* la **continuité stricte sans aucun trou (`1, 2, 3... N`) des événements effectivement validés**, garantie applicativement et par contrainte transactionnelle.

#### Mécanisme d'attribution de `global_seq`
* Toute écriture dans `event_store` s'exécute dans une transaction exclusive (`BEGIN IMMEDIATE`).
* Une table de contrôle singleton `event_sequence_head(head_seq INTEGER NOT NULL, head_hash TEXT NOT NULL)` maintient l'état exact du dernier événement validé.
* À chaque insertion, le nouvel événement reçoit explicitement `global_seq = head_seq + 1` et `prev_event_hash = head_hash`. Un trigger SQLite `BEFORE INSERT ON event_store` vérifie que `NEW.global_seq == (SELECT head_seq + 1 FROM event_sequence_head)` et rejette toute insertion présentant un saut ou un doublon de séquence. En cas de rollback de la transaction, `head_seq` n'est pas incrémenté, garantissant l'absence absolue de trou parmi les événements validés.

#### Séparation des trois niveaux de versionnement
* `envelope_version` : version de la structure technique de l'enveloppe événementielle.
* `event_type_version` : version du schéma de la charge utile (*payload*) propre à un type d'événement.
* `cognitive_schema_version` : version du modèle de représentation des connaissances de Laya.

#### Schéma canonique d'un événement (`event_store`)
| Champ | Type / Format | Rôle et invariant |
|---|---|---|
| `global_seq` | `INTEGER PRIMARY KEY` (sans `AUTOINCREMENT`) | **Ordre global strictement continu et monotone** (`1, 2, 3... N`), attribué via `event_sequence_head` sous transaction `BEGIN IMMEDIATE`. |
| `event_id` | `TEXT UNIQUE NOT NULL` (UUIDv7) | Identifiant universel unique de l'événement, utilisé pour garantir l'idempotence lors des rejeux. |
| `stream_id` | `TEXT NOT NULL` | Identifiant pseudonyme non-identifiant de l'agrégat concerné (ex. `stream:<uuid_aleatoire>`). |
| `stream_seq` | `INTEGER NOT NULL` | Numéro de séquence continu local à l'agrégat (`UNIQUE(stream_id, stream_seq)`), empêchant les écritures concurrentes conflictuelles. |
| `occurred_at` | `TEXT NOT NULL` (ISO-8601 UTC) | Horodatage de création de l'événement (granulaire ou tronqué selon la classe de sensibilité). |
| `actor_ref` | `TEXT NOT NULL` | Référence pseudonyme ou rôle technique (`role:human_owner`, `role:reflection`, `role:policy_engine`), sans nom civil en clair. |
| `envelope_version` | `INTEGER NOT NULL` | Version de l'enveloppe technique. |
| `event_type` | `TEXT NOT NULL` | Nom sémantique de l'événement. |
| `event_type_version` | `INTEGER NOT NULL` | Version du format de `payload_json`. |
| `cognitive_schema_version` | `INTEGER NOT NULL` | Version du modèle cognitif cible. |
| `payload_json` | `TEXT NOT NULL` | Données métier de l'événement (chiffrées par clé dédiée si sensibles/personnelles). |
| `prev_event_hash` | `TEXT NOT NULL` | Empreinte SHA-256 de l'événement précédent (`global_seq - 1`). |
| `event_hash` | `TEXT NOT NULL` | Empreinte SHA-256 calculée sur l'ensemble des champs canoniques de l'événement courant + `prev_event_hash`. |
| `signature` | `TEXT NOT NULL` | **Signature cryptographique obligatoire** (HMAC-SHA256 ou ECDSA via clé matérielle Android Keystore / TPM) authentifiant l'enregistrement. |

### 3.2. Ancrage cryptographique externe et protection anti-rollback *(Résolution Problématique 2)*
La chaîne interne SHA-256 détecte une altération locale, mais ne suffit pas à empêcher le remplacement complet du fichier SQLite par une version antérieure (*rollback attack*) ou une réécriture totale par un attaquant ayant accès au fichier. L'architecture impose trois verrous supplémentaires :
1. **Signatures obligatoires :** Aucun événement n'est accepté sans une `signature` valide générée par une clé privée non exportable stockée dans le module matériel sécurisé (Android Keystore / TPM).
2. **Ancrage externe des points de contrôle (*External Checkpoints*) :** À chaque transaction critique (ou lot validé), un **manifeste de checkpoint** contenant (`head_seq, head_hash, state_root_hash, timestamp, signature`) est écrit hors de la base SQLite dans un stockage protégé indépendant (registre sécurisé Android Keystore / fichier scellé vérifié au démarrage et répliqué en append-only sur le dépôt de sauvegarde).
3. **Détection de retour arrière (*Anti-Rollback*) :** Au démarrage, le système compare le `head_seq` et le `head_hash` de la base SQLite avec le dernier checkpoint externe scellé. Si la base locale présente un `head_seq` inférieur ou un `head_hash` divergent, le système détecte un retour arrière ou un remplacement frauduleux, bloque toute écriture et déclenche une alerte de sécurité critique.

### 3.3. Cohérence transactionnelle, reprise exhaustive et reconstruction déterministe *(Résolutions Problématiques 6 et 7)*

#### 1. Atomicité dans SQLite et versionnement des projecteurs *(Problématique 6)*
* L'insertion dans `event_store`, la mise à jour de `event_sequence_head`, l'application dans les tables d'état courant (`claims`, `revisions`, `relations`), la mise à jour de l'index interne `FTS5` et l'inscription dans `applied_events` s'exécutent dans **une unique transaction SQLite (`BEGIN IMMEDIATE ... COMMIT`)**.
* **Versionnement obligatoire des projecteurs et algorithmes dérivés :** Pour garantir qu'un rejeu futur produise un état strictement identique ou maîtrisé, chaque projection enregistre dans une table `projection_metadata` :
  * `projector_version` (version de la logique de projection SQLite / Graphe) ;
  * `tokenizer_version` (version des règles de segmentation lexicale FTS5) ;
  * `embedding_model_id`, `embedding_model_version` et `quantization_params` (pour les index vectoriels).
* Si la version d'un algorithme ou d'un modèle d'embedding change, l'index correspondant est explicitement marqué `rebuild_required` et reconstruit intégralement depuis l'état canonique plutôt que de mélanger des vecteurs incompatibles.

#### 2. Contrôle exhaustif de cohérence après incident *(Problématique 7)*
Au démarrage ou sur commande explicite, le `RecoveryManager` ne se limite pas à vérifier le dernier `global_seq`, mais exécute une **vérification exhaustive en cinq contrôles** :
1. **Contrôle d'ancrage externe :** Vérification de `head_seq` et `head_hash` contre le dernier checkpoint externe scellé.
2. **Contrôle de continuité intégrale de `event_store` :** Vérification de l'absence de tout trou (`COUNT(*) == MAX(global_seq)` et `MIN(global_seq) == 1`), vérification de l'intégrité de chaque `event_hash`, du chaînage `prev_event_hash` et de chaque `signature` obligatoire.
3. **Contrôle exhaustif de `applied_events` :** Vérification d'une correspondance bijective exacte (`1 pour 1`, sans manque ni doublon) entre l'ensemble des `global_seq` de `event_store` et ceux de `applied_events`.
4. **Contrôle de correspondance état courant / état reconstruit :** Vérification de l'empreinte d'état (`state_root_hash`) calculée sur les tables courantes par rapport au checkpoint attendu (et déclenchement d'un rejeu complet en base temporaire de vérification en cas d'anomalie).
5. **Reprise des fichiers `pending_file` et synchronisation des projections externes :** Exécution de la reprise bidirectionnelle (§2.2) et réconciliation idempotente des projections externes dont `last_acked_global_seq < head_seq`.

### 3.4. Upcasting et événements inconnus (Politique Fail-Safe)
* **Chaîne d'upcasting déterministe :** Lors du rejeu d'événements anciens (`event_type_version < current_version`), des fonctions pures et versionnées (`upcaster_v1_to_v2`, etc.) transforment l'événement en mémoire avant projection, sans jamais altérer `event_store`.
* **Quarantaine des événements inconnus :** Tout `event_type` inconnu ou échec d'upcasting interrompt immédiatement le traitement sur le flux concerné, place l'événement en quarantaine, bascule l'agrégat en lecture seule et notifie le décisionnaire humain.

### 3.5. Effacement définitif, gestion des clés, métadonnées et séquence de purge *(Résolutions Problématiques 3, 4 et 8)*

Pour concilier l'immuabilité du journal événementiel avec l'effacement définitif de données personnelles ou sensibles (sur ordre humain), l'architecture applique un protocole combinant **pseudonymisation des métadonnées**, **crypto-shredding avec révocation irréversible** et **purge verrouillée**.

#### 1. Non-réidentification des métadonnées conservées dans le journal *(Problématique 8)*
Afin que les métadonnées structurelles d'un événement purgé ne permettent pas de relier l'événement à une personne physique :
* **Identifiants pseudonymes aléatoires :** `stream_id` et les identifiants d'entités utilisent exclusivement des UUIDv4 aléatoires opaques (jamais dérivés d'un nom, d'un téléphone ou d'un identifiant civil).
* **Table de correspondance chiffrée et destructible (`identity_mapping`) :** Le lien entre un UUID opaque et une identité réelle est stocké uniquement dans une table isolée `identity_mapping`, elle-même chiffrée par la clé personnelle `entity_key_id`. Lorsque cette clé est détruite, l'UUID dans `event_store` devient définitivement orphelin de toute identité.
* **Minimisation des champs en clair :** Le champ `actor_ref` n'enregistre que des rôles techniques génériques (`role:human_owner`, `role:agent_extract`), les motifs de purge sont codifiés (`PURGE_USER_REQUEST`) sans détail nominatif, et l'horodatage des événements sensibles est arrondi à la plage horaire ou journalière définie par la politique de confidentialité.

#### 2. Gestion stricte des clés et prévention de restauration d'anciennes clés *(Problématique 3)*
* **Séparation des sauvegardes :** Les clés de chiffrement (`keystore_vault`) ne sont **jamais sauvegardées dans le même conteneur** que la base SQLite ou les archives Dropbox. Elles résident dans un coffre matériel sécurisé (Android Keystore / TPM) ou un support de séquestre physique distinct.
* **Liste noire immuable des clés révoquées (`revoked_keys_registry`) :** Lorsqu'une clé `entity_key_id` est détruite, son empreinte publique (`key_fingerprint`) et son horodatage de révocation sont inscrits dans un registre de révocation signé et répliqué dans les checkpoints externes.
* **Blocage de restauration d'ancienne sauvegarde :** Si une ancienne sauvegarde contenant une clé déjà révoquée est ultérieurement montée ou importée, le moteur vérifie systématiquement le `revoked_keys_registry` avant tout déchiffrement, refuse l'utilisation de la clé révoquée et purge immédiatement sa copie.

#### 3. Ordre strict des opérations et verrouillage pendant la purge *(Problématique 4)*
Un effacement définitif exécute une **machine à états de purge transactionnelle** en 6 étapes ordonnées :
1. **Verrouillage immédiat (`PURGE_LOCKED`) :** L'entité et son `stream_id` passent immédiatement en statut `PURGE_LOCKED`. Toute requête de lecture, de recherche (SQLite, FTS5, Graphe, Vecteurs) ou d'export portant sur cet identifiant est **bloquée par le Policy Engine** dès la milliseconde de déclenchement.
2. **Enregistrement de l'événement `DataPurgeInitiated` :** Inscription dans `event_store` et mise à jour du registre de révocation.
3. **Destruction cryptographique de la clé :** Effacement sécurisé de `entity_key_id` dans le coffre matériel (`keystore_vault`) et effacement de l'entrée correspondante dans `identity_mapping`.
4. **Purge des projections et fichiers associés :** Suppression physique des entrées dans les tables courantes, `FTS5`, le graphe, les index vectoriels et les fichiers sources liés à cette clé.
5. **Purge ou régénération des sauvegardes locales actives :** Suppression ou ré-encapsulation des snapshots locaux actifs contenant les anciennes copies.
6. **Clôture et vérification (`DataPurgeCompleted`) :** Une vérification automatique confirme l'absence de la clé, l'impossibilité de déchiffrer les payloads historiques, l'absence de résidus dans les index et la mise à jour des sauvegardes. Ce n'est qu'après cette vérification réussie que l'événement `DataPurgeCompleted` est enregistré et que l'effacement est déclaré terminé.

---

## 4. Cloisonnement épistémique, délibération et protection contre la contamination

### 4.1. Cycle cognitif en quatre sas (Droits d'accès stricts)
La séparation entre création, réflexion et consolidation est appliquée par des droits d'accès techniques et des statuts épistémiques inviolables :

| Sas cognitif | Droits d'accès techniques | Règles et invariants épistémiques |
|---|---|---|
| **1. Production libre (Sandbox)** | **Aucune écriture** dans la mémoire canonique. | Génération d'hypothèses, simulations et code expérimental. Toute production reçoit obligatoirement le statut `hypothèse`. |
| **2. Réflexion critique & Débat** | **Lecture seule** sur la mémoire canonique. | Confrontation aux sources primaires, tests exécutables de falsification, relevé des contradictions et des incertitudes. |
| **3. Dossier de validation** | Écriture uniquement dans la file d'attente `validation_queue`. | Paquet structuré contenant : preuves vérifiables, provenance exacte, limites de validité, score de confiance calibré et statut de validation requise. |
| **4. Intégration canonique** | **Écriture transactionnelle** via `event_store`. | Réservée aux dossiers ayant franchi les critères de validation (dont l'accord humain souverain pour toute connaissance nouvelle ou évolution structurelle). |

* **Distinction Confiance vs Validation :** Un score de confiance calibré (évalué indépendamment sur des jeux de tests propres à chaque domaine, sans jamais qu'un module ne puisse s'auto-évaluer comme fiable) **n'est pas une preuve et ne vaut jamais validation**.
* **Contestabilité permanente :** Toute connaissance consolidée peut être réexaminée face à de nouvelles preuves sans perte de son historique antérieur.

### 4.2. Délibération multi-agents horizontale et droit à l'indécidabilité
1. **Isolement initial et boucle multi-tours :** Les agents spécialisés produisent leurs analyses séparément en sandbox avant d'être confrontés par des tests exécutables déterministes.
2. **Séparation des 4 rôles :** Aucune IA ne joue le rôle de juge omniscient. Le système distingue : (1) l'**organisateur** (structuration des tours), (2) les **analystes** (experts de domaine), (3) le **vérificateur déterministe** (exécution de code, calculs et vérification contre SQLite), et (4) l'**autorité humaine** (arbitrage final).
3. **Indécidabilité explicite :** Lorsque les preuves sont insuffisantes ou contradictoires, le système doit conclure `données insuffisantes` ou `désaccord non résolu` et conserver les hypothèses concurrentes.

---

## 5. Sécurité déterministe, Charte fondamentale et Confidentialité Cloud

### 5.1. Protection cryptographique de la Charte fondamentale et mode dégradé
* **Garanties techniques :** La Charte fondamentale est montée en **lecture seule stricte** pour tous les agents, signée cryptographiquement, versionnée et soumise à l'autorisation explicite du décisionnaire humain pour toute modification.
* **Comportement en cas d'inaccessibilité ou corruption (*Fail-Closed*) :** Si l'intégrité ou la version de la Charte ne peut pas être vérifiée, le *Policy Engine* bloque par défaut toutes les actions. Seules trois opérations restent autorisées dans cet état :
  1. le **diagnostic système** ;
  2. la **lecture des journaux d'audit** ;
  3. la **procédure de restauration contrôlée** à partir d'une sauvegarde hors ligne dont l'authenticité cryptographique a été préalablement vérifiée.

### 5.2. Policy Engine déterministe et interception exhaustive
* Le *Policy Engine* est un composant logiciel déterministe (non-LLM) qui valide chaque intention d'action avant exécution.
* **Interception sans contournement :** Aucune voie d'exécution ne doit pouvoir contourner le *Policy Engine*, y compris les extensions futures, plugins, scripts externes, appels JNI, appels système directs ou bus IPC.
* **Sécurité physique indépendante :** Sur le futur corps robotique (NVIDIA Thor + Jetson + FPGA), des dispositifs matériels indépendants (FPGA, relais de puissance, limiteurs de couple/vitesse, circuits d'arrêt d'urgence câblés) conservent l'autorité physique absolue indépendamment du cerveau cognitif.

### 5.3. Confidentialité Cloud et évaluation dynamique des capacités locales
* **Contrôle pré-transfert Cloud :** L'anonymisation simple ne suffisant pas à écarter le risque de réidentification, toutes les données (y compris les extraits documentaires et résultats intermédiaires) font l'objet d'une **classification de sensibilité** et d'un contrôle strict avant tout transfert vers le Cloud (Gemini) : autorisation explicite pour les données sensibles, minimisation maximale, blocage absolu des clés/secrets et de la Charte.
* **Capacité locale à démontrer :** Le fonctionnement 100 % local et hors-ligne (Realme GT2 / Gemma 4 E4B puis robot) est évalué dynamiquement en temps réel selon la RAM, le calcul, la batterie, les dépendances et les outils réellement disponibles.

---

## 6. Matrice de résolution des 8 garanties techniques complémentaires (v0.2 -> v0.3)

| # | Problématique identifiée dans la v0.2 | Mécanisme de résolution spécifié dans cette v0.3 | Section |
|---|---|---|---|
| **1** | Séquence globale sans aucun trou (`AUTOINCREMENT` insuffisant) | Distinction monotonie/continuité + table singleton `event_sequence_head` sous transaction `BEGIN IMMEDIATE` + trigger `BEFORE INSERT` strict. | §3.1 |
| **2** | Ancrage cryptographique du journal et prévention du rollback | Signatures matérielles obligatoires + ancrage externe des checkpoints scellés hors SQLite + vérification anti-rollback au démarrage. | §3.2 |
| **3** | Gestion des clés et prévention de restauration d'anciennes clés | Coffre de clés séparé des sauvegardes + registre signé de révocation (`revoked_keys_registry`) bloquant toute réutilisation d'ancienne clé. | §3.5.2 |
| **4** | Ordre des opérations et verrouillage pendant l'effacement | Machine à états de purge en 6 étapes avec verrouillage immédiat `PURGE_LOCKED` avant destruction de clé, purge des index/sauvegardes et vérification finale `DataPurgeCompleted`. | §3.5.3 |
| **5** | Reprise bidirectionnelle après déplacement d'un fichier `pending_file` | Inspection comparative au démarrage par empreinte SHA-256 entre chemin définitif et zone temporaire (finalisation directe à `committed` si le fichier définitif est déjà en place). | §2.2 |
| **6** | Reconstruction déterministe et versionnement des projecteurs | Table `projection_metadata` enregistrant `projector_version`, `tokenizer_version`, `embedding_model_version` et paramètres de quantification, avec invalidation `rebuild_required`. | §3.3.1 |
| **7** | Contrôle exhaustif de cohérence après incident | Audit complet en 5 étapes par `RecoveryManager` : ancrage externe, continuité sans trou ni altération de `event_store`, bijection `applied_events`, hash d'état reconstruit et reprise fichiers/projections. | §3.3.2 |
| **8** | Effacement des métadonnées identifiantes dans le journal | Identifiants pseudonymes aléatoires (`stream:<uuid>`), table `identity_mapping` chiffrée et détruite lors de la purge, rôles génériques et troncature temporelle. | §3.5.1 |

