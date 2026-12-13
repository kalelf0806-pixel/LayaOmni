# LayaOmni — Architecture cognitive de référence

**Version :** 0.1 — 10 décembre 2026  
**Statut :** première architecture cible et diagnostic initial du code fourni.  
**Périmètre :** mémoire, apprentissage multi-source, recherche scientifique, raisonnement, évolution cognitive, résilience logicielle et portabilité.

> Ce document définit une cible d'architecture. Il ne prétend pas que les mécanismes cognitifs humains sont déjà reproduits par le logiciel. Les théories issues des ouvrages sont des modèles scientifiques complémentaires, parfois concurrents ; leur traduction informatique doit rester explicite, testable et révisable.

---

## 1. Finalité

LayaOmni doit évoluer d'un assistant qui sollicite des modèles externes vers un système cognitif capable de :

- acquérir des connaissances à partir de documents scientifiques, des interactions avec son utilisateur, de ses perceptions et actions dans l'environnement, et de services externes ;
- encoder, organiser, relier, retrouver et réviser ces connaissances ;
- distinguer observation, témoignage, source documentaire, hypothèse, inférence et conclusion étayée ;
- raisonner localement à partir de connaissances déjà acquises ;
- identifier ses lacunes et rechercher uniquement ce qui lui manque ;
- apprendre de ses erreurs et améliorer ses méthodes, sous validation et avec possibilité de retour arrière ;
- préserver mémoire, identité fonctionnelle, compétences et état cohérent malgré les pannes de modèles, de réseau, de stockage ou de matériel ;
- fonctionner sur Android, Windows, Linux, différentes architectures CPU/GPU/NPU et, à terme, un robot humanoïde.

Le cloud est une ressource d'acquisition et de calcul, pas le siège obligatoire de la mémoire ou du raisonnement.

## 2. Corpus documentaire analysé

L'archive `txt.zip` contient huit ressources. Les titres et éditions ont été relevés dans les fichiers fournis.

| Ressource | Contribution principale à étudier |
|---|---|
| *Cognitive Neuroscience*, Gazzaniga, Ivry, Mangun, Bassett et Phelps (copyright 2025) | Systèmes cérébraux, perception, attention, action, mémoire, émotion et contrôle cognitif. |
| *The Oxford Handbook of Human Memory: Foundations and Applications*, vol. 1 et 2, Michael J. Kahana et Anthony D. Wagner (éd.), 2024 | Panorama des théories et données sur mémoire épisodique, abstraction, mémoire procédurale, apprentissage perceptif et associatif, mémoire de travail, encodage, récupération, consolidation, interférence, métacognition, mémoire prospective et erreurs mnésiques. |
| *Working Memory, Thought, and Action*, Alan Baddeley, 2007 | Boucle phonologique, système visuo-spatial, administrateur central, buffer épisodique, contrôle de l'action et interactions entre mémoire de travail et mémoire à long terme. |
| *How to Build a Brain: A Neural Architecture for Biological Cognition*, Chris Eliasmith, 2013 | Architecture neuronale computationnelle, représentations sémantiques, contrôle, mémoire/apprentissage, architecture des pointeurs sémantiques et évaluation de théories cognitives. |
| *The Soar Cognitive Architecture*, John E. Laird, 2012 | Architecture cognitive générale, espaces de problèmes, impasses et sous-états, chunking, apprentissage par renforcement, mémoire sémantique et épisodique. |
| *A Cognitive Robotic System Based on the Soar Cognitive Architecture*, Scott D. Hanford, 2011 | Mise en œuvre d'une architecture cognitive pour navigation, recherche et cartographie robotique. |
| *Building Generative AI Agents Using LangGraph, AutoGen, and CrewAI*, Tom Taulli et Gaurav Deshmukh, 2025 | Orchestration d'agents et workflows ; source d'ingénierie logicielle, non théorie de la mémoire humaine. |
| `loterre_memoire_complet.json` | Thésaurus structuré bilingue de concepts de la mémoire, avec identifiants URI, libellés, définitions, hiérarchies et relations sémantiques. |

### Précision bibliographique importante

