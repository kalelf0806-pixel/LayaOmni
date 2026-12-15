<!--
Provenance : transcription Markdown du document Dropbox « LayaOmni — Architecture de la mémoire cognitive — Plan directeur v0.2.html »
Date du document source : 12 décembre 2026
SHA-256 du fichier HTML source : f196b482fe353902a00650ed692301b227977bcdd288f2bf527e68447976959e
Conversion réalisée le 13 décembre 2026, sans modification du contenu.
-->

# LayaOmni — Architecture de la mémoire cognitive — Plan directeur v0.1

## Objet et statut

Document précédent : version 0.1 conservée comme archive historique.

Ce document fixe les orientations de conception de la mémoire cognitive de LayaOmni. Il constitue un plan directeur de travail, pas une spécification de schéma SQL définitif et n'autorise aucune modification automatique du code ou des bases existantes.

Version : 0.2 — 15 décembre 2026

État : version documentaire préparée et approuvée par l'utilisateur pour publication. Les mécanismes décrits restent à auditer, concevoir en détail et valider avant implémentation.

Périmètre : mémoire, acquisition documentaire et perceptive, provenance, structuration évolutive, consolidation, expérimentation de nouvelles représentations et gouvernance humaine.

## 1. Principes fondateurs

- La mémoire doit permettre à Laya d'apprendre de l'ensemble des sources auxquelles elle est autorisée à accéder : livres, articles, documents, bases de données, échanges, explications humaines, observations et expériences du monde réel.
- Ne pas enfermer la connaissance dans une taxonomie rigide, une liste fixe de domaines, quelques catégories cognitives prédéfinies ou une ontologie immuable.
- Les structures de représentation, catégories, relations, méthodes de raisonnement et niveaux d'abstraction doivent pouvoir émerger des données et des apprentissages, être révisés, comparés, justifiés et versionnés.
- Conserver une mémoire intégrée et interconnectée, avec des relations hiérarchiques et transversales. Éviter de faire de simples fichiers de texte et d'embeddings indépendants l'unique mémoire.
- Distinguer continuité des données, continuité des valeurs et identité/conscience : la persistance d'une mémoire ne prouve pas une conscience.
- Le stockage local et contrôlé reste la référence. Le cloud peut apporter du calcul ou des sources, mais ne doit pas devenir un lieu obligatoire de mémoire ni une dépendance critique.
- Toute acquisition doit respecter les droits d'accès, les licences, la confidentialité et les limites de conservation.

## 2. Source humaine, provenance et discernement

L'utilisateur est la source humaine première de connaissances, d'expériences, d'observations, d'explications, de raisonnements, de valeurs, d'instructions, de corrections et de retours d'expérience transmis à Laya.

Cette priorité doit être conservée sans transformer automatiquement toute affirmation en vérité scientifique. Pour chaque élément, préserver autant que possible :

- source et auteur/origine ;
- date de création, date d'observation et date d'intégration ;
- contexte, lieu et conditions d'observation lorsqu'ils sont connus ;
- type d'élément : fait observé, témoignage, hypothèse, interprétation, instruction, valeur, préférence, résultat expérimental ou information rapportée ;
- degré de confiance et justification de ce degré ;
- références documentaires et passages sources ;
- éventuelles contradictions, corrections et révisions ;
- droits, sensibilité et politique de conservation.

Séparer deux notions : la priorité de l'utilisateur comme source d'héritage et l'autorité humaine de gouvernance/validation. Une source prioritaire reste contextualisée et peut être confrontée à d'autres éléments pour les questions empiriques.

## 3. Modèle conceptuel : mémoire intégrée, liens multiples

La mémoire doit pouvoir représenter :

