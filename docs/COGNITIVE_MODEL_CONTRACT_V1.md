# LayaOmni — Contrat du modèle cognitif v1

**Statut :** contrat de domaine proposé, sans migration ni modification du stockage existant.  
**Branche :** `cognitive-foundation-v1`  
**Commit parent :** `784741437f91d5aa5080086d164f12e0427bb39c`

## 1. Objectif et périmètre

Ce document définit les objets cognitifs et les invariants de données à mettre en place avant toute migration. Il ne prétend pas reproduire littéralement le cerveau humain. Les catégories sont des responsabilités logicielles inspirées de la recherche cognitive et doivent être validées par des tests.

Le noyau de domaine doit être indépendant d'Android, Room, SQLite, Gemini, Gemma, des fournisseurs d'embeddings et de l'interface. Les adaptateurs peuvent dépendre de ces technologies ; les contrats cognitifs ne le peuvent pas.

Cette tranche ne remplace pas `CognitiveMemoryVault`, ne migre aucune donnée et ne change aucun comportement utilisateur.

## 2. Objets à distinguer

### Source
Origine d'une information : document, publication, interaction, observation instrumentale, service externe, modèle ou outil. Conserver un identifiant stable, le type, l'URI ou la référence locale, version/édition, empreinte quand disponible, auteur/éditeur ou capteur, dates de publication/acquisition/consultation séparées, droits et limites connues.

Une source n'est pas une preuve en soi : il faut désigner précisément le passage, la mesure ou l'observation qui soutient une affirmation.

### Élément de preuve
Pièce localisable et vérifiable : extrait, tableau, mesure, observation, témoignage ou résultat expérimental. Référencer la source, son emplacement (page, paragraphe, horodatage, coordonnées ou identifiant de mesure), le contexte de collecte, les unités et incertitudes éventuelles. Une preuve peut soutenir ou contredire une affirmation.

### Affirmation
Proposition évaluable indépendante de la formulation d'une réponse générée. Elle contient un identifiant stable, une version de schéma, un contenu normalisé, le domaine et les concepts liés (portés par `conceptIds`), son statut épistémique, les preuves favorables et défavorables, le périmètre (`scope`), les conditions de validité, les exceptions (`exceptions`), la temporalité et les révisions antérieures. Ces champs descriptifs ne remplacent pas les relations typées du graphe : ils expriment le périmètre et les concepts directement associés à la proposition.

Une affirmation ne devient pas un fait corroboré parce qu'un modèle l'a formulée ou répétée.

### Inférence
Description de la manière dont une conclusion a été obtenue : prémisses, méthode (déduction, induction, causalité, analogie, calcul, modèle statistique, etc.), version de l'algorithme ou du modèle, hypothèses, paramètres, limites, résultat, date, coût, incertitude et statut de validation. La conclusion reste distincte des observations qui la fondent.

### Épisode
Événement contextualisé : interaction, perception, action, expérience, mesure ou résultat. Relier acteur, contexte spatio-temporel, objectif, observations, actions tentées, conséquences, instruments/capteurs et conditions de calibration. Un épisode n'est pas automatiquement promu en connaissance durable.

### Concept et relation
Un concept possède un identifiant stable, des libellés multilingues, des définitions, des URI externes et des relations typées. Chaque URI externe doit être syntaxiquement valide et absolue (schéma non nul) ; conserver la valeur d'origine sans la réécrire. Une relation relie deux objets par un prédicat explicite (plus générique, partie de, soutient, contredit, dérive de, observé dans, valable sous condition, remplace, équivalent à, utilisé par…). Elle possède sa propre provenance et peut être datée ou contestée.

Des chaînes libres séparées par des virgules ne constituent pas un graphe vérifiable.

### Compétence, objectif et intention
Une compétence décrit une méthode ou capacité versionnée, ses préconditions, ressources nécessaires, risques, tests et état d'approbation. Un objectif décrit un résultat recherché et ses critères de réussite. Une intention prospective peut être conservée sans déclencher de tâche différée : aucune exécution en arrière-plan n'est implicite.

## 3. Systèmes de mémoire

Ces systèmes sont des vues fonctionnelles reliées, pas des bases isolées :

- **Travail** : contexte temporaire de session ; expiration selon le cycle de vie, sans promotion automatique.
- **Épisodique** : événements et expériences contextualisés.
- **Sémantique** : concepts, affirmations et relations.
- **Procédurale** : compétences et méthodes validées.
- **Prospective** : intentions et objectifs à reprendre sous contrôle explicite.
- **Perceptive** : caractéristiques et représentations dérivées des modalités sensorielles, avec référence à l'observation d'origine.
- **Continuité/autobiographique** : versions, décisions d'architecture, changements et événements significatifs du système.

Un épisode peut référencer plusieurs concepts, preuves et compétences. Une mémoire de travail n'est pas un souvenir durable.

## 4. Statut épistémique et confiance

Le statut épistémique doit être explicite, par exemple : observation, témoignage, contenu documentaire, hypothèse, inférence, corroborée, contestée ou obsolète. Ces statuts ne sont pas une simple échelle linéaire : une hypothèse peut être utile sans être confirmée ; une observation peut être exacte mais limitée à son contexte.

La confiance ne doit pas être un nombre arbitraire produit par un LLM. Toute estimation doit préciser méthode, données de calibration, domaine d'application, date et limites. Qualité des sources, indépendance des confirmations, reproductibilité, actualité et contre-preuves restent consultables séparément. Aucun score unique ne remplace l'examen des preuves.

