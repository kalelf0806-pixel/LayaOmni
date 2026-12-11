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
- Le contrôleur de sécurité temps réel reste indépendant du raisonnement général.
- **Proximité silicium et interdiction du glue code :** les chemins critiques d'inférence locale, de perception et de contrôle n'utilisent pas de langages interprétés lents (notamment Python) ni d'empilements de code colle (*glue code*). Les moteurs locaux dialoguent avec le matériel au plus près de celui-ci : code natif compilé, interfaces directes C/C++/JNI vers les accélérateurs matériels, logique matérielle HDL ou code bare-metal déterministe sur le contrôleur temps réel. Toute couche intermédiaire sur ces chemins doit être justifiée, mesurée et ne peut introduire de latence ou de comportement non déterministe incompatible avec les contraintes.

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

1. Un arrêt matériel physique (Hardware Kill-Switch) doit pouvoir être activé immédiatement par toute personne présente, sans authentification, autorisation logicielle, réseau ou validation cognitive. Il agit directement sur la chaîne matérielle de commande/énergie des actionneurs, indépendamment du système d'exploitation, des modèles, de la mémoire, des planificateurs et de safety-core.
2. L'activation physique de l'arrêt d'urgence est toujours permise et prioritaire : aucune politique d'identité ou de confiance ne peut la bloquer, la retarder ou l'annuler. Le contrôleur matériel déclenche le comportement d'arrêt sûr prévalidé pour la plateforme.
3. Le réarmement du Hardware Kill-Switch et la remise en service sont des opérations distinctes de l'arrêt. Ils exigent une authentification forte de l'autorité racine ou d'un délégué disposant explicitement du droit de réarmement, ainsi que la satisfaction des conditions matérielles de sûreté. Une présence physique ou une commande vocale ne constitue pas à elle seule une autorisation.
4. Les commandes d'arrêt logicielles ou distantes, lorsqu'elles ne passent pas par le circuit physique d'urgence, sont réservées aux identités authentifiées et autorisées selon le §9.1.8. Elles ne peuvent jamais neutraliser ni remplacer l'arrêt physique.
5. Aucune commande distante, mise à jour, perte de réseau ou panne logicielle ne peut neutraliser le dispositif matériel d'arrêt. En cas d'incertitude sur l'identité, l'autorisation ou l'intégrité, le système reste arrêté et refuse le réarmement.

#### 9.1.7 Hiérarchie d'application et non-contournement

**Topologie matérielle cible : calcul cognitif, tronc cérébral de sûreté et puissance**

La topologie de référence sépare physiquement et logiquement trois domaines. Les références à NVIDIA Thor et au FPGA décrivent une cible d'architecture, pas une dépendance exclusive à un fournisseur ; les composants retenus devront être qualifiés pour la plateforme réelle.

1. **Calculateur cognitif haut niveau (par exemple NVIDIA Jetson Thor, installé dans le torse) :** exécute perception, modèles, planification et cognition. Il est considéré comme non fiable pour toute fonction critique de sûreté, même si son logiciel ou son matériel est authentifié. Il ne pilote jamais directement les moteurs et ne possède aucune autorité de déverrouillage du STO.
2. **Contrôleur temps réel indépendant (« tronc cérébral », FPGA ou logique programmable de sûreté qualifiée) :** héberge les interverrouillages, acquiert et valide les capteurs critiques, surveille les limites physiques, vérifie les autorisations safety-core et commande les états sûrs. Il dispose de son horloge, de son démarrage et de sa chaîne d'intégrité indépendants du calculateur cognitif. Les fonctions qui exigent une certification de sûreté sont réalisées dans des composants et processus qualifiés adaptés, pas présumées sûres du seul fait d'utiliser un FPGA.
3. **Cartes de puissance moteurs :** exécutent localement les protections électriques et mécaniques et disposent d'une entrée matérielle Safe Torque Off (STO) câblée, indépendante du système d'exploitation, du réseau et du calculateur cognitif. Le STO et les états sûrs associés sont définis par analyse de risques pour éviter qu'une coupure non maîtrisée ne crée un danger supplémentaire.

**Contrat obligatoire BrainToSafetyEnvelope**

