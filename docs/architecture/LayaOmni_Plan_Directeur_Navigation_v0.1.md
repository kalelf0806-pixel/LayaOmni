<!--
Provenance : transcription Markdown du document Dropbox « LayaOmni — Navigation, perception spatiale et autonomie énergétique — Plan directeur v0.1.html »
Date du document source : 12 décembre 2026
SHA-256 du fichier HTML source : d1ff82b57796673d087cdfbf2ef579957ab1bd655440ea1b966da37cd8a970ed
Conversion réalisée le 13 décembre 2026, sans modification du contenu.
-->

# LayaOmni — Navigation, perception spatiale et autonomie énergétique — Plan directeur v0.1

## Objet et statut

Ce document définit le plan directeur du système géographique, de localisation, de navigation et d'autonomie énergétique de LayaOmni. Il vise le téléphone Android actuel comme plateforme d'expérimentation, mais ne doit pas figer l'architecture destinée à un futur robot humanoïde et à NVIDIA Thor.

Version : 0.1 — 12 décembre 2026

État : orientations approuvées en conversation ; audit technique, étude des licences, benchmarks et validation avant implémentation.

Périmètre : cartographie, géodonnées, localisation multi-capteurs, SLAM, planification de trajectoire, temps, énergie, navigation multimodale, sécurité.

## 1. Vision et principes

Laya ne doit pas être un simple GPS. Elle doit comprendre un territoire, estimer sa propre position et son incertitude, planifier des déplacements, interpréter les reliefs et les obstacles, repérer des ressources, anticiper son autonomie et adapter son trajet aux événements réels.

Principes :

- fonctionnement local et hors connexion pour les fonctions essentielles, dans les limites des données installées ;
- souveraineté des données et possibilité d'auto-héberger les services ;
- résilience : plusieurs moteurs interchangeables, aucun fournisseur unique critique ;
- séparation entre planification globale, localisation, perception locale et contrôle physique ;
- données cartographiques datées, sourcées, versionnées et vérifiables ;
- calcul des ressources matérielles et énergétiques selon le matériel réel, sans seuils métier arbitraires codés en dur ;
- apprentissage et expérimentation dans un environnement isolé ;
- sécurité matérielle indépendante du cerveau cognitif.

## 2. Modèle de déplacement : espace, temps et énergie

La trajectoire doit être planifiée dans les trois dimensions spatiales et dans le temps. L'énergie devient une variable d'état supplémentaire.

Représentation conceptuelle :

P(t) = (x(t), y(t), z(t), t, E(t), v(t), orientation(t), incertitude(t))

- X/Y : coordonnées horizontales dans un référentiel explicite.
- Z : altitude, dénivelé, pente et géométrie verticale.
- T : temps, heure de passage, durée, contraintes temporelles et événements.
- E : énergie disponible, consommation estimée, réserve et possibilités de recharge.
- v/orientation : vitesse, direction, accélération et état cinématique.
- incertitude : précision estimée et confiance dans la localisation et le modèle.

Le temps n'est pas simplement une étiquette : il influence la circulation, la météo, l'accessibilité, les horaires, les obstacles temporaires, la disponibilité des infrastructures et l'heure d'arrivée.

Le planificateur doit distinguer :

- trajet cartographique théorique ;
- trajectoire physiquement franchissable par le corps du robot ;
- trajectoire effectivement exécutée ;
- trajectoire révisée après observation et estimation.

## 3. Architecture en couches

### 3.1 Données géographiques et cartographie

OpenStreetMap est une source géographique majeure, mais ne constitue pas à lui seul un service complet. Prévoir des données locales et des sources complémentaires :

- réseau routier, chemins, sentiers et restrictions ;
- bâtiments, adresses, équipements et infrastructures ;
- hydrographie, plans d'eau et zones humides ;
- relief, modèle numérique de terrain, pentes et exposition ;
- occupation du sol, végétation et couverture ;
- géologie, sols, risques naturels et ressources ;
- transports collectifs et horaires lorsque disponibles ;
- infrastructures énergétiques et points de recharge compatibles.

Chaque jeu de données doit conserver source, licence, date d'extraction, emprise géographique, version, système de coordonnées, résolution, empreinte et procédure de mise à jour.

