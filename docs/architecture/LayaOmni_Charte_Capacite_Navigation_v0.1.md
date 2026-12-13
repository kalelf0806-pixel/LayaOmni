LayaOmni — Charte de capacité de navigation

Version : 0.1
Statut : Document de référence architectural
Périmètre : Navigation, localisation, perception spatiale, planification spatio-temporelle et autonomie énergétique

---

1. Objet et ambition

LayaOmni doit progressivement acquérir une capacité de compréhension et de navigation du monde physique.

La navigation ne doit pas se limiter à suivre des coordonnées GPS ou à calculer un itinéraire entre deux points. Laya doit pouvoir comprendre un territoire, interpréter son environnement, évaluer les possibilités de déplacement, anticiper les difficultés et adapter ses décisions à l'évolution de la situation.

À terme, cette capacité doit permettre à Laya d'accompagner un robot humanoïde dans ses déplacements, tout en restant utilisable sur différents supports matériels : téléphone, ordinateur, serveur et plateforme robotique.

La capacité de navigation doit pouvoir évoluer avec les connaissances, les capteurs, les ressources matérielles et les progrès scientifiques.

2. Principes fondamentaux

La navigation de Laya repose sur les principes suivants :

1. Compréhension du monde réel : ne pas confondre une carte avec la réalité physique du terrain.
2. Perception continue : confronter les informations cartographiques aux observations des capteurs.
3. Fusion des connaissances : combiner données géographiques, scientifiques, environnementales et observations directes.
4. Adaptation : réviser un itinéraire lorsque les conditions changent.
5. Autonomie énergétique : intégrer les ressources énergétiques dans les décisions de déplacement.
6. Incertitude explicite : conserver une estimation de la confiance accordée aux positions, mesures et prévisions.
7. Sécurité prioritaire : aucune mission ne justifie de contourner les limites de sécurité.
8. Évolutivité : pouvoir étudier et proposer de nouvelles méthodes de navigation.
9. Résilience : ne pas dépendre d'un fournisseur, d'un service distant ou d'une connexion unique.
10. Traçabilité : conserver les sources, versions, hypothèses et résultats des décisions importantes.

Les paramètres, seuils et capacités ne doivent pas être fixés arbitrairement. Ils doivent être déterminés à partir des caractéristiques réelles du matériel, des capteurs, de l'environnement et des résultats des évaluations.

3. Compréhension territoriale et géographique

Laya doit progressivement pouvoir analyser un territoire à plusieurs échelles :

- environnement immédiat ;
- bâtiment et espaces intérieurs ;
- quartier et agglomération ;
- réseau routier et chemins ;
- reliefs et formations géographiques ;
- régions et territoires nationaux ;
- environnement naturel et espaces non aménagés.

Cette compréhension doit notamment couvrir :

- distances, directions et dénivelés ;
- altitude et variations d'altitude ;
- pentes, escarpements et obstacles ;
- cours d'eau, plans d'eau et zones humides ;
- routes, chemins, sentiers et passages ;
- bâtiments, infrastructures et espaces accessibles ;
- végétation et caractéristiques environnementales ;
- zones dangereuses ou temporairement impraticables ;
- ressources disponibles et points d'intérêt.

Laya doit pouvoir croiser ces informations avec ses connaissances scientifiques et techniques pour mieux comprendre les caractéristiques d'un lieu.

Une information cartographique ne doit jamais être considérée comme une garantie de franchissabilité physique.

4. Cartographie et souveraineté des données

4.1 Affichage cartographique

La solution de référence envisagée est :

- MapLibre Native Android pour l'affichage cartographique ;
- OpenStreetMap pour les données géographiques ;
- des cartes et données locales pour assurer le fonctionnement hors connexion.

Les styles, sources et jeux de données doivent pouvoir être remplacés sans reconstruire toute l'architecture.

4.2 Géocodage

Nominatim est envisagé pour le géocodage, avec une préférence pour une instance maîtrisée ou auto-hébergée.

Le système doit pouvoir convertir des noms de lieux en coordonnées et effectuer l'opération inverse, tout en conservant la provenance des résultats.

4.3 Calcul d'itinéraires