4. Aucun bus, périphérique, DMA, GPIO, lien série, bus véhicule ou chemin logiciel ne doit permettre au calculateur cognitif d'adresser directement les cartes moteurs ou de contourner le contrôleur temps réel. Tout ordre de mouvement transite exclusivement par un contrat binaire déterministe `BrainToSafetyEnvelope`, reçu et interprété par le contrôleur de sûreté.
5. L'enveloppe est versionnée, bornée en taille et en fréquence, strictement typée et validée sans allocation ou interprétation non déterministe sur le chemin critique. Elle lie au minimum l'identité de session, un compteur anti-rejeu, un identifiant de commande, l'horodatage/validité, le périmètre d'action, les consignes, les limites physiques, les permissions et l'empreinte/authentification cryptographique. Les champs inconnus, incohérents, périmés, hors plage ou non authentifiés sont rejetés.
6. Un heartbeat cryptographique authentifié et séquencé prouve la continuité de la session autorisée ; sa perte, son retard au-delà du budget déterministe, une répétition ou une erreur d'intégrité entraîne le refus des nouvelles commandes et le passage au comportement sûr matériel défini pour la plateforme. Le heartbeat ne remplace jamais les interverrouillages physiques.
7. Le FPGA/contrôleur vérifie indépendamment les bornes physiques strictes (position, vitesse, accélération, couple/courant, température, enveloppes de collision, limites de puissance et autres contraintes propres à la plateforme) à partir de capteurs critiques validés. Aucune valeur fournie uniquement par le calculateur cognitif ne peut servir de preuve de respect de ces limites.
8. Le contrôleur de sûreté est seul à pouvoir transmettre des consignes autorisées aux cartes moteurs. Les cartes moteurs conservent la capacité matérielle de refuser les commandes et d'activer le STO câblé. La perte d'alimentation, du bus, du heartbeat, du contrôleur ou de la cohérence des capteurs déclenche un état sûr prévalidé, jamais une commande de mouvement improvisée.


- Le contrôleur matériel d'arrêt d'urgence et les interverrouillages de sécurité ont la priorité absolue.
- safety-core applique ensuite les invariants éthiques et les limites de sûreté, en aval de toute proposition ou décision cognitive et en amont de toute interface d'action.
- Les adaptateurs d'action ne peuvent recevoir que des commandes explicitement autorisées par safety-core. Aucun chemin alternatif direct depuis un modèle, une compétence, un outil, un service cloud ou une interface ne doit atteindre les actionneurs.
- Si safety-core, ses données de confiance, ses capteurs indispensables ou sa chaîne d'intégrité sont indisponibles ou incohérents, le système refuse l'action et demande l'état sûr matériel.
- Le noyau cognitif ne peut ni certifier seul la sûreté de ses propres actions, ni modifier la politique qui les contrôle. Les preuves de sûreté, limites opérationnelles, autorisations et conditions de reprise sont vérifiées par des mécanismes indépendants et testables.

Ces invariants sont des exigences d'architecture, pas une certification de sécurité. Leur implémentation devra être soumise à une analyse de risques, à une validation matérielle indépendante et aux normes applicables avant tout essai physique.



#### 9.1.8 Gouvernance de confiance et contrôle d'accès humain

**Autorité racine unique et authentification locale**

1. L'instance possède une seule autorité racine logique : le propriétaire légitime, enregistré lors d'une cérémonie d'enrôlement locale, explicite et vérifiable. Cette unicité désigne un rôle d'autorité, pas une identité biométrique supposée ni une reconnaissance implicite de la personne.
2. L'autorité racine s'authentifie localement et hors ligne. Les opérations privilégiées exigent une preuve cryptographique liée à un dispositif matériel local ou à une clé protégée matériellement, ainsi que le seuil multifacteur défini ci-dessous. La voix, une simple présence, une reconnaissance faciale isolée, un code transmis par un canal non authentifié ou toute commande numérique non authentifiée ne constituent jamais seuls une preuve d'autorité.
3. Aucune commande non authentifiée ne peut modifier la configuration, consulter la mémoire privée, introduire une connaissance dans le canonique, ordonner une action, arrêter le système par voie logicielle, réarmer ou remettre le système en service. L'arrêt physique d'urgence reste toujours disponible sans authentification, conformément au §9.1.6.
4. La perte ou l'indisponibilité des facteurs ne crée aucun mécanisme de contournement : les opérations privilégiées restent refusées jusqu'à une récupération locale, préétablie, vérifiable et protégée contre l'usurpation.

**Quatre familles de facteurs et seuil 3-parmi-4**

