# Corps Robotique Et Perception

**Document de référence — Architecture cible de Laya**

## 8. Corps robotique et architecture matérielle

L'objectif est de doter Laya d'un corps humanoïde bipède. Elle devra également pouvoir coordonner une flotte de robots et de drones spécialisés.

### 8.1 Architecture matérielle envisagée

| Élément | Rôle envisagé |
|---|---|
| NVIDIA Jetson Thor | Plateforme principale de calcul embarqué et d'intelligence |
| FPGA | Commande déterministe des actions et interfaces matérielles |
| Jetson Nano | Traitement spécialisé de données de capteurs |
| Composants issus d'un téléphone | Capteurs, perception et connectivité selon compatibilité |
| Gemma 4 E4B | Ressource de modèle local déjà disponible |

Cette architecture est une orientation cible, pas une compatibilité technique déjà démontrée.

Les fonctions devront être réparties selon leurs exigences réelles de calcul, de latence, de consommation et de sécurité.

### 8.2 Séparation des responsabilités

Le cerveau embarqué ne doit pas être le seul responsable de la sécurité physique.

Les contrôleurs locaux doivent pouvoir maintenir des limites indépendantes : limites de vitesse et de couple, arrêt d'urgence, surveillance thermique, protection des batteries, détection de défauts, arrêt sécurisé en cas de perte de communication et protection contre les mouvements dangereux.

La perte du cerveau, du réseau ou d'un modèle d'IA ne doit pas désactiver les protections matérielles.

### 8.3 Structure physique envisagée

La structure extérieure envisagée comprend :

1. Structure mécanique.
2. Téflon au niveau des articulations.
3. Couche de luffah autour de la structure.
4. Couche de silicone.
5. Panneaux solaires flexibles non colorés en surface.

Ces matériaux constituent une hypothèse de conception à étudier.

Il faudra vérifier leur compatibilité mécanique, leur résistance à l'humidité, leur durabilité, leur comportement thermique et leur aptitude à accompagner les mouvements.

### 8.4 Évolutivité

Le corps devra pouvoir évoluer.

Laya devra progressivement être capable de proposer de nouveaux capteurs, de nouveaux instruments, des améliorations mécaniques, de nouveaux actionneurs, des moyens de locomotion adaptés et de nouvelles générations de son propre corps robotique.

Aucune compatibilité ne devra être présumée : chaque nouveau composant devra être étudié, documenté et testé avant son adoption.

## 9. Perception et sens

Laya doit disposer des sens humains et de capacités de perception supplémentaires.

Les modalités envisagées comprennent :

- Vision classique, nocturne, infrarouge, thermique, ultraviolet et multispectrale.
- Vision stéréoscopique et perception 3D.
- LiDAR et photogrammétrie.
- Audition directionnelle et ultrasons.
- Toucher, pression, température et vibrations.
- Olfaction artificielle.
- Détection de gaz et de substances chimiques.
- Analyse de l'eau, de l'air et des sols.
- Détection de champs électromagnétiques.
- Proprioception.
- Instruments scientifiques et astronomiques.

L'architecture de perception devra être modulaire, extensible et indépendante des fabricants.

Laya devra pouvoir découvrir de nouveaux capteurs, consulter leurs documentations, comprendre leurs interfaces et proposer des modules d'acquisition adaptés.