Ne pas assimiler une carte OSM à une vérité exhaustive : couverture et précision varient selon les territoires et les contributeurs.

### 3.2 Affichage cartographique

MapLibre Native Android est le candidat privilégié pour l'affichage cartographique libre et l'utilisation de styles et de données hors ligne. Évaluer les formats de tuiles, styles, attribution, stockage et licences.

Ne pas télécharger massivement les tuiles des serveurs publics OpenStreetMap pour constituer un cache hors ligne. Utiliser des données et services dont les conditions autorisent explicitement le téléchargement, la génération et le stockage hors ligne.

PMTiles et MBTiles sont des pistes à évaluer selon les besoins de lecture, mises à jour, accès aléatoire et intégration Android. Ne pas choisir un format avant benchmark.

### 3.3 Géocodage

Nominatim est un candidat open source pour transformer adresses et noms de lieux en coordonnées et inversement. Préférer une instance maîtrisée/auto-hébergée pour les usages soutenus et hors ligne, avec index locaux adaptés.

L'instance publique Nominatim n'est pas un service à interroger massivement ni un moteur d'autocomplétion libre : respecter strictement sa politique d'utilisation. Prévoir un adaptateur de fournisseur et une recherche locale de secours.

### 3.4 Routage global

Valhalla est retenu comme moteur principal candidat pour le calcul d'itinéraires multimodaux et la planification globale :

- voiture, marche et vélo ;
- profils de déplacement et contraintes ;
- instructions de navigation ;
- matrices de distances et durées ;
- isochrones et analyse d'accessibilité ;
- données préparées et déploiement contrôlé.

OSRM est retenu comme moteur alternatif, particulièrement pour le routage routier performant. GraphHopper peut être évalué comme autre alternative selon les profils, les besoins Java et les conditions de licence.

Les moteurs sont derrière une interface interne stable. Le planificateur choisit un moteur en fonction de la disponibilité des données, du mode, de la qualité, du coût et de la confiance. Ne pas supposer que tous les moteurs supportent les mêmes profils ou fonctionnalités.

### 3.5 Navigation locale et franchissabilité

Valhalla ne remplace pas un planificateur robotique local. Un second système doit analyser les obstacles et déterminer si la trajectoire est réellement praticable pour le robot :

- largeur et hauteur libres ;
- marches, escaliers, bordures et ruptures de pente ;
- pente longitudinale et transversale ;
- adhérence, stabilité et nature du sol ;
- obstacles fixes et mobiles ;
- capacités articulaires, équilibre, portée et limites physiques ;
- zones interdites ou dangereuses.

La carte globale propose une route ; la perception et le planificateur local valident et ajustent la trajectoire réelle.

## 4. Localisation et fusion multi-capteurs

Sources possibles selon la plateforme :

- GNSS multi-constellation : position, vitesse, temps et qualité du signal ;
- IMU : gyroscopes et accéléromètres ;
- magnétomètre/boussole : cap de référence, avec détection des perturbations ;
- odométrie des roues ou estimation de mouvement des articulations ;
- caméras monoculaires, stéréo ou profondeur ;
- LiDAR ou capteurs de profondeur ;
- baromètre/altimètre ;
- balises ou repères locaux lorsque disponibles.

Une fusion multi-capteurs doit estimer pose, vitesse, biais des capteurs et covariance/incertitude. EKF/UKF, filtres particulaires et méthodes de graphe de facteurs sont des familles à comparer selon les capteurs et la dynamique.

La boussole seule n'est pas une référence fiable : moteurs, structures métalliques et champs magnétiques locaux peuvent la perturber. Le GNSS peut être indisponible ou multipath en intérieur, en ville dense, sous couvert végétal ou en tunnel. L'odométrie dérive. La vision souffre de faible lumière, répétition de motifs, flou et occlusion. Le système doit détecter les dégradations et réévaluer la confiance.

Le système doit toujours pouvoir exprimer une position estimée accompagnée d'une incertitude et des sources qui la soutiennent, plutôt que prétendre connaître une position exacte.

## 5. SLAM, vision et algorithmes

Algorithmes à inventorier et comparer, sans les activer tous simultanément :