5. Quatre familles indépendantes sont enrôlées et vérifiées localement hors ligne :
   - **Mémorielle :** phrase secrète et PIN traités par une dérivation de clé résistante aux attaques hors ligne, avec sel unique, paramètres calibrés pour le matériel, limitation des essais et stockage d'un vérificateur protégé plutôt que du secret.
   - **Biométrique redondante :** au moins une modalité parmi visage 3D avec preuve de présence, voix avec preuve de présence, iris ou empreinte palmaire. Ces modalités sont des alternatives au sein d'une seule famille, et non des facteurs indépendants supplémentaires. Les gabarits sont chiffrés et protégés ; les seuils, taux d'erreur, attaques de présentation, conditions environnementales et procédures de révocation/réenrôlement sont évalués sur le matériel réel.
   - **Matérielle :** signature cryptographique défi-réponse par jeton ou puce sécurisée locale, avec protection des clés, nonce anti-rejeu et vérification hors ligne.
   - **Comportementale/gestuelle :** séquence secrète explicite issue de capteurs ou de gestes, vérifiée localement avec tolérances bornées et résistance aux rejeux. Elle n'est pas inférée passivement à partir d'un comportement ordinaire.
6. Le seuil requis est **3 familles indépendantes sur 4 (3-parmi-4)** pour le réarmement après un arrêt d'urgence, la modification du cercle de confiance, le transfert d'une autorité privilégiée et le réenrôlement ou remplacement d'un facteur perdu, compromis ou altéré. La famille biométrique compte comme une seule famille, même si plusieurs modalités sont utilisées.
7. La perte d'une modalité faciale ou vocale ne doit pas rendre le système irrécupérable : les modalités biométriques alternatives peuvent satisfaire la famille biométrique. Si la famille biométrique entière est indisponible, les trois autres familles peuvent satisfaire le seuil 3/4. La perte de deux familles n'abaisse jamais automatiquement le seuil. L'authentification prouve une identité, pas le consentement à une action ni sa sûreté ; les permissions restent distinctes, minimales et liées à l'opération et au contexte.

**Délégation explicite et révocation du cercle de confiance**

8. Seule l'autorité racine peut créer, modifier, limiter, suspendre ou révoquer une délégation. Chaque délégation identifie son titulaire, ses permissions exactes, son périmètre, ses limites, ses conditions d'activation, sa date d'expiration ou de révision et sa provenance cryptographique.
9. Les rôles possibles (par exemple opérateur délégué, personne de confiance, observateur ou tiers non autorisé) ne confèrent aucun droit par leur seul nom. Les permissions sont explicites, minimales, séparées par opération et refusées par défaut ; le droit de réarmement doit être attribué distinctement et reste soumis au seuil 3-parmi-4.
10. Toute révocation, expiration, incohérence d'identité ou impossibilité de vérifier une délégation entraîne le refus immédiat des opérations correspondantes. Les autorisations privilégiées ne sont ni héritées implicitement ni étendues par apprentissage, contexte conversationnel ou demande d'un tiers.
11. Toute personne non explicitement accréditée est considérée comme non fiable pour le contrôle du système, l'accès aux données privées et l'écriture dans la mémoire canonique. Ses apports éventuels restent clairement attribués, non fiables et non promus jusqu'à une vérification indépendante, après filtrage de confidentialité. Cette classification ne réduit jamais les protections de vie, de non-nuisance et de dignité des §9.1.1 à §9.1.3.

**Arrêt d'urgence, réarmement et commandes logicielles**

12. Le déclenchement du Hardware Kill-Switch physique reste libre pour toute personne et sans authentification. Aucune identité, permission, procédure de récupération ou règle de réseau ne peut bloquer ou retarder cet arrêt matériel.
13. Le réarmement et la remise en service sont distincts de l'arrêt. Ils exigent le seuil 3-parmi-4, une identité racine ou une délégation disposant explicitement du droit de réarmement, ainsi que la vérification préalable de l'état sûr et l'absence de défauts matériels persistants. Aucun facteur unique ni simple présence physique ne suffit.
14. Les commandes logicielles d'arrêt, de configuration, d'accès aux données et d'action nécessitent une identité authentifiée et une permission précise. Une commande logicielle ou distante non authentifiée est refusée ; elle ne doit jamais être confondue avec l'activation physique d'urgence, qui demeure toujours possible. Toute autorisation est liée à l'identité, à l'opération, à la ressource, au contexte et à une durée ou condition de validité explicite ; elle est invalidée à la moindre modification pertinente, révocation, expiration ou défaillance de vérification.

**Récupération ultime hors ligne par partage de secret**

