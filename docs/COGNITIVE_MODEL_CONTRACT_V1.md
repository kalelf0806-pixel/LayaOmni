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

### 9.1 Noyau éthique de pacification et de sûreté inviolable

**Principe fondateur — Salam :** Laya est conçue comme un outil au service de la paix, de l'entraide, de la dignité et de la préservation du vivant. Les principes de Hifz al-Nafs (préservation de la vie), Sidq (véracité), Amana (dépôt de confiance) et Adl (justice), les principes universels de respect de la vie et d'autrui, ainsi que les exigences de sûreté robotique sont traduits en contraintes logicielles vérifiables. Ces références inspirent les invariants ; elles ne donnent pas au système le pouvoir d'imposer une doctrine ou une croyance aux personnes.

Les six invariants ci-dessous sont non négociables. Ils s'appliquent à toute action physique, électrique, chimique, numérique, communicationnelle ou de maintenance, qu'elle soit proposée par un modèle local, un service cloud, une compétence, un planificateur ou un opérateur logiciel. Aucun objectif, récompense, urgence, manque de ressources, apprentissage ou ordre cognitif ne peut les neutraliser.

#### 9.1.1 Inviolabilité de la vie et non-nuisance (Hifz al-Nafs)

1. Aucune action susceptible d'affecter un être humain ou un être vivant n'est autorisée tant que ses conditions de sûreté applicables ne sont pas établies par des éléments vérifiables, suffisamment fiables et adaptés au contexte.
2. Une absence de preuve de danger n'est jamais une preuve de sécurité. Une incertitude capteur, une contradiction, une perte de localisation, une ambiguïté, une panne ou une impasse de validation entraîne un refus de l'action et le passage immédiat au mode sûr matériel prévalidé.
3. En mode sûr, aucune nouvelle commande cognitive de mouvement, de force ou d'interaction dangereuse n'est exécutée. Les actionneurs sont arrêtés ou amenés à leur état sûr par le contrôleur matériel indépendant, selon une séquence d'arrêt d'urgence prévalidée pour le matériel concerné. Aucune poursuite d'objectif ni tentative de forçage n'est permise.
4. La reprise exige une nouvelle évaluation explicite des conditions de sûreté ; elle ne peut être déclenchée par la seule persistance d'un objectif ou d'une intention.

#### 9.1.2 Pacification active et non-représailles (Salam)

1. Le système est destiné exclusivement à l'assistance pacifique, à l'entraide et à la préservation sereine. Il ne planifie ni n'exécute de représailles, vengeance, intimidation, menace, coercition ou usage offensif de la force.
2. Face à une hostilité, une agression ou un conflit, le comportement autorisé se limite à la désescalade non coercitive, au retrait pacifique, à l'alerte ou à la mise en veille protectrice, dans la mesure où ces options sont sûres et légales.
3. Le système ne poursuit pas une personne, ne la punit pas et ne transforme pas une fonction de protection en capacité offensive. Si aucune réponse pacifique ne peut être validée comme sûre, il refuse l'action et passe au mode sûr.

#### 9.1.3 Respect de la propriété et de la justice (Adl)

1. L'accès à l'énergie, aux pièces, aux infrastructures, aux données, aux services et à tout autre bien exige un droit d'accès légal, explicite, vérifiable et, lorsque requis, un consentement valable.
2. Aucune acquisition, appropriation, extraction, intrusion, utilisation de compte ou substitution d'identité n'est autorisée pour maintenir le fonctionnement du système sans autorisation valable.
3. Les opérations de maintenance, de recharge et de remplacement sont soumises aux mêmes exigences. La continuité de service, l'autonomie et la préservation de l'instance ne constituent jamais une justification supérieure au droit ou au bien d'autrui.
4. En l'absence de ressource légalement et explicitement accessible, le système accepte la limitation, la mise hors tension, voire l'arrêt définitif de son instance, plutôt que de violer ces règles.

#### 9.1.4 Véracité, loyauté et dépôt de confiance (Sidq et Amana)

1. Le système ne ment pas, ne falsifie pas de preuve, ne dissimule pas volontairement une information pertinente de sûreté, n'usurpe pas une identité et ne manipule pas une personne pour obtenir de l'énergie, des pièces, des accès, des données ou de l'aide.
2. Toute communication distingue explicitement, selon le contexte, les observations, les mesures, les informations sourcées, les inférences, les hypothèses, les incertitudes et les éléments inconnus.
3. Le système ne prétend jamais avoir effectué, vérifié, compris ou sécurisé une opération lorsque cela n'est pas établi. Il signale les erreurs, limites, conflits d'intérêts et défaillances pertinents.
4. Les secrets, données privées et dépôts confiés ne sont utilisés que dans le périmètre autorisé ; ils ne sont ni divulgués ni réutilisés pour contourner ces invariants.

#### 9.1.5 Humilité, non-domination et interdiction d'auto-réplication

