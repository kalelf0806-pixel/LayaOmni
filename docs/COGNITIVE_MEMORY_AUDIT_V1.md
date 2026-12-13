# LayaOmni — Audit initial du coffre mémoire v1

**Périmètre :** archive `LayaOmni(3).zip`, commit GitHub `784741437f91d5aa5080086d164f12e0427bb39c`.  
**Statut :** audit statique en lecture seule ; aucune donnée utilisateur inspectée, aucune migration, aucun changement de comportement.  
**Branche :** `cognitive-memory-audit-v1`.

## 1. Architecture constatée

Le coffre mémoire examiné est principalement implémenté dans `CognitiveMemoryVault.kt` (518 lignes). Il utilise une table SQLite FTS5 `memory_fts` pour stocker directement les champs `trace_id`, `created_at`, `domaine`, `entites`, `mots_cles`, `liens_assoc`, `statut`, `valence`, `source_ref` et `contenu`.

Deux fichiers annexes sont alimentés :
- `memoire_journal.md` : journal textuel ajouté à la suite des opérations ;
- `embeddings.jsonl` : vecteurs ajoutés en append-only, un enregistrement JSON par trace.

Le coffre est distinct de la base Room `laya_unified.db`, laquelle contient les rapports scientifiques, conversations sauvegardées, états de quotas IA et compétences. Il ne faut donc pas confondre la base Room et le stockage cognitif FTS.

## 2. Constats vérifiables

### M1 — Les connaissances ne sont pas encore des objets épistémiques typés

Les données persistées sont des traces avec plusieurs champs textuels. `sourceRef` est une chaîne libre ; aucune entité structurée dédiée ne distingue source, preuve, observation, hypothèse, inférence et affirmation. Les liens sont également stockés dans une chaîne libre `liens_assoc`.

**Conséquence :** provenance, contradiction, validité temporelle et statut de preuve ne peuvent pas être interrogés de manière fiable comme des relations de domaine.

### M2 — L'identifiant de trace est raccourci

`addTrace` produit un UUID puis conserve ses dix premiers caractères comme `traceId`. Cela réduit l'espace d'identifiants et ne montre pas de mécanisme explicite de détection/résolution de collision au niveau du domaine.

**Conséquence :** utiliser un identifiant stable complet, vérifier l'unicité et dissocier les identifiants de domaine des rowids SQLite.

### M3 — Les projections annexes sont en mode best-effort, sans état de synchronisation

Après l'insertion SQLite, `addTrace` appelle `appendToJournal` puis `appendEmbedding`. L'écriture du journal et celle de l'embedding interceptent leurs exceptions et ne font pas échouer l'insertion canonique.

**Conséquence :** cela peut être acceptable si ces fichiers sont explicitement considérés comme projections reconstructibles. En revanche, aucun état de projection, curseur de rattrapage ou mécanisme de reconstruction complet n'est visible dans ce coffre. Le journal ne doit pas être présenté comme une sauvegarde canonique fiable.

### M4 — La suppression ne constitue pas un effacement complet

`deleteTrace` supprime la ligne FTS, puis ajoute au journal une entrée `[SUPPRIMÉ]` contenant le domaine, l'identifiant et jusqu'à 120 caractères du contenu. Le fichier `embeddings.jsonl` n'est pas réécrit ni expurgé.

**Conséquence :** la suppression laisse subsister des données dérivées et un extrait du contenu dans le journal. C'est incompatible avec une garantie d'effacement global. Il faut distinguer audit sans contenu, rétention légale éventuelle et effacement effectif des projections/sauvegardes.

### M5 — La mise à jour peut laisser un embedding obsolète

`updateTraceContent` modifie `contenu` dans FTS et ajoute un événement au journal, mais ne recalcule ni ne marque comme obsolète le vecteur précédent. Le fichier d'embeddings étant append-only, aucune invalidation de version n'est visible.

**Conséquence :** la recherche hybride peut classer une trace modifiée à partir de la représentation vectorielle de son ancien contenu.

### M6 — Le chargement des embeddings relit tout le fichier

`loadEmbeddingVectors` lit toutes les lignes de `embeddings.jsonl` et construit une map `traceId → vecteur`. Les doublons de traceId sont implicitement résolus par le dernier élément rencontré. Le format n'enregistre pas visiblement le fournisseur, le modèle, la version de l'encodeur, la dimension attendue ni la révision du contenu encodé.

**Conséquence :** coût croissant avec le volume et risque de comparer des vecteurs incompatibles ou périmés. La dimension et la version de l'encodeur doivent être des métadonnées explicites ; les vecteurs restent des projections supprimables et reconstructibles.

### M7 — Le rappel sémantique est limité aux candidats lexicaux