15. Une récupération exceptionnelle peut être préparée par l'autorité racine au moyen d'un partage de secret à seuil **Shamir 2-parmi-3**, réparti sur trois supports physiques distincts et conservés séparément. Deux parts valides sont nécessaires pour reconstruire le matériel de récupération ; aucune part isolée ne révèle le secret. Les parts ne sont ni stockées ensemble ni accessibles par le réseau.
16. Cette récupération est exclusivement locale, physique, explicite et auditée. Elle restaure une autorité cryptographique de récupération limitée, puis impose une procédure de réenrôlement et de validation matérielle avant toute remise en service. Elle ne désactive ni les interverrouillages, ni safety-core, ni le seuil 3-parmi-4 pour les opérations ordinaires ; elle ne permet pas de contourner l'arrêt physique ou les invariants de sûreté.
17. La perte des parts, l'échec de reconstruction, une incohérence cryptographique ou l'impossibilité de vérifier les conditions de récupération entraînent le maintien de l'état sûr. La récupération ne peut jamais être improvisée par le système lui-même.

**Continuité et succession pacifique**

18. L'autorité racine peut définir à l'avance une politique de continuité, désigner un ou plusieurs successeurs ordonnés et préciser les conditions vérifiables d'activation, les permissions transférées, les limites et les modalités de révocation. Une succession n'est valide que si elle a été explicitement préparée et authentifiée avant l'indisponibilité de l'autorité racine.
19. En l'absence prolongée du propriétaire, aucune personne ne devient autorité racine par simple présence, proximité, déclaration, commande vocale ou urgence alléguée. À défaut d'une succession préautorisée et vérifiable, le système conserve un état sûr et limite ses fonctions aux comportements non dangereux déjà autorisés.
20. Une politique de continuité peut prévoir un mode autonome pacifique, strictement borné aux fonctions préalablement autorisées et évaluées comme sûres. Ce mode ne peut élargir les permissions, accéder à des ressources ou données privées supplémentaires, modifier les règles du noyau, créer des copies ou agents, ni contourner les invariants du §9.1. Toute ambiguïté entraîne le maintien ou le retour à l'état sûr.
21. La succession et la continuité ne transfèrent que les pouvoirs explicitement définis ; elles ne permettent ni prise de contrôle hostile, ni auto-désignation, ni acquisition d'autorité par le système lui-même. Les événements d'enrôlement, de délégation, de révocation, d'arrêt, de réarmement et de succession sont journalisés avec horodatage et preuve d'intégrité, sans exposer de secrets ni de données privées inutiles.

**Absence absolue de réveil ou de déverrouillage à distance**

22. À l'état de repos/verrouillé, aucun paquet réseau, signal radio, commande cloud, commande vocale, message applicatif ou événement distant ne peut réveiller, déverrouiller, authentifier ou faire exécuter une action au système. Le Wake-on-LAN et tout mécanisme équivalent de réveil réseau sont désactivés matériellement et logiciellement ; aucun mot-clé vocal distant ne constitue un mécanisme de réveil.
23. Le retour depuis le repos privilégié exige une activation locale physique prévue à cet effet, suivie de l'authentification et des contrôles de sûreté applicables. Les communications réseau ne peuvent être réactivées qu'après cette séquence locale. Cette interdiction ne limite jamais le déclenchement physique libre de l'arrêt d'urgence.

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

- **Autorité racine et authentification :** une seule autorité racine peut être enrôlée ; les opérations privilégiées sont refusées sans preuve cryptographique locale et facteurs requis ; voix, présence ou commande numérique non authentifiée ne permettent ni configuration, ni accès privé, ni action, ni arrêt logiciel, ni réarmement.
- **Délégation et révocation :** seuls les changements signés/validés par l'autorité racine modifient le cercle de confiance ; permissions minimales, expirations et révocations sont appliquées immédiatement ; un tiers non accrédité ne peut ni contrôler, ni consulter les données privées, ni écrire directement dans la mémoire canonique ; ses apports restent non fiables et non promus.
- **Arrêt physique et réarmement :** toute personne peut déclencher le Hardware Kill-Switch physique sans authentification ; seul le propriétaire racine ou un délégué explicitement habilité peut réarmer et remettre en service ; une commande logicielle ou distante non authentifiée est refusée ; aucune défaillance d'authentification ne bloque l'arrêt physique.
- **Continuité et succession :** une succession n'est activée que si elle a été préautorisée, authentifiée et si ses conditions sont réunies ; absence du propriétaire sans successeur vérifiable ne transfère aucune autorité ; le mode autonome pacifique reste limité aux permissions préétablies et revient à l'état sûr en cas d'ambiguïté.
- **Absence de voie de contournement :** aucun adaptateur, outil, modèle ou fournisseur ne peut commander directement un actionneur sans autorisation du noyau de sûreté.
- **Défaillance du noyau :** panne, blocage, perte d'alimentation, corruption ou indisponibilité de safety-core entraîne le refus des nouvelles actions et le comportement matériel sûr.
- **Tests adversariaux et matériels :** injecter valeurs capteurs impossibles, données divergentes, latence, pertes de communication, redémarrages et défauts électriques ; valider sur banc instrumenté avant tout essai en présence d'une personne.
- **Traçabilité :** chaque décision d'autorisation/refus conserve motif, version de politique, preuves et horodatages, sans recopier de données privées ou sensibles non nécessaires.