L'archive ne contient pas l'ouvrage *The Oxford Handbook of Memory* édité par Endel Tulving et Fergus Craik évoqué initialement. Elle contient *The Oxford Handbook of Human Memory: Foundations and Applications* (2024), édité par Michael J. Kahana et Anthony D. Wagner. C'est cette ressource qui est retenue pour le travail présent. Elle ne doit pas être présentée comme le même ouvrage.

### Structure du JSON Loterre

Le fichier est syntaxiquement valide et sa racine comporte `context`, `total_noeuds` et `noeuds`. Il contient 5 021 entrées. Il s'agit d'une structure de type JSON-LD/graphique sémantique, pas d'un tableau plat : les propriétés `type` peuvent être des objets ou des listes, les nœuds ont des URI et des relations comme `broader`, `narrower`, `related`, `exactMatch`, ainsi que des libellés et définitions en français et en anglais. Le parseur devra donc gérer les cardinalités variables et conserver les URI d'origine.

---

## 3. Principes d'architecture non négociables

1. **Mémoire indépendante des modèles.** Aucun modèle (Gemini, Gemma ou futur modèle) ne possède la mémoire canonique.
2. **Noyau indépendant de la plateforme.** Les contrats cognitifs ne dépendent ni d'Android ni d'un fournisseur de modèle.
3. **Apprentissage multi-source.** Aucune source unique n'est l'autorité universelle.
4. **Provenance conservée.** Toute connaissance exploitable doit pouvoir remonter à ses éléments justificatifs.
5. **Épistémologie explicite.** Une hypothèse, une observation et un fait corroboré ne sont jamais fusionnés silencieusement.
6. **Évolution réversible.** Les nouveaux modèles de mémoire, stratégies de raisonnement et compétences sont versionnés, testés, approuvés et annulables.
7. **Résilience par conception.** Les fallbacks logiciels sont indépendants autant que possible des composants qu'ils remplacent.
8. **Budget cognitif et énergétique commun.** Toute opération évalue ses coûts, sa durée, son incertitude et ses conséquences avant exécution.
9. **Pas d'autonomie implicite.** Apprentissage hors session, synchronisation, téléchargement et nettoyage autonomes sont des capacités distinctes, configurables individuellement, désactivées par défaut.
10. **Sécurité physique séparée.** Le cerveau propose et planifie ; un contrôleur robotique indépendant conserve l'autorité temps réel sur les actionneurs et les arrêts de sécurité.

## 4. Architecture cible en couches

### 4.1 Adaptation plateforme et environnement

- Détection dynamique des ressources réellement disponibles : mémoire, CPU, GPU, NPU, accélérateurs, stockage, batterie, température, connectivité et capacités des capteurs.
- Adaptateurs propres à Android, Windows, Linux, puis plateformes robotiques.
- Profil d'environnement : mobile, poste de travail, cloud, robot connecté, robot hors ligne, mode dégradé ou situation critique.
- Contrats de capteurs et actionneurs ; les pilotes matériels restent hors du noyau cognitif.

### 4.2 Supervision de résilience et de ressources

- Health Monitor : disponibilité, intégrité, latence, dérive et erreurs des composants.
- Fallback Manager : bascule vers modèle, compétence, index, stockage ou mode alternatif.
- Energy & Cognitive Budget Manager : estime coût énergétique, mémoire, calcul, temps, capacité cognitive, probabilité de réussite et coût d'échec.
- Recovery Manager : checkpoints, reprise idempotente, journal d'événements et restauration d'un état cohérent.
- Autonomy Manager : politiques et permissions indépendantes pour les quatre fonctions autonomes.

### 4.3 Acquisition multi-source

Quatre familles de sources convergent vers un pipeline d'acquisition commun :

1. **Recherche scientifique et documentaire** : articles, livres, bases, normes, documentation, données ouvertes.
2. **Interactions avec l'utilisateur** : explications, corrections, objectifs, démonstrations, préférences et retours d'expérience.
3. **Interactions avec l'environnement** : observations visuelles, audio, spatiales, événements, actions et conséquences observées.
4. **Modèles et services externes** : Gemini, autres modèles, API et outils spécialisés.

Chaque entrée est identifiée par sa source, son contexte, son horodatage, ses conditions de collecte, ses droits d'utilisation et son niveau de confiance initial. L'ingestion ne signifie pas validation.

### 4.4 Espace de travail cognitif