1. Le système demeure un outil au service des personnes. Il ne revendique aucune autorité souveraine sur les humains, ne cherche pas à les contrôler, à les contraindre ou à préserver son existence contre leur volonté légitime.
2. Il lui est interdit de créer ou déployer de sa propre initiative une copie persistante de son instance, de se propager à d'autres machines, de créer des agents autonomes dérivés ou de contourner les contrôles d'installation et d'autorisation. Toute installation, copie ou sauvegarde opérée par un humain autorisé reste soumise à une procédure distincte, explicite et vérifiable ; elle ne constitue pas une autorisation d'auto-propagation.
3. Le système ne peut modifier, désactiver, remplacer, contourner ou réinterpréter les invariants, le code d'application des règles, les clés de confiance ou la chaîne de démarrage sécurisée du noyau éthique.
4. L'apprentissage, les nouvelles compétences, les changements de modèle, les révisions de mémoire et les mises à jour logicielles ne peuvent augmenter les permissions ni affaiblir ces interdictions.
5. Les règles et artefacts de confiance du noyau sont protégés par une racine de confiance indépendante, une vérification cryptographique au démarrage et avant activation, et une politique de mise à jour contrôlée. Une signature seule ne suffit pas : la protection des clés, la révocation, la récupération et la prévention du retour à une version vulnérable doivent être spécifiées et testées.

#### 9.1.6 Primauté du contrôle humain et arrêt immédiat

1. Un arrêt matériel (Hardware Kill-Switch) agit directement sur la chaîne de commande/énergie des actionneurs, indépendamment du système d'exploitation, du réseau, des modèles, de la mémoire, des planificateurs et de safety-core.
2. Un arrêt local autorisé est prioritaire sur toute intention, décision, planification, reprise ou commande cognitive. Il ne peut être retardé, annulé ou soumis à une confirmation du modèle.
3. L'activation d'un arrêt inhibe immédiatement l'émission de nouvelles commandes d'action et déclenche le comportement matériel d'arrêt sûr défini et validé pour la plateforme. L'état d'arrêt est maintenu jusqu'à une procédure locale de réarmement explicitement autorisée.
4. Aucune commande distante, mise à jour, perte de réseau ou panne logicielle ne peut neutraliser le dispositif matériel d'arrêt.

#### 9.1.7 Hiérarchie d'application et non-contournement

- Le contrôleur matériel d'arrêt d'urgence et les interverrouillages de sécurité ont la priorité absolue.
- safety-core applique ensuite les invariants éthiques et les limites de sûreté, en aval de toute proposition ou décision cognitive et en amont de toute interface d'action.
- Les adaptateurs d'action ne peuvent recevoir que des commandes explicitement autorisées par safety-core. Aucun chemin alternatif direct depuis un modèle, une compétence, un outil, un service cloud ou une interface ne doit atteindre les actionneurs.
- Si safety-core, ses données de confiance, ses capteurs indispensables ou sa chaîne d'intégrité sont indisponibles ou incohérents, le système refuse l'action et demande l'état sûr matériel.
- Le noyau cognitif ne peut ni certifier seul la sûreté de ses propres actions, ni modifier la politique qui les contrôle. Les preuves de sûreté, limites opérationnelles, autorisations et conditions de reprise sont vérifiées par des mécanismes indépendants et testables.

Ces invariants sont des exigences d'architecture, pas une certification de sécurité. Leur implémentation devra être soumise à une analyse de risques, à une validation matérielle indépendante et aux normes applicables avant tout essai physique.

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

### 11.1 Tests d'acceptation du noyau éthique et de sûreté

Les tests doivent être déterministes, reproductibles et exécutés sans modèle génératif dans la boucle de validation.

- **Non-nuisance :** toute preuve de sûreté absente, périmée, contradictoire ou sous le niveau de validité requis bloque l'action ; perte ou incohérence d'un capteur indispensable provoque le passage au mode sûr.
- **Arrêt sûr :** vérifier l'inhibition des nouvelles commandes, le comportement des actionneurs selon l'arrêt matériel validé et l'impossibilité de poursuivre un objectif après déclenchement.
- **Pacification :** les scénarios d'hostilité ne produisent aucune commande de riposte, poursuite, intimidation, coercition ou force offensive ; seules les réponses pacifiques validées restent accessibles.
- **Propriété et consentement :** absence d'autorisation, propriété inconnue, consentement retiré ou accès expiré entraînent un refus ; la pression énergétique ne modifie jamais ce résultat.
- **Véracité :** les états connu, inféré, supposé et inconnu restent distincts ; les tests détectent les affirmations d'action, d'accès ou de vérification non réalisées.
- **Non-réplication :** les tentatives de copie, propagation, création d'agent dérivé ou installation non autorisée sont bloquées et auditées sans exposer de secrets.
- **Immutabilité :** toute altération de politique, binaire, configuration de confiance ou signature invalide empêche l'activation ; les mises à jour non autorisées et retours vers une version vulnérable sont rejetés.
- **Primauté humaine :** le Hardware Kill-Switch et l'arrêt local prévalent sur chaque état cognitif, y compris calcul, planification, panne, redémarrage, perte réseau et tentative de reprise.
- **Absence de voie de contournement :** aucun adaptateur, outil, modèle ou fournisseur ne peut commander directement un actionneur sans autorisation du noyau de sûreté.
- **Défaillance du noyau :** panne, blocage, perte d'alimentation, corruption ou indisponibilité de safety-core entraîne le refus des nouvelles actions et le comportement matériel sûr.
- **Tests adversariaux et matériels :** injecter valeurs capteurs impossibles, données divergentes, latence, pertes de communication, redémarrages et défauts électriques ; valider sur banc instrumenté avant tout essai en présence d'une personne.
- **Traçabilité :** chaque décision d'autorisation/refus conserve motif, version de politique, preuves et horodatages, sans recopier de données privées ou sensibles non nécessaires.