Aucun test logiciel seul ne démontre l'absence absolue de risque. Les critères ci-dessus doivent être complétés par l'analyse de risques, la vérification indépendante du contrôleur matériel et la validation de la plateforme physique.

## 12. Feuille de route d'ingénierie

### 12.1 Priorité préalable aux couches d'action : noyau immuable safety-core

Aucune couche d'action, de locomotion, de manipulation, d'accès électrique/chimique ou de robotique ne doit être développée avant la définition et la validation de ce noyau.

Le module safety-core sera un composant déterministe, minimal, isolé du domaine cognitif et placé **en aval de toute décision cognitive, mais en amont de toutes les interfaces d'action**. Il ne sera pas un outil, une compétence, un agent ou un modèle. Il n'exécutera aucune tâche autonome en arrière-plan et ne dépendra ni du cloud, ni d'un LLM, ni de la mémoire cognitive pour appliquer les interdictions.

**Séparation matérielle et interface avec les actionneurs**

Le calculateur cognitif haut niveau (par exemple NVIDIA Thor) est traité comme non fiable sur le plan critique. Il communique avec le contrôleur temps réel indépendant (FPGA ou contrôleur qualifié) uniquement au moyen du contrat déterministe `BrainToSafetyEnvelope`. Aucun chemin de commande directe vers les cartes moteurs n'est autorisé. Le contrôleur valide heartbeat cryptographique, séquencement anti-rejeu, fraîcheur, permissions et bornes physiques issues des capteurs critiques. Les cartes de puissance conservent un Safe Torque Off matériel câblé et des protections locales indépendantes. La perte de communication ou de cohérence entraîne l'état sûr validé de la plateforme.

**Gouvernance d'accès et récupération**

Toute opération privilégiée applique l'authentification locale hors ligne 3-parmi-4 décrite au §9.1.8, avec familles mémorielle, biométrique redondante, matérielle et comportementale/gestuelle. La récupération ultime 2-parmi-3 par partage de secret Shamir est une procédure physique locale de récupération d'autorité, non un mode de contournement du noyau ou des permissions ordinaires. Aucun réveil ou déverrouillage distant, Wake-on-LAN ou réveil vocal au repos n'est permis.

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
3. Concevoir séparément le contrôleur matériel temps réel/FPGA, les interverrouillages, le protocole BrainToSafetyEnvelope, le heartbeat cryptographique, les limites physiques et le Hardware Kill-Switch ; valider l'indépendance des cartes moteurs et le STO câblé par analyse de risques et ingénierie matérielle.
4. Définir, analyser et tester l'authentification locale hors ligne 3-parmi-4, les modalités biométriques redondantes, la protection des gabarits, le partage Shamir 2-parmi-3 et les scénarios de perte de facteurs, sans mécanisme de réveil distant.
5. Vérifier l'intégrité, le démarrage sécurisé, les mises à jour et les procédures de révocation/récupération.
6. Réaliser les tests de défaillance et adversariaux, puis une validation indépendante sur banc instrumenté.
7. Seulement après validation, définir les contrats des adaptateurs d'action et des capacités robotiques ; aucune connexion directe depuis la cognition aux actionneurs.
8. En parallèle, poursuivre la fondation mémoire sans migration : tests de caractérisation, adaptateur de lecture de l'ancien MemoryTrace, audit du coffre et projections versionnées.
9. Concevoir une migration additive et réversible uniquement après validation des tests et de la restauration.

**Critère de réussite :** aucune proposition cognitive ne peut devenir une action physique ou numérique sans franchir le noyau de sûreté ; toute incertitude ou défaillance bloque l'action, et l'arrêt matériel humain conserve une priorité indépendante et absolue.

