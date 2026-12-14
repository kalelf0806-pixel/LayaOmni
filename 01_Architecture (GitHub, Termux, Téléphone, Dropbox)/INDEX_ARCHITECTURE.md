# LayaOmni — Index de l'architecture

Ce fichier est le point d'entrée de la documentation d'architecture. Il oriente vers des documents spécialisés afin d'éviter un document monolithique. Chaque sujet possède un périmètre clair, un emplacement identifiable et un état explicite.

## Règles de lecture

Chaque document doit distinguer :
- **Décision confirmée** : choix validé par l'utilisateur.
- **Principe obligatoire** : contrainte architecturale à respecter.
- **Proposition / hypothèse** : piste à étudier, non adoptée.
- **À développer** : comportement souhaité non encore réalisé.
- **Existant vérifié** : comportement confirmé dans le code, à la date de l'audit.
- **À vérifier** : état du code ou compatibilité non encore contrôlé.

La présence d'une capacité dans un document ne signifie pas qu'elle est déjà implémentée.

Les documents de référence sont maintenus en place. Il n'est pas nécessaire de créer une copie numérotée à chaque évolution ; l'historique Git conserve les modifications.

## Domaines d'architecture

| Domaine | Emplacement / document | Périmètre |
|---|---|---|
| Vision, gouvernance et périmètre | `00_Methode_Gouvernance.../METHODE_DE_TRAVAIL_LAYAOMNI.md` et `app/src/main/assets/laya/prompts/persona.md` | Finalité, règles de travail, identité fonctionnelle et limites du projet |
| Architecture cognitive | `Cahier_des_charges/memoire/LayaOmni_Architecture_Cognitive_v0.2.md` | Cognition, auto-évolution, capacités, perception et continuité |
| Mémoire et connaissances | `Cahier_des_charges/memoire/LayaOmni_Plan_Directeur_Memoire_Cognitive_v0.1.md` | Structures, provenance, relations et conservation des connaissances |
| Navigation et mobilité | `Cahier_des_charges/Navigation/LayaOmni_Charte_Capacite_Navigation_v0.1.md` et `Cahier_des_charges/Navigation/LayaOmni_Plan_Directeur_Navigation_v0.1.md` | Compréhension spatiale, localisation, SLAM, itinéraires et énergie |
| Évolution matérielle et compatibilité | `Materiel_Robotique/Evolution_Materielle_et_Compatibilite.md` | Découverte, étude, compatibilité électrique/mécanique/thermique/logicielle, intégration contrôlée et retour arrière des composants |
| Perception multisensorielle | À documenter dans un document spécialisé | Sens humains, modalités supplémentaires, fusion des capteurs et perception du monde réel |
| Adaptation matérielle et stockage durable | `docs/UNIVERSAL_HARDWARE_AND_DURABLE_STORAGE_ADAPTER_V1.md` | Contrats techniques existants pour profils de capacités et persistance ; périmètre plus restreint que la spécification d'évolution matérielle |
| Sécurité et souveraineté | `docs/SAFETY_CORE_CONTRACT_V1.md` et `app/src/main/assets/laya/prompts/persona.md` | Contrôles indépendants, permissions, protection du vivant et flux cloud descendant |
| Contrats cognitifs et techniques | Dossier `docs/` | Spécifications ciblées ; vérifier leur statut réel avant de les considérer comme intégrées |
| Application Android | [Documentation de l'application](Documentation_Application/INDEX_APPLICATION.md) | Écrans, navigation, commandes, fonctions, configuration, erreurs et interactions |

## Périmètre de l'application Android

L'application Android est un support actuel d'accès et d'expérimentation, pas la limite de l'architecture LayaOmni. Sa documentation doit rester distincte de l'architecture cognitive et de la future plateforme robotique.

Aucun module carrière ni écran « Skills » n'appartient au périmètre de l'application LayaOmni. Les mécanismes techniques génériques de compétences/outils ne sont pas assimilés à un écran Skills.

La perception vidéo et audio désigne notamment l'analyse d'entrées issues du monde réel. Elle ne signifie pas que la génération d'images ou de vidéos devient une fonction native du projet.

## État et maintenance

- Cet index est le point d'entrée documentaire ; les détails restent dans les documents spécialisés.
- Les chemins doivent être corrigés si un document est déplacé.
- Toute affirmation sur l'application doit être étiquetée comme existante vérifiée, à vérifier ou à développer.
- Toute évolution matérielle doit inclure une étude de compatibilité et de sécurité avant intégration physique.