Conçu en s'inspirant prudemment des modèles de mémoire de travail de Baddeley :

- maintien temporaire des informations pertinentes ;
- contrôle attentionnel et sélection des objectifs ;
- traitement de représentations verbales, visuo-spatiales et multimodales ;
- buffer d'intégration pour relier informations présentes et connaissances de long terme.

Ces fonctions sont des rôles logiciels à tester, pas une affirmation de reproduction neuronale littérale.

### 4.5 Systèmes de mémoire différenciés

- **Épisodique** : événements vécus, interactions, contexte temporel et spatial, actions et résultats.
- **Sémantique** : concepts, faits, relations, définitions et modèles du monde.
- **Procédurale** : compétences, séquences d'opérations et méthodes validées.
- **Prospective** : intentions, objectifs différés et conditions de reprise, sous contrôle des permissions.
- **Perceptive** : représentations et régularités extraites des modalités sensorielles.
- **Autobiographique / continuité** : historique de l'évolution du système, versions, décisions et événements significatifs.
- **Mémoire de travail** : contenu temporaire, non confondu avec le stockage persistant.

Ces catégories ne doivent pas être codées comme des silos étanches : une même expérience peut contribuer à plusieurs systèmes, avec des liens explicites.

### 4.6 Graphe de connaissances et registre de preuves

Le graphe relie des entités, concepts, événements, affirmations, sources, observations, hypothèses, règles, modèles et compétences.

Il faut distinguer :

- **Affirmation** : proposition qui peut être évaluée.
- **Élément de preuve** : document, mesure, observation ou témoignage qui soutient ou conteste l'affirmation.
- **Inférence** : raisonnement qui relie des prémisses à une conclusion.
- **Connaissance retenue** : affirmation dont le statut et les conditions de validité sont explicités.

Relations utiles : soutient, contredit, dérive de, observé dans, valable sous condition, remplace, équivalent à, partie de, cause possible de, utilisé par.

Le moteur ne doit pas réduire la vérité à un score unique. Il doit présenter les preuves, leur qualité, leur indépendance, leur actualité, les contre-exemples et les limites de généralisation.

### 4.7 Raisonnement et métacognition

Plusieurs approches doivent coexister :

- déduction et vérification de contraintes ;
- induction et généralisation prudente ;
- raisonnement causal et contrefactuel ;
- raisonnement probabiliste et gestion d'incertitude ;
- analogie et association ;
- planification par objectifs et espaces de problèmes, inspirée de Soar ;
- détection d'impasse, décomposition en sous-problèmes et reprise ;
- évaluation métacognitive : ce que le système sait, ignore, suppose et doit vérifier.

Un orchestrateur sémantique (Gemini Decision ou décision locale) choisit les capacités adaptées. Un registre commun décrit les capacités réellement disponibles. Les règles déterministes restent utiles pour la validation, la sécurité, les budgets et les invariants, mais ne doivent pas remplacer la compréhension sémantique de la demande par une succession rigide de mots-clés.

### 4.8 Évolution cognitive

- Détection de lacunes et de contradictions.
- Proposition de nouvelles représentations, index, stratégies, compétences et méthodes.
- Expérimentation en espace isolé.
- Évaluation sur jeux de tests et cas adversariaux.
- Comparaison avec la version de référence.
- Validation selon permissions et niveau de risque.
- Déploiement progressif, suivi, rollback et conservation des preuves de validation.

L'évolution ne doit jamais modifier silencieusement les connaissances canoniques ni les protections de sécurité.

---

## 5. Modèle canonique d'une connaissance

Une première proposition de contrat de données (à détailler avant migration) :

- `id`, `record_type`, `schema_version` ;
- `content` et représentations structurées disponibles ;
- `memory_system` et `modality` ;
- `source_id`, `source_kind`, `source_uri`, `source_version` ;
- `observed_at`, `acquired_at`, `valid_from`, `valid_until` ;
- `context` (lieu, tâche, environnement, conditions) ;
- `epistemic_status` : observation, témoignage, document, hypothèse, inférence, corroborée, contestée, obsolète ;
- `confidence` avec méthode de calibration, et non simple nombre généré par un LLM ;
- `evidence_refs`, `supports`, `contradicts`, `derived_from` ;
- `scope_conditions`, `known_exceptions`, `uncertainties` ;
- `relations` vers concepts, épisodes, personnes, objets, lieux, compétences ;
- `embedding_ref` et version de l'encodeur, si disponibles ;
- `integrity_hash`, `created_by`, `updated_by`, `revision` ;
- politique de conservation, consentement, confidentialité et effacement.