- SIFT et autres descripteurs/points d'intérêt pour l'appariement visuel ;
- visual SLAM, visual-inertial SLAM, LiDAR SLAM et approches multi-capteurs ;
- odométrie visuelle et inertielle ;
- EKF/UKF, filtres particulaires et Monte-Carlo Localization ;
- modèles de Markov et localisation probabiliste ;
- fermeture de boucle et détection de lieux déjà vus ;
- graphes de facteurs et optimisation de pose ;
- A\*, Dijkstra, D\* Lite pour le chemin global ou sa révision ;
- RRT/RRT\* et méthodes adaptées à l'espace de configuration robotique ;
- Monte-Carlo Tree Search ou optimisation stochastique pour certaines décisions multi-étapes ;
- méthodes de planification prédictive et optimisation sous contraintes.

### 5.1 Référence SLAM-DUNK : deux travaux à ne pas confondre

Le terme « SLAM Dunk » renvoie à plusieurs travaux. Ne pas supposer qu'ils désignent le même algorithme ; faire confirmer la référence technique exacte avant intégration.

A. SLAM-DUNK de Tan, Lohmiller et Slotine, lié à « Analytical SLAM without linearization » (2017). Cette approche utilise des mesures synthétiques et un observateur de Kalman linéaire variant dans le temps pour éviter certaines approximations de linéarisation ; la variante SLAM-DUNK exploite l'indépendance conditionnelle des repères pour découpler les covariances et réduire la complexité annoncée à O(n). Elle mérite une étude pour le SLAM non linéaire et le suivi de repères.

Références : <https://dspace.mit.edu/entities/publication/b02aaf97-38dd-4cf8-a148-0efa12ae69aa> ; <https://doi.org/10.1177/0278364917710541>

B. « SLAM Dunk: A recipe for long horizon egocentric SLAM in the wild », travail distinct repéré en 2026. Il étudie notamment la dérive de calibration de caméras et les erreurs d'échelle/alignement du gyroscope au cours de longues séquences égocentriques, via optimisation et ajustement de faisceaux. Sa pertinence dépendra de la disponibilité du code, de la licence, des données, des exigences de calcul et de la possibilité d'une adaptation causale/temps réel.

Références à examiner : <https://www.alphaxiv.org/abs/2611.slam-dunk> ; dépôt mentionné : <https://github.com/jacobvm04/slam-dunk>

Ces deux pistes sont des candidats de recherche, pas des dépendances adoptées. Évaluer aussi la reproductibilité, les benchmarks indépendants, la licence et la maturité.

## 6. Planification spatio-temporelle et adaptation

Le système doit :

1. construire plusieurs routes candidates selon le mode de déplacement ;
2. évaluer distance, durée, dénivelé, pente, sécurité, accessibilité et énergie ;
3. associer des estimations temporelles aux segments ;
4. prendre en compte horaires, météo, trafic et restrictions si ces données sont disponibles ;
5. comparer route prévue et progression mesurée ;
6. détecter déviation, obstacle, fermeture ou perte de localisation ;
7. recalculer une route ou se mettre en attente dans une zone sûre ;
8. expliquer les compromis et l'incertitude.

L'heure d'arrivée doit être une estimation avec intervalle et niveau de confiance, pas une promesse exacte. Les durées sont recalculées selon vitesse réellement observée, terrain, charge, état du robot et événements.

## 7. Intelligence énergétique et recherche de recharge

La gestion de l'énergie est une fonction de premier ordre du planificateur.

Estimer :

- état de charge et état de santé de la batterie ;
- puissance instantanée et consommation par sous-système ;
- consommation de locomotion selon masse, vitesse, pente, sol et mode ;
- coût des capteurs, calculs, communications et actionneurs ;
- température, vieillissement, incertitude et réserve ;
- énergie nécessaire pour destination, retour, détour ou point sûr ;
- disponibilité, compatibilité, puissance et temps de recharge.

Lorsqu'une réserve sûre ne permet plus de poursuivre la mission, Laya doit chercher des points de recharge compatibles et accessibles, puis comparer le coût énergétique pour les atteindre, le temps d'attente et la possibilité de reprendre la mission.

