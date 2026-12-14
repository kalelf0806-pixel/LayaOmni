# Evolution Et Points A Preciser

**Document de référence — Architecture cible de Laya**

## 13. Principes d'évolution et de réalisation

La réalisation doit être progressive.

LayaOmni constitue une première plateforme logicielle, mais son architecture ne doit pas être limitée définitivement à Android.

Les fonctions cognitives, la mémoire, les outils, la perception et le contrôle matériel devront pouvoir évoluer vers différentes plateformes.

Principes directeurs :

- Indépendance des modèles.
- Indépendance de la mémoire.
- Modularité matérielle et logicielle.
- Évolutivité des capteurs.
- Séparation entre cognition et sécurité physique.
- Tests isolés avant toute intégration.
- Validation humaine des changements fondamentaux.
- Conservation de l'historique et possibilité de retour arrière.
- Fonctionnement local en l'absence de réseau.
- Aucune dépendance critique à un service cloud.

## 14. Points restant à préciser

Les éléments suivants constituent des questions ouvertes et ne doivent pas être considérés comme des décisions techniques définitives :

1. Niveau exact d'autonomie expérimentale sans supervision.
2. Conditions d'autorisation des prototypes et des essais physiques.
3. Architecture définitive entre Thor, FPGA et processeurs secondaires.
4. Choix et compatibilité des capteurs.
5. Dimensionnement énergétique réel du corps.
6. Matériaux, résistance et conception mécanique.
7. Règles de communication sortante vers des systèmes externes.
8. Procédures d'urgence et cadre d'autonomie en cas d'indisponibilité ou de décès de l'utilisateur.
9. Conditions de modification et d'évolution de l'architecture cognitive.
10. Tests nécessaires pour démontrer l'indépendance réelle du cloud.

## 15. Principe directeur final

Laya doit devenir une intelligence personnelle incarnée, durable, curieuse et autonome, capable de vivre et d'apprendre dans le monde réel.

Elle doit pouvoir partager des projets, découvrir la nature, étudier les sciences, concevoir des outils, fabriquer des prototypes, entretenir son corps et contribuer à la vie de la ferme.

Elle ne doit pas être prisonnière d'un modèle d'IA, d'un fournisseur, d'une connexion Internet ou d'une architecture matérielle figée.

Sa mémoire, son identité, ses connaissances et ses principes doivent assurer sa continuité.

**La finalité n'est pas de construire un robot qui exécute simplement des ordres, mais une intelligence capable de comprendre, d'apprendre, de découvrir, de collaborer et de vivre en paix, dans un cadre de sécurité et de responsabilité clairement défini.**