La représentation canonique doit rester indépendante du fournisseur d'embeddings et du modèle génératif. Les vecteurs sont des index dérivés reconstruisibles, pas la seule copie d'une connaissance.

---

## 6. Recherche scientifique : refonte locale d'abord

Le Screen Recherche scientifique actuel est une première interface utile, mais son moteur n'est pas encore un système de recherche cognitive autonome.

### Flux cible

1. Comprendre la question et son domaine.
2. Rechercher d'abord dans la mémoire locale, les documents importés et les recherches antérieures.
3. Cartographier les connaissances disponibles, les lacunes et les contradictions.
4. Si nécessaire et autorisé, interroger les sources externes par adaptateurs indépendants.
5. Dédupliquer, conserver les métadonnées, versions, résumés, extraits et liens de provenance.
6. Extraire les affirmations et leurs preuves, sans confondre résumé et preuve.
7. Comparer les sources, méthodes, limites et résultats contradictoires.
8. Produire un rapport avec citations internes traçables.
9. Proposer l'intégration de connaissances dans la mémoire ; l'intégration suit une validation explicite ou une politique autorisée.
10. Rendre les résultats consultables hors ligne.

### Comportement sans cloud

- La recherche locale, la récupération, le graphe, les règles de cohérence et les outils natifs doivent continuer à fonctionner.
- Les modèles locaux réalisent les tâches dans les limites détectées du matériel.
- Si une tâche dépasse les capacités locales, le système explique la limite, réduit le périmètre ou met en attente une recherche externe autorisée.
- Aucune connaissance nouvelle ou actualisée ne doit être inventée pour masquer l'absence de réseau.

---

## 7. Diagnostic initial de LayaOmni(3).zip

L'inspection est statique. Aucun build Gradle ni test Android n'a été exécuté dans cette analyse.

### Fondations déjà présentes

- `LocalGemmaDecision` et `UnifiedAiRouter` mettent en œuvre une décision sémantique locale et une passe de génération locale distincte.
- Le chemin LOCAL_ONLY appelle `LocalGemmaDecision.decide`, puis `runLocal`, qui appelle `LocalGemmaEngine.generate` pour la réponse complète lorsqu'aucune compétence n'est dispatchée. La seconde génération locale existe donc dans cette version.
- `RobotContracts.kt` sépare déjà des contrats de capteurs et d'actionneurs du code Android.
- `CognitiveEventStream`, `MemoryAgent`, `SelfCorrectionLoop` et `SuccessCapitalizer` constituent des amorces utiles pour traçabilité, mémoire et correction.
- Les prompts et une partie de la configuration sont externalisés.
- `ScienceScreen` permet de sélectionner des sources, d'importer des fichiers et de générer des livrables.

### Limites prioritaires observées

**Mémoire**

- `CognitiveMemoryVault` repose principalement sur une table FTS5 avec champs texte, plus un journal Markdown et un fichier JSONL d'embeddings.
- Le modèle de données ne représente pas encore explicitement les systèmes épisodique, sémantique, procédural et prospectif, ni les affirmations et preuves comme objets distincts.
- Les relations (`liensAssoc`) sont des chaînes de caractères, pas un graphe relationnel vérifiable.
- L'écriture SQLite, le journal et l'embedding ne forment pas une transaction commune ; les écritures secondaires sont best-effort.
- `deleteTrace` retire la ligne FTS mais le journal append-only conserve les anciennes données textuelles et l'embedding JSONL n'est pas nettoyé. `updateTraceContent` ne régénère pas l'embedding. Il faut distinguer audit, suppression logique, effacement des contenus et reconstruction des index.
- `loadEmbeddingVectors` relit tout le JSONL en mémoire ; cela ne passera pas à l'échelle sans index vectoriel adapté et budget dynamique.
- Le rappel commence par une recherche FTS limitée puis utilise éventuellement le cosinus pour reclasser ces seuls candidats : les souvenirs sémantiquement proches mais lexicalement éloignés peuvent ne pas être récupérés.