Sources potentielles : station d'accueil dédiée, borne compatible avec l'équipement du robot, batterie interchangeable, infrastructure autorisée, alimentation solaire avec matériel approprié. Ne jamais supposer qu'une prise ou borne publique est compatible ou autorisée.

La planification doit éviter le piège où le robot consomme toute sa réserve en cherchant une recharge. Prévoir une marge calculée selon l'incertitude, la dégradation de batterie, la météo, le terrain et les capacités réelles. En cas d'impossibilité, privilégier un emplacement sûr et une procédure de demande d'aide.

États fonctionnels conceptuels : normal, économie, réserve, critique, urgence. Les transitions ne doivent pas dépendre de pourcentages arbitraires fixes ; elles doivent résulter de l'estimation de l'énergie disponible, des risques et des possibilités réelles.

## 8. Compréhension du territoire et croisement des connaissances

La cartographie doit devenir une source de connaissance exploitable, pas seulement une image :

- relief, altitude, pentes, exposition et passages ;
- hydrologie, cours d'eau, nappes et zones inondables ;
- géologie, sols, stabilité et ressources ;
- végétation, biodiversité, habitats et agriculture ;
- infrastructures, bâtiments, routes, chemins et réseaux ;
- météo, risques naturels et événements ;
- distances, temps d'accès et zones accessibles ;
- ressources et points d'énergie, avec provenance et date de vérification.

Laya doit croiser les données géographiques avec ses connaissances documentaires et scientifiques, en gardant provenance, date, échelle, résolution, incertitude et éventuelles contradictions. Un point cartographique n'est pas une preuve de disponibilité actuelle d'une ressource.

## 9. Organisation des données locales

Créer un répertoire racine sous le périmètre autorisé :

Download/LayaOmni/Cartographie/

Arborescence proposée :

- Cartes/France/
- Cartes/Regions/
- Cartes/Departements/
- Cartes/Zones_personnelles/
- Donnees_OSM/Extraits/
- Donnees_OSM/Metadonnees/
- Relief/
- Imagerie/
- Geocodage/
- Routage/Valhalla/
- Routage/OSRM/
- Styles/
- Cache/
- Index/
- Rapports_Integrite/

Les cartes volumineuses, extraits et caches ne doivent pas être committés dans Git. Conserver manifestes, versions, licences, empreintes et index. Le cache doit être reconstructible et limité par politique explicite.

Dans l'assistant de configuration, prévoir une étape cartographie indépendante des clés API et des bases cognitives :

- sélectionner les régions/zones ;
- afficher volume et espace libre estimés ;
- afficher sources, licences et date ;
- télécharger ou importer les données par action explicite ;
- vérifier intégrité, couverture et compatibilité ;
- signaler les zones disponibles hors ligne ;
- permettre mise à jour manuelle et suppression contrôlée ;
- ne pas bloquer l'application si les cartes facultatives ne sont pas installées.

## 10. Résilience, souveraineté et modes dégradés

- Moteur de routage derrière une interface : Valhalla principal candidat, OSRM alternative, GraphHopper à évaluer.
- Géocodage derrière un adaptateur : Nominatim auto-hébergé et recherche locale.
- Cartes locales disponibles sans serveur distant.
- Aucun service public ne doit être sollicité en boucle ou en violation de sa politique.
- En absence de réseau, conserver localisation, carte et routage uniquement dans les limites des données locales installées.
- En cas d'indisponibilité d'un moteur, choisir un moteur alternatif uniquement si données, profil et contraintes sont compatibles ; sinon annoncer la limitation.
- Chaque résultat doit indiquer source, fraîcheur et qualité des données.

## 11. Sécurité robotique et autorité des contrôleurs

Le cerveau Laya peut comprendre la mission, proposer et planifier. Un contrôleur robotique indépendant conserve l'autorité temps réel sur :

- limites articulaires et cinématiques ;
- stabilité et équilibre ;
- collision et zones interdites ;
- vitesse et efforts maximaux ;
- validation de trajectoire exécutable ;
- arrêt d'urgence et procédures sûres.