## 5. Provenance, temporalité et révisions

Toute donnée durable conserve qui ou quoi l'a créée/acquise, source et version, contexte et horodatages distincts (événement, acquisition, enregistrement), révision, empreinte d'intégrité, historique de transformation, conditions de validité et statut de validation.

Les corrections créent une nouvelle révision reliée à la précédente. Elles ne réécrivent pas silencieusement l'origine. Une connaissance peut être remplacée ou invalidée sans effacer l'histoire de son évolution, sous réserve des règles de confidentialité et d'effacement.

## 6. Stockage canonique et projections

La base canonique transactionnelle est l'autorité. Journal lisible, FTS, embeddings, caches et index sont des projections dérivées et reconstructibles.

Invariants :
1. Une écriture canonique complète ou échoue ; aucun succès annoncé si les données obligatoires ne sont pas persistées.
2. Les projections sont identifiées par la révision canonique et la version de leur générateur.
3. Toute projection peut être reconstruite depuis le canonique.
4. Une panne d'embedding ne bloque pas la recherche lexicale ou structurée.
5. Une panne d'index n'efface jamais les connaissances canoniques.
6. La suppression de contenu couvre toutes les projections et sauvegardes soumises à effacement ; l'audit conservé ne recopie pas le contenu supprimé.
7. Les migrations sont versionnées, testées, sauvegardées, vérifiées et restaurables ; aucune migration destructive automatique.

## 7. Schéma et compatibilité

Chaque objet persistant porte un `schemaVersion`. Les identifiants sont stables et indépendants des rowids SQLite. Les champs inconnus ou les versions futures ne sont pas interprétés comme des valeurs par défaut sûres.

Les migrations de données sont séparées des migrations Room et des versions de l'application. Les encodeurs d'embeddings, index et modèles peuvent évoluer sans modifier l'identité des connaissances.

Le thésaurus Loterre fourni (`loterre_memoire_complet.json`, 5 021 nœuds) est une source terminologique : conserver URI, libellés, définitions, types et cardinalités variables des relations. Ne pas aplatir ses nœuds ni traiter ses entrées comme des souvenirs personnels.

## 8. Confidentialité et séparation des applications

Les données de LayaOmni et Studio-tiktok sont indépendantes : aucune base, mémoire utilisateur, configuration privée ou secret partagé. Un module de code commun éventuel n'implique pas un stockage commun.

Suppression utilisateur, archivage, désactivation d'une connaissance et conservation d'une trace d'audit sont quatre opérations différentes. Les contenus sensibles ne sont pas recopiés dans les journaux techniques.

## 9. Invariants de fonctionnement

- Aucun travail autonome en arrière-plan par défaut ; apprentissage hors session, synchronisation, téléchargement et nettoyage sont des fonctions séparées, explicitement activables.
- Aucun plafond métier fixe ; les budgets sont calculés depuis les mesures runtime, le backend, le modèle, la température, la batterie et le contexte.
- Les limites physiques et permissions priment sur une décision générative.
- Le cloud est facultatif ; mémoire canonique, récupération locale et modes dégradés n'en dépendent pas.
- Les fallbacks sont indépendants, observables, testés et interrompables.
- Le contrôleur de sécurité robotique temps réel reste indépendant du raisonnement général.

## 10. Stratégie de migration sans perte

1. Geler le comportement existant par des tests de caractérisation et des jeux de données synthétiques.
2. Définir les contrats de domaine purs et leurs tests, sans connexion au stockage historique.
3. Ajouter un adaptateur de lecture de `MemoryTrace` vers les nouveaux objets, en conservant identifiants et provenance disponible ; marquer explicitement les champs inconnus.
4. Exécuter une double lecture comparative, sans double écriture ni modification des données canoniques.
5. Comparer nombre d'enregistrements, contenu, identifiants, relations, résultats de recherche et empreintes.
6. Concevoir une migration transactionnelle avec sauvegarde vérifiée et procédure de restauration.
7. N'activer l'écriture cible qu'après validation des tests et de la restauration.
8. Conserver un chemin de retour à l'ancien stockage jusqu'à validation complète.

## 11. Tests d'acceptation du domaine

- Sérialisation/désérialisation stable et compatibilité de schéma.
- Provenance obligatoire pour toute affirmation durable.
- Distinction source, preuve, observation, hypothèse, inférence et conclusion.
- Relations valides, typées, datées et traçables.
- Révisions non destructives et détection de contradictions.
- Concepts Loterre importés sans perte d'URI, libellés ou relations.
- Suppression qui n'expose plus le contenu dans les index, journaux ou embeddings.
- Comportement dégradé sans embeddings, cloud ou index secondaire.
- Aucun accès Android, Room ou fournisseur IA dans le module de domaine.
- Aucune tâche différée créée par l'enregistrement d'une intention.

## 12. Prochaine tranche d'ingénierie

Avant de toucher au stockage :
1. ajouter un socle de tests reproductible au dépôt ;
2. implémenter les contrats de domaine purs ;
3. valider les invariants ci-dessus ;
4. réaliser l'adaptateur de lecture de l'ancien `MemoryTrace` ;
5. auditer ensuite le coffre, le stockage et l'orchestration selon les mêmes exigences de non-régression.

**Critère de réussite :** une connaissance peut être acquise, attribuée à sa source, évaluée, reliée, retrouvée hors ligne, révisée et effacée sans dépendre d'un modèle génératif ni perdre la cohérence des données.