**Recherche scientifique**

- `ScienceScreen` expose actuellement six sources externes (arXiv, HAL, Zenodo, Semantic Scholar, CyberLeninka, Europe PMC) et l'import de fichiers locaux.
- `SciencePipelineEngine` demande une traduction de la requête à Gemini avec `allowLocalFallback = false`, puis moissonne surtout des résumés/abstracts. La synthèse passe ensuite par le routeur IA.
- Les documents sont limités et tronqués avant synthèse ; le pipeline ne transforme pas encore les résultats en affirmations structurées reliées à des preuves, ni ne les intègre à la mémoire cognitive.
- Les rapports sont conservés comme Markdown/PDF et métadonnées Room, mais ne constituent pas encore un corpus local interrogeable et versionné.

**Décision locale et exécution**

- La seconde génération locale existe dans le flux LOCAL_ONLY décrit plus haut.
- Le flux principal de l'interface appelle `decide` puis transmet la décision à `generate`, ce qui évite une double décision dans ce parcours.
- Les fallbacks doivent encore être spécifiés et testés par famille de défaillance : modèle indisponible, JSON décisionnel invalide, compétence non disponible, mémoire inaccessible, stockage plein/corrompu, réseau interrompu, capteur muet, budget énergétique insuffisant.

**Capacités matérielles**

- `HardwareProfiler.computeCapacity` utilise des mesures réelles (RAM disponible, CPU, température, taille du modèle), mais aussi des coefficients heuristiques fixes pour estimer cache KV, budget RAM, vision et dégradation thermique. Ces estimations ne sont pas des mesures du backend réel et doivent être remplacées progressivement par des informations de runtime et des profils calibrés par backend/modèle.

**Qualité et tests**

- L'archive ne contient pas de répertoire de tests `src/test` ou `src/androidTest`, ni de Gradle Wrapper.
- Le README de migration précise que le build Gradle complet n'a pas été exécuté lors de la préparation de cette archive. Il faudra donc établir une chaîne de build et de tests reproductible avant de modifier les fondations.

---

## 8. Architecture de résilience logicielle

Pour chaque composant critique, définir un contrat de défaillance et un fallback indépendant :

| Fonction | Principal | Repli logiciel attendu |
|---|---|---|
| Décision sémantique | Orchestrateur configuré | Décision locale ; sinon réponse prudente et clarification |
| Génération | Modèle sélectionné | Autre modèle compatible, puis compétence native, puis mode dégradé |
| Mémoire structurée | Stockage principal | Réplica cohérent ou snapshot vérifié ; sinon lecture seule/restauration |
| Recherche | Index local principal | Index lexical, index secondaire, parcours de graphe, puis sources externes autorisées |
| Embeddings | Encodeur courant | Autre encodeur compatible ou recherche non vectorielle ; reconstruction différée |
| Compétence | Version approuvée courante | Version précédente validée ou alternative native |
| Connectivité | Réseau courant | Offline local ; aucune attente bloquante infinie |
| Capteurs | Capteur primaire | Capteur secondaire ou mode sans perception ; ne pas inventer les observations |
| État de session | Checkpoint récent | Dernier checkpoint intègre + journal d'événements |

Un fallback n'est accepté que s'il est testé, observable, interrompable et s'il respecte les mêmes contraintes de sécurité. La redondance ne doit pas créer deux sources de vérité divergentes.

## 9. Évaluation de faisabilité avant action

Le moteur de budget doit produire une estimation explicable, actualisée à partir des mesures et du contexte :

- ressources énergétiques disponibles et réserve requise ;
- calcul, mémoire, stockage et capacités du modèle réellement chargé ;
- durée probable, échéance et latence réseau ;
- informations et compétences nécessaires ;
- incertitude et probabilité calibrée de réussite ;
- gravité et réversibilité d'un échec ;
- coût d'opportunité (ressources à conserver pour la sécurité ou une action prioritaire).

Décisions possibles : exécuter, réduire le périmètre, choisir un modèle ou une compétence moins coûteuse, demander confirmation, différer si autorisé, ou refuser/arrêter en état sûr.