Aucune réponse de Valhalla, aucun modèle IA, aucun algorithme SLAM et aucune méthode expérimentale ne doit pouvoir contourner le contrôleur de sécurité. Perte de localisation, incertitude excessive ou capteur critique défaillant doivent provoquer un mode dégradé sûr.

## 12. Architecture logicielle modulaire

Composants conceptuels à séparer :

- GeoDataCatalog : inventaire, licences, versions et disponibilité des jeux de données ;
- OfflineMapStore : cartes locales et caches ;
- MapRenderer : affichage ;
- GeocoderProvider : Nominatim ou index local ;
- RoutingProvider : Valhalla, OSRM, GraphHopper ;
- SensorAbstraction : interface capteurs indépendante du matériel ;
- StateEstimator : fusion, pose, vitesse et incertitude ;
- SlamEngine : localisation/cartographie locale ;
- TerrainAnalyzer : relief, pente, obstacles et franchissabilité ;
- GlobalPlanner : itinéraire multi-étapes ;
- LocalPlanner : trajectoire robotique exécutable ;
- EnergyEstimator : état et consommation ;
- ChargingPlanner : recherche de recharge et itinéraire de secours ;
- SpatioTemporalPlanner : arbitrage temps, distance, énergie, sécurité et mission ;
- SafetyControllerBridge : validation auprès du contrôleur indépendant.

Cette liste est une décomposition initiale à réviser pendant la conception ; elle ne doit pas devenir une taxonomie figée.

## 13. Validation et benchmarks

Avant adoption, comparer les solutions sur des jeux de données documentés et des scénarios reproductibles :

- précision de localisation absolue et relative ;
- dérive à long terme et qualité de fermeture de boucle ;
- robustesse aux pertes GNSS, faible lumière, pluie, occlusion et perturbations magnétiques ;
- erreurs d'altitude et de pente ;
- qualité des itinéraires et temps de calcul ;
- détection de routes impraticables ;
- précision de consommation énergétique et autonomie restante ;
- latence, RAM, CPU, stockage et consommation électrique ;
- reprise après interruption et fonctionnement hors ligne.

Tester sur le téléphone Android actuel uniquement pour les capacités compatibles avec ses capteurs et ressources. Ne pas confondre une démonstration smartphone avec la validation d'un humanoïde. Prévoir plus tard un banc de test PC/serveur et plateforme robotique.

## 14. Étapes de réalisation proposées

1. Inventorier toutes les références HERE, permissions, manifestes, fournisseurs, clés, skills, tests et liens externes.
2. Définir les interfaces géographiques sans supprimer immédiatement HERE.
3. Retirer HERE seulement après tests et validation de remplacement.
4. Introduire MapLibre et le catalogue des cartes locales.
5. Ajouter les adaptateurs de géocodage et routage.
6. Préparer Valhalla et OSRM sur une infrastructure de test contrôlée.
7. Développer localisation multi-capteurs et SLAM selon matériel réellement disponible.
8. Développer analyse de terrain et planification locale.
9. Ajouter estimation énergétique et recherche de recharge.
10. Connecter le planificateur spatio-temporel et le contrôleur indépendant.
11. Ajouter tests, benchmarks, rapports et modes dégradés.

## 15. Décisions, dépendances et limites

Orientations retenues :

- retrait de HERE et de la dépendance à une carte bancaire ;
- MapLibre et OpenStreetMap comme socle privilégié ;
- Valhalla comme moteur principal candidat ;
- OSRM comme alternative ; GraphHopper à évaluer ;
- Nominatim auto-hébergé ou recherche locale ;
- cartes géographiques locales sous Download/LayaOmni/Cartographie ;
- navigation 3D, temporelle et énergétique ;
- fusion multi-capteurs et localisation probabiliste ;
- sécurité robotique indépendante.

À confirmer :

- référence précise de SLAM-DUNK/SLAM Dunk à intégrer ;
- jeux de données, licences et formats ;
- hébergement et matériel disponibles ;
- profils de déplacement réellement nécessaires ;
- matériel capteur futur et interface robotique.

Ce plan n'affirme pas que ces composants sont installés ou fonctionnels. Il n'autorise aucune modification de code, base ou dépôt. La branche de travail reste cognitive-memory-audit-v1 ; main et Studio-tiktok restent hors périmètre.
