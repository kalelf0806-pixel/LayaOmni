# LayaOmni — Méthode de travail et gouvernance

Statut : **PROPOSITION DE TRAVAIL — première mise en place**
Référence : branche `main` de `kalelf0806-pixel/LayaOmni`
Périmètre : dépôt LayaOmni, Termux, stockage du téléphone et Dropbox.
Hors périmètre : dépôt séparé `Studio-tiktok` et tampon d'échange Dropbox.

## 1. Objet

Ce document fixe la méthode commune de travail, de conservation, de classement et de synchronisation de LayaOmni. Il doit rester un document vivant unique : on le met à jour au lieu de multiplier les versions successives.

Il ne transforme pas les hypothèses d'architecture en décisions définitives. Les choix concernant le cerveau, la mémoire, les formats d'apprentissage et les modèles doivent être confrontés aux sources, aux expériences et aux résultats.

## 2. Les emplacements et leur rôle

| Emplacement | Rôle | Règle |
|---|---|---|
| GitHub `main` | Référence du code et des documents canoniques versionnés | Aucun secret, aucune base active, aucun original volumineux |
| Termux `$HOME/LayaOmni` | Clone de travail, audits, tests et préparation | Ne jamais écraser un travail local non examiné |
| Téléphone | Données locales de Laya, originaux, clés et bases actives | Les originaux et secrets ne sont jamais remplacés par une synchronisation |
| Dropbox `/LayaOmni` | Ressources autorisées, documents et corpus destinés aux IA | Pas de PDF originaux destinés à la bibliothèque personnelle |
| Dropbox `/LayaOmni_Tampon_Termux` | Échange ponctuel entre Termux et ChatGPT | Espace indépendant, jamais inclus dans la synchronisation du projet |

Le tampon reste séparé. Il ne devient ni une source de vérité, ni un miroir du dépôt.

## 3. Arborescence cible

```text
LayaOmni/
  00_Methode_Gouvernance/
  01_Architecture/
  02_Sources_Loterre/
  03_Livres_Cognitifs_IA/
  04_Bases_SQLite/
  05_Bibliotheque_Generale/
  06_Bibliotheque_Generale_IA/
  07_Rapports_Audit/
```

Le tampon Dropbox reste à part : `/LayaOmni_Tampon_Termux/`.

La présence d'un dossier à plusieurs endroits ne signifie jamais que tous ses fichiers doivent être copiés partout. Chaque catégorie possède ses propres autorisations, exclusions, source de vérité et sens de circulation.

Le classement détaillé des fichiers existants sera fait après inventaire. Aucun fichier ne doit être déplacé simplement parce que son extension ou son nom semble correspondre à un dossier.

## 4. Règles de conservation et de sécurité

1. **Aucune suppression automatique.** Un fichier absent d'une source n'est jamais une instruction de suppression ailleurs.
2. **Aucun écrasement silencieux.** Toute divergence est signalée et conservée jusqu'à décision.
3. **Aucun renommage automatique.** Les noms existants sont préservés ; la normalisation se fait après inventaire et validation.
4. **Aucun commit automatique.** Le script ne crée pas de commit et ne modifie pas l'historique Git.
5. **Aucun reset destructif.** Interdiction de `git reset --hard`, `git clean` et équivalents.
6. **Originaux protégés.** Les PDF/EPUB personnels restent intacts sur le téléphone. Dropbox ne reçoit que les versions et ressources explicitement destinées aux IA.
7. **Clés protégées.** Les clés API et secrets restent sur le téléphone, ne sont ni lus, ni affichés, ni copiés, ni synchronisés.
8. **Bases protégées.** Les bases actives restent sur le téléphone. Toute sauvegarde Dropbox éventuelle exige une règle distincte, une vérification d'intégrité et une décision explicite ; aucune base médicale n'est transférée par défaut.
9. **Studio-tiktok isolé.** Aucun script ni opération LayaOmni ne doit toucher ce dépôt.
10. **Aucune tâche autonome implicite.** Pas de synchronisation périodique, nettoyage, téléchargement ou apprentissage hors session activé par défaut.

## 5. Règles de synchronisation

GitHub `main` est la référence pour le code et les documents canoniques versionnés. Cela ne donne pas à GitHub la propriété des originaux, des clés, des bases actives ou des données personnelles locales.