Valhalla est le moteur géographique principal envisagé.

Il devra être évalué pour :

- la navigation routière ;
- la marche ;
- le vélo ;
- les différents profils de déplacement disponibles ;
- les contraintes d'accessibilité ;
- le calcul et le recalcul d'itinéraires.

OSRM constitue une solution alternative pour le routage routier.

D'autres moteurs pourront être étudiés si leurs capacités apportent un avantage démontré.

Valhalla reste un moteur de calcul d'itinéraires sur réseau géographique. Il ne remplace pas le système de navigation robotique locale.

4.4 Fonctionnement hors connexion

Laya doit pouvoir exploiter des cartes et des données géographiques locales.

L'architecture devra permettre de sélectionner et de gérer :

- des cartes nationales ;
- des cartes régionales ;
- des cartes départementales ;
- des zones géographiques personnelles ;
- les données nécessaires au routage ;
- les index et métadonnées associés.

Le téléchargement devra tenir compte de l'espace disponible, de la taille des données et de leur intégrité.

Les données téléchargées devront être versionnées et vérifiées.

Laya ne doit pas dépendre du téléchargement massif de tuiles depuis les serveurs publics OpenStreetMap. Les données devront provenir de sources et de services dont les conditions d'utilisation autorisent leur exploitation.

5. Localisation et fusion des capteurs

La position d'un robot ne peut pas être déterminée durablement par un seul capteur.

Laya devra pouvoir exploiter, selon l'équipement disponible :

- GNSS et GPS ;
- centrales inertielles (IMU) ;
- accéléromètres ;
- gyroscopes ;
- magnétomètres et boussoles ;
- odométrie des roues ou des articulations ;
- caméras ;
- capteurs de profondeur ;
- LiDAR ;
- capteurs de proximité ;
- autres sources de localisation compatibles.

Les informations devront être fusionnées pour estimer :

- position ;
- orientation ;
- vitesse ;
- accélération ;
- altitude ;
- déplacement relatif ;
- incertitude de localisation.

Le système devra détecter les incohérences entre capteurs, les pertes de signal, les dérives et les mesures aberrantes.

La position estimée devra être accompagnée d'une représentation de son incertitude. Une position incertaine ne doit pas être présentée comme une position exacte.

6. Perception visuelle et compréhension spatiale

Laya devra progressivement développer une perception de son environnement à partir des données visuelles et spatiales.

Les capacités recherchées comprennent :

- reconnaissance de caractéristiques visuelles ;
- comparaison de scènes successives ;
- estimation des déplacements relatifs ;
- reconnaissance d'obstacles ;
- estimation des distances ;
- compréhension de la géométrie locale ;
- identification de changements dans l'environnement ;
- association des observations à une carte existante.

SIFT pourra être étudié pour l'extraction et la mise en correspondance de caractéristiques visuelles.

Cette méthode ne constitue pas à elle seule un système complet de compréhension spatiale. Elle pourra être associée à d'autres techniques de vision et de perception.

7. SLAM et construction de cartes

Laya devra pouvoir étudier et exploiter les techniques de SLAM (Simultaneous Localization and Mapping).

L'objectif est de permettre au robot de construire ou d'améliorer une représentation de son environnement tout en estimant sa propre position.

Les familles de méthodes à étudier comprennent :

- SLAM visuel ;
- SLAM LiDAR ;
- SLAM visuo-inertiel ;
- odométrie visuelle ;
- fusion de données multi-capteurs ;
- détection et fermeture de boucles ;
- optimisation de graphes de poses.

Deux travaux portant le nom SLAM-DUNK devront faire l'objet d'études distinctes :

1. SLAM-DUNK — Analytical SLAM without linearization, de Tan, Lohmiller et Slotine (2017).
2. SLAM Dunk: A recipe for long horizon egocentric SLAM in the wild (2026).

Ces deux travaux ne doivent pas être confondus. Leur pertinence, leurs hypothèses, leurs limites, leurs ressources de calcul et leurs conditions d'application devront être évaluées avant toute intégration.

Laya pourra comparer plusieurs approches et proposer de nouvelles combinaisons, à condition de les expérimenter dans un environnement isolé avant toute utilisation réelle.

