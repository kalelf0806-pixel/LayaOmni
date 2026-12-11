# Import terminologique Loterre et rappel hybride — v1

## Périmètre

Cette tranche ajoute deux composants purs à `:cognition-core`. Elle ne dépend ni d'Android, ni de Room/SQLite, ni du coffre historique, ni d'un fournisseur d'embeddings ou d'un accès réseau. Elle ne déclenche aucune tâche différée.

## Import Loterre / SKOS

Entrée : une chaîne JSON représentant un tableau de nœuds, un objet contenant `@graph`, `graph`, `concepts` ou la structure Loterre réelle `noeuds` (table URI → nœud), ou un nœud unique. Les graphes Loterre mixtes sont parcourus intégralement, mais seuls les nœuds typés `Concept` deviennent des `CognitiveConcept` ; les ressources bibliographiques, groupes, licences et types d'étude sont comptés comme nœuds non conceptuels ignorés, et leurs URI restent des cibles externes lorsqu'une relation les référence. Les formes JSON-LD courantes des littéraux (`@language` / `@value`), des cartes de langues et des tableaux sont acceptées.

`LoterreThesaurusImporter.importGraph(json, recordedAt)` produit :

- des `CognitiveConcept` avec URI canonique inchangée dans `externalUris["loterre"]`, libellés et définitions multilingues ;
- des `CognitiveRelation` typées :
  - `skos:broader` → `BROADER_THAN` ;
  - `skos:narrower` → `NARROWER_THAN` ;
  - `skos:related` → `RELATED_TO` ;
  - `skos:exactMatch` → `EQUIVALENT_TO` ;
- une provenance terminologique dédiée, indexée par identifiant de concept, qui conserve les libellés préférés, alternatifs et masqués, les définitions, `domain`, `semCategory`, `inScheme` et le drapeau `deprecated` (y compris les littéraux typés `xsd:boolean`), ainsi que l'ensemble des littéraux même si plusieurs valeurs partagent la même langue ;
- une table explicite des URI de cibles externes qui ne sont pas des nœuds du graphe importé.

Les identifiants de concepts et de relations sont déterministes, dérivés des URI et du type d'arête. `recordedAt` est fourni par l'appelant : aucun horodatage courant n'est généré. Les relations ont une provenance source stable. L'importeur ne crée ni `MemoryEpisode` ni `CognitiveClaim`.

Les URI absentes/relatives/invalides, les nœuds Concept sans libellé, les URI de concept dupliquées et les auto-relations font échouer l'import complet. Les objets de relation sans clé URI explicite sont traités comme métadonnées descriptives et ne sont jamais interprétés comme des URI textuelles ; une clé URI présente mais malformée provoque un rejet. Les relations vers des URI externes sont conservées sous forme d'arêtes et de références explicites, sans inventer de nœud sans libellé.

## Rappel hybride

### Contrat de projection vectorielle

`VectorEmbeddingRecord` porte :

- `subjectId` ;
- `contentFingerprint`, SHA-256 du texte canonique encodé exact de la révision ;
- `encoderId` et `encoderVersion` ;
- `dimension` ;
- `vector: FloatArray`.

Le vecteur est copié à l'entrée et à la lecture. Les dimensions doivent correspondre à la longueur réelle ; toute valeur NaN ou infinie est rejetée. Le moteur vérifie l'empreinte contre le document canonique courant, puis l'identité/version/dimension de l'encodeur demandé. Les vecteurs obsolètes, orphelins, dupliqués, de dimension incompatible ou de norme nulle sont exclus et signalés dans `excludedVectors`.

### Recherche et ordre explicite

`CognitiveHybridRetriever` calcule le cosinus sur l'ensemble des vecteurs compatibles fournis, et non uniquement sur les documents lexicalement candidats.

Les signaux ne sont jamais additionnés dans un score opaque :

- `cosineSimilarity` : similarité vectorielle ;
- `lexicalScore` : couverture des termes normalisés ;
- `conceptualScore` : couverture des identifiants de concepts demandés.

En mode hybride, l'ordre déterministe est cosinus décroissant, puis score lexical, score conceptuel et identifiant stable. En mode dégradé, l'ordre est score lexical, score conceptuel puis identifiant stable. Ces règles d'ordre sont explicites ; les trois mesures restent présentes séparément dans chaque résultat.

### Mode dégradé observable

L'absence d'embedder, l'incompatibilité de sa politique, une exception d'encodage, un vecteur de requête invalide, un index vide ou l'absence de vecteur compatible entraîne `DEGRADED_LEXICAL_ONLY`. Le rapport donne le motif de repli et les exclusions vectorielles. La recherche lexicale/conceptuelle continue sans dépendre de l'index.

## Tests attendus

Les tests couvrent la structure réelle `context`/`total_noeuds`/`noeuds` et un extrait réel du corpus Loterre (concepts obsolètes, relations simples et tableaux, exactMatch externes), l'encodage canonique de chaque concept/relation importé, stabilité des identifiants/imports, langues et définitions multiples, cardinalités des quatre relations, cibles externes, rejet des données malformées et auto-relations ; empreinte, obsolescence, encodeur/dimension, vecteurs non finis, recherche vectorielle globale, scores séparés, doublons/orphelins, norme nulle, pannes d'embedder et repli lexical observable.

## Limites explicites

Le module ne télécharge pas Loterre et ne lit pas de fichier. L'appelant fournit les octets/texte et l'horodatage de provenance. Il ne génère pas d'embeddings : l'interface `CognitiveQueryEmbedder` est un point d'injection pour un adaptateur externe. La persistance des projections et leur reconstruction depuis la base canonique restent des responsabilités de l'adaptateur de stockage.
