# Documentation de l'application LayaOmni

## Objectif

Décrire précisément l'application Android : écrans, navigation, gestes, boutons, actions, fonctions, états, messages, erreurs, configuration et interactions.

Ce dossier documente l'application existante et son comportement attendu. Il ne définit pas à lui seul l'architecture cognitive générale de Laya ni l'architecture du futur robot.

## Règles de documentation

Pour chaque élément, préciser autant que possible :

1. Identifiant et nom affiché.
2. Écran et emplacement.
3. Rôle et comportement attendu.
4. Déclencheur : toucher, appui long, balayage, retour système, événement, etc.
5. Entrées, sorties et effets de bord.
6. États possibles : repos, chargement, réussite, erreur, indisponibilité.
7. Permissions et données nécessaires.
8. Comportement hors ligne et comportement en cas de réseau indisponible.
9. Retour visuel, sonore et haptique.
10. Accessibilité et utilisation avec différentes tailles d'écran.
11. Fichier(s) et fonction(s) Kotlin concernés.
12. Tests associés et état de vérification.

Chaque affirmation doit être qualifiée : **existant vérifié**, **partiellement existant**, **à développer**, **à vérifier** ou **retiré du périmètre**. Ne jamais présenter une intention comme une fonction déjà opérationnelle.

## Documents du dossier

- `Ecrans_et_Navigation.md` — inventaire des écrans, onglets, tiroirs, panneaux, navigation et gestes.
- `Boutons_et_Interactions.md` — boutons, menus, commandes, appuis longs et balayages.
- `Fonctions_et_Comportements.md` — fonctions accessibles, règles de comportement et enchaînements.
- `Configuration_et_Cles_API.md` — paramètres, saisie, stockage local, validation et diagnostic des clés API. Ne jamais y inscrire de clé réelle ni de secret.
- `Notifications_Erreurs_Haptique.md` — erreurs, messages, vibrations, animations et récupération.
- `Etats_et_Parcours_Utilisateur.md` — parcours complets, états, transitions et cas limites.

Ces fichiers sont à créer et à renseigner après vérification du code. Leur mention ici ne signifie pas qu'ils existent déjà.

## Exigences déjà signalées à documenter

- Accès à l'historique des anciennes discussions, y compris le geste de balayage si celui-ci est retenu.
- Position et comportement du bouton ou de l'accès à la configuration en bas de l'interface.
- Saisie et gestion des clés API, avec secrets conservés uniquement sur le téléphone.
- En cas de clé API invalide : message explicite, deux retours haptiques distincts et animation de tremblement de l'interface, sous réserve de faisabilité et de validation sur appareil.
- Différencier une clé invalide d'un quota dépassé, d'une erreur réseau, d'un refus d'autorisation ou d'un service indisponible. Ne pas déclencher le même diagnostic pour toutes les erreurs.
- Conserver les fonctions de perception des médias entrants (notamment audio et vidéo) lorsqu'elles servent à comprendre le monde réel ; ne pas confondre cela avec la génération de médias.

## Exclusions

- Aucun module carrière.
- Aucun écran « Skills ».
- Aucune fonction native de génération d'images ou de vidéos dans LayaOmni.
- Les compétences et outils internes éventuellement présents dans le code ne doivent pas être décrits comme un écran « Skills ».

## Méthode de mise à jour

Avant de documenter ou modifier un comportement, inspecter le code réel et ses tests. Citer les chemins et symboles Kotlin exacts lorsque cela est possible. Lorsqu'un comportement souhaité n'existe pas encore, le noter comme exigence à développer, sans prétendre qu'il est implémenté.