8. Planification des déplacements

La planification devra être organisée en plusieurs niveaux complémentaires.

8.1 Planification géographique globale

Elle détermine un itinéraire général entre une origine et une destination à partir des données cartographiques.

Valhalla constitue le moteur principal envisagé à ce niveau.

8.2 Planification locale

Elle analyse les possibilités de déplacement à proximité du robot.

Elle doit prendre en compte :

- obstacles fixes et mobiles ;
- largeur des passages ;
- hauteur disponible ;
- pente ;
- irrégularités du sol ;
- stabilité ;
- franchissabilité ;
- dimensions et capacités physiques du robot.

Un chemin disponible sur une carte n'est pas nécessairement franchissable par le robot.

8.3 Replanification

Lorsque le chemin devient impraticable, que la position change ou qu'un événement apparaît, Laya doit pouvoir réévaluer son itinéraire.

Les méthodes A*, Dijkstra et D* Lite pourront être étudiées pour les différentes situations de recherche de chemin et de replanification.

RRT et RRT* pourront être évalués pour la planification de trajectoires dans des espaces continus et contraints.

Le choix d'une méthode dépendra du problème, des données disponibles et des capacités matérielles.

9. Modèles probabilistes et décision séquentielle

La navigation implique des informations incomplètes, incertaines et parfois contradictoires.

Laya devra pouvoir étudier plusieurs familles de méthodes :

- modèles de Markov ;
- modèles de Markov cachés ;
- filtres de Kalman étendus (EKF) ;
- filtres particulaires ;
- Monte Carlo Localization (MCL) ;
- méthodes de Monte Carlo ;
- Monte Carlo Tree Search (MCTS) ;
- processus de décision markoviens (MDP).

Ces méthodes pourront servir à estimer une position, représenter des états incertains, comparer des scénarios ou planifier des décisions successives.

Laya ne devra pas choisir une méthode uniquement en fonction de sa réputation ou de sa complexité. Elle devra la confronter à des scénarios de test et mesurer ses performances.

L'apprentissage par renforcement pourra être étudié dans des environnements simulés et contraints. Il ne devra pas autoriser directement une exploration physique non contrôlée.

10. Trajectoire spatio-temporelle et énergie

La trajectoire ne doit pas être représentée uniquement par une succession de coordonnées géographiques.

Le modèle conceptuel devra intégrer :

- X : position longitudinale ou coordonnée spatiale ;
- Y : position latitudinale ou coordonnée spatiale ;
- Z : altitude ;
- T : temps ;
- E : état énergétique associé au déplacement.

On peut représenter une trajectoire par :

P(t) = (x(t), y(t), z(t), t)

et lui associer un état énergétique E(t).

La planification devra également considérer :

- vitesse ;
- orientation ;
- accélération ;
- limites physiques ;
- incertitude ;
- état du terrain ;
- conditions environnementales ;
- consommation énergétique prévisionnelle.

L'énergie constitue un état de planification supplémentaire, et non une simple information affichée à côté de la carte.

11. Gestion énergétique et autonomie de déplacement

Laya devra intégrer les ressources énergétiques à la préparation et au déroulement d'une mission.

Elle devra pouvoir connaître ou estimer :

- niveau de charge ;
- état de santé de la batterie ;
- capacité réellement disponible ;
- consommation instantanée ;
- consommation historique ;
- puissance demandée selon les mouvements ;
- consommation selon le terrain ;
- réserve nécessaire ;
- possibilités de recharge compatibles.

Avant un déplacement, elle devra estimer l'énergie nécessaire pour atteindre la destination, avec une marge tenant compte des incertitudes.

Elle devra pouvoir rechercher :

- stations de recharge ;
- points d'alimentation compatibles ;
- stations d'accueil ;
- batteries échangeables ;
- autres sources d'énergie compatibles avec son équipement.

La compatibilité électrique et physique devra être vérifiée. Une prise, une borne ou une installation ne devra jamais être considérée comme compatible sans vérification.

Une alimentation solaire ne pourra être envisagée que si le robot possède un équipement adapté.