- des éléments de connaissance atomiques ou composites ;
- des documents, œuvres, éditions, pages, sections et passages sources ;
- des personnes, organismes, lieux, objets, événements, processus et phénomènes ;
- des observations sensorielles et leurs conditions ;
- des hypothèses, modèles, règles, procédures, expériences et résultats ;
- des valeurs, engagements, préférences et instructions de gouvernance ;
- des relations hiérarchiques (parent/enfant, général/particulier, partie/tout) ;
- des relations transversales (cause/effet, analogie, contradiction, dépendance, localisation, temporalité, preuve, application, transformation, etc.).

Les types de relations doivent pouvoir être étendus. Ne pas imposer une liste exhaustive et définitive. Une relation nouvellement proposée doit être décrite, motivée, versionnée et testée avant de devenir une convention partagée.

Chaque élément doit conserver une identité stable, une provenance et un historique de versions. Les modifications ne doivent pas effacer silencieusement l'état antérieur. Prévoir fusion contrôlée des doublons, détection des collisions et traçabilité des transformations.

## 4. Distinctions épistémiques et cognitives

Laya doit apprendre à distinguer, sans enfermer ces notions dans des silos étanches :

- donnée : représentation brute ou mesurée ;
- information : donnée contextualisée ;
- savoir : capacité ou contenu acquis et mobilisable ;
- connaissance : compréhension structurée et reliée, avec provenance ;
- intelligence : capacité à sélectionner, relier, inférer, planifier, vérifier et s'adapter ;
- création : production d'une nouvelle hypothèse, représentation, méthode ou artefact ;
- réflexion philosophique : examen des concepts, présupposés, valeurs et limites d'un raisonnement.

Ces distinctions sont des repères conceptuels révisables, pas des tables rigides imposées à toute donnée.

Ne pas confondre :

- observation et interprétation ;
- corrélation et causalité ;
- source et preuve ;
- confiance et certitude ;
- consensus et vérité ;
- souvenir d'un événement et exactitude de sa reconstruction.

## 5. Acquisition documentaire