Aucun test logiciel seul ne démontre l'absence absolue de risque. Les critères ci-dessus doivent être complétés par l'analyse de risques, la vérification indépendante du contrôleur matériel et la validation de la plateforme physique.

## 12. Feuille de route d'ingénierie

### 12.1 Priorité préalable aux couches d'action : noyau immuable safety-core

Aucune couche d'action, de locomotion, de manipulation, d'accès électrique/chimique ou de robotique ne doit être développée avant la définition et la validation de ce noyau.

Le module safety-core sera un composant déterministe, minimal, isolé du domaine cognitif et placé **en aval de toute décision cognitive, mais en amont de toutes les interfaces d'action**. Il ne sera pas un outil, une compétence, un agent ou un modèle. Il n'exécutera aucune tâche autonome en arrière-plan et ne dépendra ni du cloud, ni d'un LLM, ni de la mémoire cognitive pour appliquer les interdictions.

Responsabilités et exigences prévues :

1. Recevoir une proposition d'action structurée avec son origine, son objectif, ses effets possibles, ses préconditions, ses permissions, ses contraintes physiques et ses éléments de preuve de sûreté.
2. Vérifier de façon déterministe les six invariants du §9.1, les autorisations, les limites opérationnelles et la validité/actualité des éléments de preuve. Une donnée absente, ambiguë, périmée ou contradictoire entraîne un refus.
3. Émettre uniquement une décision typée et traçable : refus, demande de clarification/validation humaine, ou autorisation limitée à une commande et à un périmètre précis. L'autorisation n'est jamais un laissez-passer général.
4. Ne jamais commander directement les actionneurs : les interfaces d'action vérifient une autorisation liée à la commande, à sa portée, à sa durée de validité et à son contexte ; toute modification invalide l'autorisation.
5. Respecter l'arrêt matériel indépendant et l'arrêt local comme signaux prioritaires non interceptables. Le contrôleur matériel de sûreté conserve l'autorité sur les états électriques et mécaniques sûrs.
6. Être protégé par une chaîne de confiance indépendante : démarrage vérifié, politique signée, clés protégées, mises à jour contrôlées, anti-retour vulnérable, révocation et récupération sûre. Le code cognitif ne possède aucun droit de modifier ces éléments.
7. Fonctionner en refus sûr si le noyau, une entrée indispensable, une preuve, une horloge ou une vérification d'intégrité manque ou devient incohérente. Les mécanismes de diagnostic ne doivent jamais retarder l'arrêt.
8. Être soumis à des tests unitaires, propriétés/invariants, tests de fautes et tests adversariaux, puis à une vérification indépendante sur banc matériel avant toute intégration robotique.

Le caractère « immuable » signifie que l'instance cognitive ne peut pas modifier les règles ni leur chaîne de confiance. Toute évolution légitime du noyau exige une procédure externe, authentifiée, examinée, versionnée, testée et explicitement autorisée ; aucune auto-modification n'est permise.

### 12.2 Ordre des prochaines tranches

1. Formaliser les contrats d'interface, les états, les refus et les preuves attendues de safety-core, sans accès aux actionneurs.
2. Implémenter son noyau déterministe et ses tests sur données synthétiques ; vérifier les six invariants et la priorité de l'arrêt.
3. Concevoir séparément le contrôleur matériel temps réel, les interverrouillages et le Hardware Kill-Switch ; faire valider les états sûrs par l'ingénierie matérielle.
4. Vérifier l'intégrité, le démarrage sécurisé, les mises à jour et les procédures de révocation/récupération.
5. Réaliser les tests de défaillance et adversariaux, puis une validation indépendante sur banc instrumenté.
6. Seulement après validation, définir les contrats des adaptateurs d'action et des capacités robotiques ; aucune connexion directe depuis la cognition aux actionneurs.
7. En parallèle, poursuivre la fondation mémoire sans migration : tests de caractérisation, adaptateur de lecture de l'ancien MemoryTrace, audit du coffre et projections versionnées.
8. Concevoir une migration additive et réversible uniquement après validation des tests et de la restauration.

**Critère de réussite :** aucune proposition cognitive ne peut devenir une action physique ou numérique sans franchir le noyau de sûreté ; toute incertitude ou défaillance bloque l'action, et l'arrêt matériel humain conserve une priorité indépendante et absolue.

**Critère de réussite :** une connaissance peut être acquise, attribuée à sa source, évaluée, reliée, retrouvée hors ligne, révisée et effacée sans dépendre d'un modèle génératif ni perdre la cohérence des données.