11.1 Stratégies énergétiques

Le système devra pouvoir adapter son fonctionnement selon ses ressources :

- fonctionnement normal ;
- économie d'énergie ;
- réserve ;
- situation critique ;
- urgence.

Les conditions de transition entre ces états devront être calculées en fonction du matériel, de la santé de la batterie, du terrain, de la consommation estimée, des possibilités de recharge et des incertitudes.

Aucun pourcentage universel ne devra être codé en dur comme seuil de sécurité.

11.2 Recherche d'une source d'énergie

Si la destination initiale ne peut plus être atteinte dans des conditions sûres, Laya devra pouvoir rechercher une solution de recharge ou un point de mise en sécurité.

Valhalla pourra contribuer à calculer l'itinéraire géographique vers une source compatible, tandis que le planificateur local devra vérifier la faisabilité physique du trajet.

Après recharge, Laya pourra recalculer la mission initiale en tenant compte des nouvelles conditions.

Une mission ne doit jamais devenir une obligation lorsque l'énergie ou la sécurité ne permettent plus de la poursuivre.

12. Événements et adaptation à l'environnement

Laya devra pouvoir intégrer les événements qui modifient les conditions de navigation :

- route barrée ;
- obstacle imprévu ;
- travaux ;
- météo défavorable ;
- inondation ;
- terrain dégradé ;
- changement de circulation ;
- présence d'êtres vivants ;
- perte de localisation ;
- indisponibilité d'un service ;
- panne ou dégradation d'un capteur.

Elle devra confronter les informations externes à ses propres observations.

Une donnée ancienne, non vérifiée ou incertaine devra être identifiée comme telle.

La navigation devra privilégier les solutions qui préservent les personnes, les animaux et l'environnement.

13. Sécurité robotique et autorité de contrôle

La séparation entre intelligence de planification et contrôle physique est fondamentale.

Laya est le cerveau de compréhension, d'analyse et de planification.

Elle peut :

- analyser une situation ;
- proposer un déplacement ;
- comparer des itinéraires ;
- anticiper des difficultés ;
- formuler une stratégie ;
- demander une validation ;
- réviser un plan.

Le contrôleur robotique indépendant conserve l'autorité sur l'exécution physique.

Il doit notamment assurer :

- limites articulaires et mécaniques ;
- contrôle temps réel des actionneurs ;
- limites de vitesse et d'accélération ;
- détection des collisions ;
- arrêt d'urgence ;
- prévention des mouvements dangereux ;
- gestion des défaillances critiques.

Une décision de Laya ne doit jamais pouvoir désactiver ou contourner ces protections.

En cas de désaccord, d'incertitude excessive ou de défaillance, le contrôleur indépendant doit pouvoir refuser le mouvement ou déclencher une mise en sécurité.

La protection du vivant et la non-agression priment sur l'accomplissement d'une mission.

14. Adaptation aux capacités matérielles

L'architecture doit pouvoir fonctionner sur des plateformes différentes.

Les capacités disponibles devront être évaluées dynamiquement à partir de :

- processeur ;
- mémoire vive ;
- espace de stockage ;
- accélération graphique ;
- accélérateurs spécialisés ;
- consommation électrique ;
- température ;
- autonomie disponible ;
- capteurs présents ;
- connectivité ;
- capacités de calcul locales et distantes.

Les traitements devront pouvoir être adaptés au matériel disponible.

Un téléphone pourra par exemple assurer certaines fonctions de localisation, de cartographie et de planification légère, tandis qu'un ordinateur ou un serveur pourra prendre en charge des traitements plus lourds.

Le passage d'un environnement local à un environnement distant ne devra pas entraîner une perte de cohérence des données ni une dépendance obligatoire au réseau.

15. Évolution scientifique et expérimentation autonome

Laya devra progressivement être capable d'étudier les méthodes scientifiques et techniques liées à la navigation.

Elle pourra :

- découvrir de nouveaux algorithmes ;
- comparer plusieurs architectures ;
- identifier les limites des méthodes existantes ;
- combiner des techniques compatibles ;
- proposer de nouvelles représentations spatiales ;
- concevoir des expériences ;
- analyser les résultats ;
- proposer des améliorations.