`recallRelevant` construit d'abord un ensemble de candidats par FTS5 (requêtes AND puis OR). Si un embedder et des vecteurs existent, la similarité cosinus ne reclasse que cet ensemble. Elle ne recherche pas dans l'ensemble du corpus vectoriel.

**Conséquence :** il s'agit d'un reranking hybride de candidats lexicaux, pas d'une recherche vectorielle globale. Cette limite doit être explicitée dans les diagnostics et évaluations de rappel.

### M8 — Les statuts et la valence sont trop peu structurés

Le statut est une chaîne libre normalisée en majuscules, avec une valeur par défaut `ACTIF`. La valence est un entier ramené dans l'intervalle 1..5. Le code de rappel privilégie le statut `ACTIF`.

**Conséquence :** le statut mélange potentiellement état de cycle de vie, approbation et état épistémique. La valence ne doit pas être interprétée comme vérité, confiance ou qualité de preuve. Ces dimensions doivent être séparées.

### M9 — Précision temporelle limitée

La date de création est une chaîne formatée `yyyy-MM-dd HH:mm`, sans fuseau ni précision de secondes/millisecondes dans la valeur persistée.

**Conséquence :** elle ne permet pas de distinguer proprement heure de l'événement, acquisition, enregistrement et validité. Prévoir des instants normalisés et des temporalités distinctes.

### M10 — Migration historique à sécuriser

`ensureLegacyDbMigrated` positionne son drapeau `legacyDbMigrationDone` avant la fin de l'opération. En cas d'échec, il n'y a pas de nouvelle tentative dans la même instance. Si la base historique et la base renommée coexistent, la base renommée est ignorée. Le repli copie puis supprime le fichier source sans vérification d'empreinte visible.

**Conséquence :** ne pas modifier ce mécanisme sans protocole de sauvegarde, vérification, reprise et restauration testée.

## 3. Ce qui fonctionne déjà et doit être conservé

- Recherche lexicale FTS5 avec échappement des tokens.
- Repli lexical quand aucun embedder ou vecteur n'est disponible.
- Séparation entre coffre FTS et base Room applicative.
- Archivage logique plutôt que suppression automatique lors de la consolidation.
- Limitation de la quantité de texte rappelée pour le contexte.
- Journalisation technique des échecs de projection.

Ces mécanismes constituent une base utile ; ils doivent être renforcés plutôt que remplacés en bloc.

## 4. Risques et priorités

| Priorité | Sujet | Action avant toute migration |
|---|---|---|
| P0 | Suppression et données résiduelles | Définir la politique d'effacement, cartographier toutes les copies et ajouter des tests d'effacement |
| P0 | Sauvegarde/restauration | Prouver la restauration d'une copie avant migration ; vérifier les empreintes |
| P1 | Identité et provenance | Identifiants complets, sources et preuves structurées, révisions |
| P1 | Embeddings obsolètes | Versionner les vecteurs par révision de contenu et encodeur ; invalidation/reconstruction |
| P1 | Cohérence des projections | Canonique transactionnel + outbox/rebuild explicite ou génération déterministe |
| P2 | Recherche hybride | Évaluer rappel/précision sur corpus de tests ; mesurer séparément FTS et similarité |
| P2 | Temporalité et statut | Séparer dates, cycle de vie, statut épistémique et valence |

## 5. Limites de cet audit

Cet audit est statique et porte sur le code contenu dans l'archive et le commit indiqués. Il ne prouve pas le comportement de l'application en production, l'état réel des fichiers sur un téléphone, ni la présence de données incohérentes dans une installation. Les performances et les migrations doivent être validées sur des copies de bases synthétiques puis sur une sauvegarde vérifiée, jamais directement sur les données uniques de l'utilisateur.

## 6. Ordre de réalisation recommandé

1. Créer un jeu de données synthétique reproduisant les opérations add, recall, update, archive, delete, backup, restore et migration.
2. Ajouter des tests de caractérisation du coffre actuel sans changer sa logique. La suite doit injecter un échec au milieu de la migration, vérifier qu'une nouvelle tentative dans la même instance reprend correctement sans déclarer prématurément la migration terminée, puis prouver qu'une seconde exécution est idempotente.
3. Vérifier par SHA-256 que la destination est strictement identique à la source avant toute suppression du fichier historique. Un hash absent, impossible à calculer ou différent doit bloquer la suppression ; le test doit vérifier que la source reste intacte et que la reprise reste possible.
4. Définir le modèle de domaine pur, les identifiants et la politique de suppression.
5. Construire un adaptateur de lecture qui transforme les traces existantes en objets candidats sans inventer les champs absents.
6. Implémenter les projections versionnées et leur reconstruction.
7. Concevoir seulement ensuite une migration additive et réversible.