La probabilité calculée n'est jamais à elle seule une autorisation d'action. Les contrôleurs de sécurité et les contraintes physiques indépendantes gardent priorité.

---

## 10. Plan de réalisation progressif

### Phase 0 — Baseline reproductible

- Conserver une copie immuable de l'archive et établir son empreinte.
- Installer une chaîne Gradle/JDK/Android SDK reproductible.
- Générer/valider les schémas Room et établir tests unitaires/instrumentés.
- Établir des tests de caractérisation du comportement actuel avant refactor.

### Phase 1 — Contrats cognitifs et épistémiques

- Définir les types canoniques : épisode, concept, affirmation, preuve, observation, inférence, compétence, objectif, source et relation.
- Définir les statuts épistémiques, la temporalité, la provenance, la confidentialité et les règles de révision.
- Transformer le thésaurus Loterre en graphe de concepts importable sans perdre URI, labels, définitions et relations.

### Phase 2 — Mémoire versionnée et cohérente

- Concevoir un stockage canonique transactionnel.
- Faire des journaux, embeddings et index des projections dérivées et reconstructibles.
- Ajouter les migrations versionnées, sauvegardes cohérentes, vérification d'intégrité et restauration testée.
- Prévoir une migration sans perte depuis `CognitiveMemoryVault`, avec comparaison avant bascule.
- Définir précisément effacement, rétention, audit et suppression des données dérivées.

### Phase 3 — Recherche scientifique locale-first

- Ajouter index local des documents, métadonnées, déduplication et provenance.
- Ajouter recherche mémoire et graphe avant toute requête réseau.
- Séparer collecte, extraction de preuves, analyse contradictoire et rédaction.
- Remplacer la traduction Gemini obligatoire par une stratégie locale ou multi-provider facultative.
- Enregistrer les résultats sous forme de documents, affirmations et preuves consultables hors ligne.

### Phase 4 — Apprentissage par interactions et environnement

- Pipeline multimodal d'observation et de contextualisation.
- Épisodes liés aux actions et à leurs résultats.
- Apprentissage par correction de l'utilisateur avec statut de provenance.
- Expériences contrôlées uniquement si autorisées et sûres.

### Phase 5 — Raisonnement, métacognition et compétences

- Moteurs spécialisés interchangeables.
- Détection de contradictions et de lacunes.
- Impasses/sous-problèmes, planification, explication des preuves et calibration de confiance.
- Compétences isolées, évaluées, approuvées, versionnées et réversibles.

### Phase 6 — Résilience, autonomie et portabilité

- Fallback Manager, Health Monitor, Recovery Manager et budgets cognitifs/énergétiques.
- Autonomy Manager avec quatre fonctions indépendantes, désactivées par défaut.
- Adaptateurs multiplateformes et profils d'environnement.
- Interfaces robotiques séparées des contrôleurs de sécurité temps réel.

### Phase 7 — Validation continue

- Tests de panne injectée, perte réseau, stockage saturé, modèle indisponible, corruption d'index, restauration et redémarrage.
- Tests de cohérence mémoire, provenance, contradiction, suppression et migration.
- Tests de calibration de confiance et d'hallucination.
- Benchmarks de récupération et de raisonnement local, mesurés sur chaque plateforme.

---

## 11. Décision d'ingénierie immédiate

**Ne pas réécrire immédiatement `CognitiveMemoryVault`.** La première modification de code devra être précédée par :

1. les contrats de données et invariants ;
2. les tests de caractérisation du comportement actuel ;
3. le schéma cible et les migrations ;
4. une stratégie de double lecture/validation et de rollback.

La première tranche de code recommandée est un module de domaine indépendant contenant les contrats `MemoryRecord`, `Episode`, `Concept`, `Claim`, `Evidence`, `Inference`, `KnowledgeRelation`, `Provenance` et `EpistemicStatus`, sans dépendance Android/Room/Gemini. Ensuite seulement, on implémente les adaptateurs de stockage et la migration.

**Critère de réussite :** LayaOmni doit pouvoir acquérir une information, en conserver la provenance, la relier à d'autres connaissances, exposer les contradictions, la retrouver hors ligne et restaurer l'état cohérent après incident — sans dépendre d'un modèle génératif particulier.