Les expérimentations devront se dérouler dans un environnement isolé, avec des jeux de données, simulations et scénarios reproductibles.

Une nouvelle méthode ne pourra pas être considérée comme fiable simplement parce qu'elle fonctionne sur quelques exemples.

Elle devra être évaluée sur :

- précision ;
- robustesse ;
- consommation de ressources ;
- comportement face aux erreurs ;
- résistance aux changements de conditions ;
- capacité de récupération ;
- sécurité ;
- reproductibilité.

Les méthodes validées pourront être proposées pour intégration, avec justification, résultats, limites et versionnement.

Toute modification d'un composant critique devra rester soumise à une validation et à des tests adaptés.

16. Architecture fonctionnelle de référence

L'architecture devra séparer les responsabilités suivantes :

1. Acquisition des données géographiques et environnementales.
2. Gestion des cartes et des données locales.
3. Localisation et fusion multi-capteurs.
4. Perception visuelle et spatiale.
5. Construction et actualisation des cartes.
6. Compréhension territoriale.
7. Routage géographique global.
8. Planification robotique locale.
9. Planification spatio-temporelle.
10. Estimation et gestion énergétique.
11. Gestion des événements et replanification.
12. Vérification des contraintes de sécurité.
13. Évaluation et expérimentation des méthodes.

Ces composants devront communiquer par des interfaces explicites et documentées.

Ils ne devront pas être enfermés dans une architecture rigide empêchant l'ajout ou le remplacement de méthodes.

17. Validation et critères de réussite

La capacité de navigation devra être développée progressivement.

Les essais devront couvrir notamment :

- localisation en environnement dégagé ;
- localisation en environnement urbain ;
- perte temporaire du signal GNSS ;
- dérive des capteurs inertiels ;
- déplacement en intérieur ;
- construction d'une carte inconnue ;
- détection d'obstacles ;
- passage dans des espaces contraints ;
- terrain en pente ;
- terrain irrégulier ;
- obstacle imprévu ;
- itinéraire interrompu ;
- perte de connexion ;
- indisponibilité de Valhalla ;
- utilisation d'OSRM en solution alternative ;
- fonctionnement hors connexion ;
- estimation de l'autonomie ;
- recherche d'une source de recharge ;
- panne d'un capteur ;
- défaillance d'un service ;
- arrêt de sécurité.

Les tests devront être reproductibles, documentés et adaptés à chaque plateforme.

Les résultats devront distinguer les performances observées, les limites connues et les capacités encore théoriques.

18. Principes de mise en œuvre

L'intégration devra se faire progressivement, sans introduire prématurément des composants trop lourds.

L'ordre de développement devra être guidé par les dépendances techniques, les ressources disponibles et les résultats des tests.

Valhalla est retenu comme moteur géographique principal envisagé, mais son déploiement définitif devra être précédé d'une évaluation de ses performances sur les plateformes ciblées.

Les données cartographiques, les moteurs de routage, les algorithmes de localisation et les méthodes de perception devront pouvoir évoluer indépendamment.

Aucune méthode expérimentale ne devra être introduite directement dans le système de contrôle physique sans validation.

19. Vision à long terme

L'objectif final est que Laya puisse comprendre son environnement physique, se localiser, apprendre la géographie d'un territoire, anticiper les déplacements, évaluer les ressources nécessaires et participer à la navigation d'un robot humanoïde.

Elle devra pouvoir apprendre non seulement à utiliser des cartes, mais aussi à améliorer sa compréhension de l'espace par l'observation, l'expérience, la documentation scientifique et l'expérimentation.

La navigation doit devenir une capacité cognitive intégrée, reliant perception, mémoire, connaissance, raisonnement, planification et action contrôlée.

Laya devra pouvoir évoluer intellectuellement et techniquement sans que cette évolution compromette la sécurité, la dignité ou la protection du vivant.

---

Fin de la charte — Version 0.1

Règle de gouvernance : toute évolution de cette charte devra être justifiée, versionnée et conservée dans l'historique documentaire de LayaOmni. Une modification ne sera considérée comme adoptée qu'après examen et validation.