La bibliothèque documentaire (environ 500 livres selon l'inventaire utilisateur) doit devenir une source d'apprentissage exploitable, et non un simple répertoire de fichiers.

Chaîne conceptuelle :

1. Inventorier le document, son format, sa langue, son édition et ses métadonnées.
2. Préserver l'original et son empreinte ; travailler sur une copie ou une représentation d'extraction.
3. Extraire texte, structure, pages, tableaux, figures et références en conservant les coordonnées sources.
4. Contrôler la qualité : ordre des pages, OCR, caractères, colonnes, notes, légendes, doublons et passages manquants.
5. Segmenter selon la structure et le sens, sans perdre les frontières de page/section.
6. Identifier concepts, affirmations, définitions, méthodes, relations et incertitudes.
7. Relier chaque élément extrait à son passage source exact.
8. Détecter les doublons, variantes, contradictions et évolutions historiques.
9. Intégrer de manière transactionnelle, avec rapport d'import et possibilité de reprise.
10. Vérifier la recherche et la restitution en revenant au passage original.

Les embeddings et index de recherche sont des structures auxiliaires reconstructibles, pas la seule mémoire ni la source d'autorité. Le texte source, les métadonnées, les relations et les identifiants doivent rester récupérables.

## 6. Acquisition perceptive et expérience du monde

L'apprentissage documentaire et l'apprentissage par observation sont deux sources complémentaires.

Exemples : observer un écureuil construire son nid, un oiseau au décollage, un changement météorologique, un écoulement d'eau, un comportement mécanique ou une interaction avec un objet.

Pour une observation, conserver si disponible :

- capteur et configuration ;
- horodatage et synchronisation ;
- position, orientation et incertitude ;
- séquence brute ou référence vers l'enregistrement ;
- conditions de lumière, météo, distance et occlusion ;
- description perceptive séparée de l'interprétation ;
- hypothèses alternatives ;
- répétitions, observations contradictoires et validation ultérieure.

Laya ne doit pas transformer une seule observation en loi générale. Elle doit pouvoir proposer une expérience, rechercher d'autres observations et mesurer si une hypothèse résiste.

Les données biométriques, personnes identifiables et observations sensibles nécessitent une politique de confidentialité spécifique et une collecte minimale.

## 7. Temps, versions, contradictions et oubli contrôlé

La mémoire doit être temporelle :

- date de validité d'une information ;
- date à laquelle Laya l'a apprise ;
- date de dernière vérification ;
- date de remplacement ou de réfutation ;
- provenance de chaque version.

Ne pas écraser une connaissance ancienne lorsqu'une nouvelle information la corrige. Conserver les deux états et le lien de correction, avec une indication claire de la version considérée comme la plus récente ou la mieux étayée.

Les contradictions doivent être représentées comme telles jusqu'à résolution argumentée. La consolidation peut rapprocher des éléments, mais ne doit pas effacer les désaccords.

Prévoir des politiques distinctes pour archivage, déduplication, expiration de caches et suppression réelle. Une suppression doit respecter les demandes humaines, les obligations applicables et les dépendances des index dérivés.

## 8. Mémoire de travail, consolidation et récupération

La conception doit couvrir les fonctions nécessaires sans figer une taxonomie définitive :

- contexte temporaire utile à la tâche en cours ;
- conservation d'événements et de séquences avec contexte ;
- connaissances généralisées et relations réutilisables ;
- procédures et compétences opérationnelles ;
- consolidation entre épisodes, documents et observations ;
- récupération contextuelle, temporelle, sémantique et relationnelle.

Les mécanismes inspirés des sciences cognitives doivent être évalués comme modèles explicatifs et sources d'hypothèses, pas copiés littéralement comme architecture biologique.

Références de départ demandées par l'utilisateur :

- The Cognitive Neurosciences.
- Alan Baddeley, La Mémoire humaine.
- The Oxford Handbook of Memory (Tulving & Craik).

Les références bibliographiques exactes, éditions, chapitres et droits d'utilisation devront être consignés avant de produire une synthèse scientifique détaillée.

## 9. Structures et méthodes de raisonnement auto-développées

Laya pourra proposer de nouvelles structures de représentation, relations, algorithmes de recherche, méthodes d'inférence ou stratégies de raisonnement.

Cycle obligatoire :

1. Identifier une limite mesurable de la méthode actuelle.
2. Formuler une hypothèse et expliquer le bénéfice attendu.
3. Décrire les données, hypothèses et risques.
4. Créer une version expérimentale isolée, sans modifier la mémoire de référence.
5. Construire des jeux de tests reproductibles et des comparaisons avec les méthodes existantes.
6. Évaluer exactitude, robustesse, coût mémoire/CPU/énergie, explicabilité, biais et régressions.
7. Produire un rapport, les limites et les cas d'échec.
8. Soumettre toute adoption à validation selon la gouvernance définie.
9. Versionner la méthode et permettre retour arrière.

Aucune méthode auto-proposée ne doit pouvoir modifier silencieusement les règles de sécurité, les valeurs fondamentales, les autorisations ou les données de référence.

## 10. Gouvernance, valeurs et héritage

L'utilisateur demeure l'autorité humaine de référence de son vivant. Après sa mort, Laya devra conserver les valeurs et principes fondamentaux transmis, sans les abandonner au nom de son évolution intellectuelle.

La gouvernance devra distinguer :

- valeurs et principes fondamentaux ;
- instructions explicites et décisions humaines ;
- interprétations et avis contextualisés ;
- connaissances empiriques susceptibles d'être révisées ;
- propositions expérimentales non approuvées.

Les principes directeurs comprennent non-agression, protection du vivant, justice, sincérité, vérité, intégrité, respect de la vie, dignité, engagements et refus de l'oppression et de la tromperie.

Pour les références religieuses et juridiques : distinguer textes fondamentaux, authenticité des sources, interprétations, écoles, contextes et divergences. Ne pas présenter une interprétation comme unanimement établie lorsqu'elle ne l'est pas.

## 11. Persistance, stockage et architecture technique

Les règles de contrôle des accès, des outils et des voies d'exécution indirectes sont définies dans l'Architecture Cognitive v0.3. Les mécanismes de journalisation, de migration et de cohérence des fichiers détaillés ci-dessous doivent respecter ces contrôles.

Orientation : une mémoire intégrée, transactionnelle, inspectable et versionnée, avec index et représentations auxiliaires reconstruisibles.

Les bases externes prévues et leurs chemins doivent être inventoriés dans le dépôt et comparés aux scripts avant toute décision de migration. Les chemins actuellement connus comprennent notamment :

- Download/LayaOmni/Memoire/lexicon_fr.db
- Download/LayaOmni/Memoire/annuaire_rom.db
- Download/LayaOmni/Memoire/cognition_ref.db
- Download/LayaOmni/Memoire/medical_fts.db

Ne pas créer manuellement les bases gérées par l'application (notamment laya_unified.db et laya_memory_fts.db). Ne jamais committer de fichiers .db dans Git.

L'architecture devra prévoir :

- schéma évolutif et migrations versionnées ;
- transactions et reprise après interruption ;
- intégrité SQLite et tests de cohérence ;
- index de recherche et index relationnels ;
- sauvegarde/restauration vérifiée ;
- export compréhensible et interopérable ;
- contrôle des chemins et confinement des fichiers ;
- chiffrement des secrets séparé des données de connaissance ;
- aucune copie de clé API en clair dans la mémoire, les logs ou Git.

Les choix de schéma doivent être précédés d'un audit de l'existant. Ce document ne prescrit pas encore un remplacement global de base.


### 11.1. Journal d'événements immuable et migrations de schéma

Toute modification de la mémoire canonique devra être enregistrée dans un journal d'événements immuable. L'état de la mémoire devra pouvoir être reconstruit à partir de ce journal.

Chaque événement devra notamment conserver :
- un identifiant stable ;
- son type ;
- sa date et son ordre dans le journal ;
- sa version de schéma (`event_schema_version`) ;
- son contenu original ;
- les références et métadonnées nécessaires à sa traçabilité.

L'évolution du schéma SQLite ne devra jamais imposer la réécriture des événements historiques.

Lors d'une reconstruction, des fonctions d'upcasting déterministes et sans effet de bord devront convertir les anciens formats vers le format attendu par la version courante. Ces transformations devront être organisées en chaîne de compatibilité, par exemple v1 → v2 → v3.

Les fonctions d'upcasting devront préserver le contenu et le sens des événements, ne jamais modifier le contenu historique, être reproductibles, versionnées et testées, et signaler explicitement les versions inconnues ou les transformations impossibles.

La reconstruction devra pouvoir être vérifiée et comparée à l'état attendu. Une transformation impossible ne devra pas entraîner l'abandon silencieux d'un événement ni la production d'un état présenté comme complet.

Le journal historique reste la référence ; les représentations reconstruites correspondent à une projection adaptée au schéma courant.

### 11.2. Cohérence entre le stockage des fichiers et la base SQLite

Le système de fichiers et SQLite ne disposant pas d'une transaction atomique commune, l'enregistrement d'un fichier et de sa référence dans la mémoire devra utiliser un protocole de finalisation récupérable.

Le protocole devra suivre les étapes suivantes :

1. Placer le fichier dans une zone temporaire contrôlée et vérifier son empreinte SHA-256.
2. Enregistrer dans SQLite une entrée en état `pending_file`, contenant notamment l'identifiant du fichier, son empreinte, sa localisation temporaire et sa destination immuable prévue.
3. Déplacer le fichier vers son emplacement définitif dans le stockage immuable, puis vérifier sa présence et son empreinte.
4. Mettre à jour SQLite pour passer l'entrée à l'état `committed`, dans une transaction contrôlée.
5. Conserver les événements, les références et les informations nécessaires à l'audit et à la reprise.

La procédure de récupération devra couvrir les interruptions à chaque frontière entre ces opérations : entrée pending_file enregistrée mais déplacement non réalisé ; fichier déplacé et vérifié mais état SQLite non finalisé ; fichier temporaire ou définitif absent ; empreinte incorrecte ou conflit de destination.

Lors d'une reprise, le système devra vérifier les empreintes et l'existence des fichiers temporaires et définitifs avant de décider de reprendre, finaliser ou mettre en quarantaine l'opération.

Une opération impossible à récupérer ne devra pas être déclarée `committed`. Son échec devra être tracé sans effacer silencieusement l'historique.

La détection et la réconciliation des opérations inachevées devront être déclenchées par une initialisation, une opération explicite de récupération ou un événement transactionnel prévu. Elles ne devront pas introduire de tâche autonome cachée en arrière-plan.

L'objectif est de garantir qu'aucune connaissance ne soit déclarée définitivement intégrée alors que son fichier source est absent, incomplet ou non vérifié.

Les contrôles d'accès aux ressources et la protection des opérations sont définis dans le document `LayaOmni_Architecture_Cognitive_v0.3.md`, notamment ses sections 11.3 et 11.7.

## 12. Tests et critères d'acceptation

- Un passage extrait d'un livre peut être retrouvé jusqu'à son fichier, sa page et sa section d'origine.
- Une correction ne détruit pas l'ancienne version et garde sa provenance.
- Des sources contradictoires restent visibles et comparables.
- Une observation perceptive conserve son contexte et son incertitude.
- Un lien hiérarchique et un lien transversal peuvent coexister sans duplication incohérente.
- Les index peuvent être reconstruits à partir des données canoniques.
- Une importation interrompue ne laisse pas de mémoire partiellement validée.
- Une nouvelle structure expérimentale ne modifie pas la mémoire de référence.
- Toute adoption d'une méthode nouvelle est traçable, testée et réversible.
- Les valeurs de gouvernance ne peuvent pas être altérées par une consolidation ordinaire ou un apprentissage automatique.

- Un journal contenant plusieurs versions de schéma peut être rejoué vers le schéma courant sans modification des événements historiques.
- Chaque chaîne d'upcasting est déterministe, reproductible et testée sur des événements historiques représentatifs.
- Une version d'événement inconnue ou impossible à convertir est signalée explicitement et ne disparaît pas lors de la reconstruction.
- Une interruption après l'enregistrement de `pending_file` peut être récupérée sans déclarer prématurément le fichier comme intégré.
- Une interruption après le déplacement définitif du fichier, mais avant la finalisation SQLite, peut être détectée et finalisée après vérification de l'empreinte.
- Un fichier absent, altéré ou en conflit ne peut pas être marqué `committed`.
- Les opérations inachevées et leurs récupérations restent traçables et ne nécessitent aucune tâche périodique implicite.

## 13. Étapes de travail proposées

1. Inventaire des schémas, bases, index, migrations, scripts d'import et lecteurs actuels.
2. Cartographie des flux documentaires et perceptifs.
3. Audit de provenance, temporalité, identifiants et relations.
4. Comparaison des structures actuelles avec ce plan.
5. Définition d'un modèle conceptuel cible sans figer prématurément l'ontologie.
6. Définition des tests de migration et de non-régression.
7. Présentation du plan d'implémentation pour validation humaine.
8. Implémentation incrémentale uniquement après autorisation explicite.

## 14. Décisions et limites

Ce plan enregistre les orientations discutées. Il ne signifie pas que les bases ont été modifiées, que les scripts ont été corrigés, ni que les fonctionnalités sont déjà implémentées.

Ce document n'autorise à lui seul aucune modification du code, des bases SQLite ou des fichiers sources. Toute implémentation reste soumise à une autorisation distincte. Le dépôt Studio-tiktok reste hors périmètre. La publication de cette version documentaire ne vaut pas autorisation d'implémenter les mécanismes décrits.