Le futur script maître doit fonctionner à partir d'une politique explicite par catégorie, et non d'une copie récursive générale.

Avant toute écriture, il devra :
- inventorier les emplacements accessibles ;
- comparer chemins, tailles et empreintes lorsque cela est autorisé ;
- distinguer fichier identique, fichier divergent, fichier absent et fichier non comparable ;
- détecter les collisions de destination ;
- produire un plan détaillé et un rapport ;
- demander une validation explicite avant toute opération d'écriture.

Il ne devra jamais déduire qu'une absence signifie une suppression, ni qu'une date plus récente signifie automatiquement une meilleure version.

Les opérations de synchronisation seront ajoutées après validation de l'inventaire et des règles détaillées. La première version du script est volontairement limitée à l'audit en lecture seule.

## 6. Documents canoniques et historique des décisions

Un document canonique vivant est maintenu par sujet. Les versions Git conservent l'historique technique ; le document courant explique l'état actuel.

Chaque décision structurante doit pouvoir indiquer :
- identifiant et sujet ;
- statut ;
- hypothèse ou solution examinée ;
- essais réalisés et résultats ;
- erreurs et limites constatées ;
- motif de validation, remplacement ou abandon ;
- solution actuelle ;
- conditions éventuelles de réexamen.

Statuts normalisés :
- `PROPOSEE`
- `A_ETUDIER`
- `EN_EXPERIMENTATION`
- `VALIDEE`
- `REMPLACEE`
- `ABANDONNEE`
- `BLOQUEE`

Une solution abandonnée reste documentée avec son motif afin d'éviter de la réintroduire par inadvertance.

## 7. Méthode de travail

Pour chaque chantier :

1. Lire les documents et l'état réel des fichiers concernés.
2. Inventorier avant de modifier.
3. Distinguer faits vérifiés, hypothèses, propositions et décisions.
4. Rechercher les doublons et divergences sans rien supprimer.
5. Proposer un plan d'action explicite.
6. Faire valider les opérations qui touchent aux données ou à l'architecture.
7. Effectuer une modification à la fois, dans un périmètre maîtrisé.
8. Tester et vérifier les résultats.
9. Mettre à jour le document canonique et le journal de décisions.
10. Produire un rapport permettant de reprendre le travail sans dépendre de la conversation.

## 8. Débat multi-modèles

Lorsque plusieurs modèles participent à une analyse importante, ils doivent travailler de manière collégiale :
- même question, même contexte et mêmes éléments de départ ;
- première analyse indépendante, sans voir les réponses des autres ;
- confrontation argumentée dans un second temps ;
- possibilité de réviser une position avec justification ;
- conservation des désaccords non résolus ;
- synthèse fondée sur les arguments, les sources et les vérifications, jamais sur le prestige d'une marque.

Aucun fournisseur ou modèle ne doit être arbitre permanent. Les modèles sont des ressources interchangeables ; Laya conserve ses propres données, méthodes, historiques et identité fonctionnelle.

## 9. Feuille de route adoptée comme plan de travail

1. **Méthode et sécurisation** : fixer les règles, inventorier les quatre emplacements, préparer le script maître.
2. **Inventaire des livres** : formats, tailles, pages, images, tableaux, formules, métadonnées et doublons SHA-256 ; aucune suppression.
3. **Extraction** : tester sur échantillons, préserver la provenance vers les originaux, puis traiter le corpus validé.
4. **Conception de la mémoire** : étudier les sources cognitives, confronter les hypothèses existantes, tester schémas, relations, index et provenance.
5. **Intégration** : relire contrats et scripts, déterminer ce qui est conservé, corrigé ou ajouté ; tester chaque changement.
6. **APK et alimentation** : compiler, tester sur téléphone, installer les bases choisies et vérifier fonctionnement hors ligne, relations et provenance.

## 10. État de mise en place

- Arborescence cible : approuvée par l'utilisateur.
- Classement détaillé des fichiers existants : à réaliser après inventaire.
- Ancien script de synchronisation : dangereux, ne pas exécuter.
- Nouveau script : première étape en lecture seule ; les fonctions d'écriture restent désactivées tant que la politique détaillée n'est pas validée.
- Aucun déplacement ou suppression de fichiers n'est autorisé par ce document.
