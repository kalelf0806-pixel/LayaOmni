# Contrat de persistance canonique transactionnelle v1

**Périmètre :** `cognition-core` uniquement. Cette tranche ne connecte pas le coffre historique et ne déclenche aucune migration.

## 1. Autorité canonique

- `CognitiveCanonicalStore` est le contrat de stockage indépendant d'Android, Room et SQLite.
- Les valeurs sont conservées sous forme d'enveloppes JSON canoniques produites par `CanonicalCognitiveCodec`.
- Chaque lecture décode l'enveloppe avec le codec correspondant : le SHA-256, le type, la version de schéma, les champs et les invariants du modèle sont donc revérifiés.
- Un codec enregistré associe également le type à l'identifiant du modèle ; un contenu placé sous une mauvaise clé est refusé.
- Les index, embeddings et autres projections ne sont jamais l'autorité canonique et doivent pouvoir être reconstruits.

## 2. Transactions et référence exécutable

`InMemoryTransactionalCognitiveCanonicalStore` est l'implémentation de référence, sans dépendance de plateforme. Une transaction travaille sur une copie privée de l'état. L'état visible n'est remplacé qu'après retour normal du bloc ; toute exception abandonne intégralement la copie. Les transactions imbriquées sont refusées.

Cette implémentation est un banc de validation et un contrat exécutable, pas encore un backend durable de production. Un adaptateur fichier/SQLite/Room devra démontrer la même sémantique, avec commit durable atomique et reprise après interruption, avant toute connexion au coffre historique.

## 3. Révisions append-only

- La première insertion d'un objet qui porte un numéro de révision doit commencer à la révision 1.
- La première révision est unique, numérotée 1 et sans prédécesseur ; elle peut être ajoutée par `appendRevision`.
- Toute révision suivante doit référencer la dernière révision stockée du même sujet et porter exactement le numéro précédent + 1.
- Pour un objet qui porte lui-même un numéro de révision (`CognitiveClaim`, `CognitiveConcept`, `CognitiveCompetency`, `CognitiveObjective`, `CognitiveIntention`), toute révision suivante passe obligatoirement par `replaceWithRevision`. Un appel isolé à `appendRevision` ne peut pas faire diverger l'objet courant et son historique.
- `replaceWithRevision` vérifie que la révision actuelle de l'objet correspond à la dernière révision stockée, que la nouvelle valeur porte exactement le numéro de la révision ajoutée, puis remplace le payload et ajoute la révision dans la même transaction.
- Pour les objets sans propriété de révision, `appendRevision` peut ajouter une entrée d'historique sans remplacement du payload.
- Un identifiant de révision déjà utilisé ne peut pas être réécrit.
- Une révision ne peut pas être créée sans que son objet canonique sujet existe.
- La lecture de l'historique vérifie l'intégrité de chaque révision.

## 4. Effacement et projections

`erase` supprime les payloads du sujet, les identifiants explicitement déclarés comme appartenant à son agrégat et ses révisions. Le propriétaire de l'agrégat doit fournir la fermeture des identifiants associés à effacer ; le store ne devine pas les relations métier.

L'effacement crée des marqueurs de purge/invalidation de projection. Il ne conserve aucune copie du payload. L'audit contient seulement un identifiant d'événement nouvellement généré, l'horodatage et un motif énuméré ; il ne contient ni identifiant du sujet effacé, ni texte libre, ni extrait, ni empreinte du contenu. Le motif énuméré évite qu'un champ libre ne réintroduise accidentellement le contenu supprimé. Les marqueurs de projection restent séparés de l'audit et sont supprimables après purge effective.

## 5. Sauvegarde et restauration

La sauvegarde contient tous les payloads canoniques, l'empreinte SHA-256 de chaque payload, un manifeste global couvrant les enregistrements, les marqueurs de projection et l'audit, ainsi que l'instant de création. La restauration vérifie d'abord la couverture du manifeste, chaque empreinte, chaque enveloppe via le codec enregistré et le manifeste global. Le remplacement de l'état n'intervient qu'après validation complète.

La référence en mémoire permet de tester l'altération et le refus de restauration sans remplacer l'état courant. Un futur backend durable devra en plus tester fichiers temporaires, synchronisation durable, remplacement atomique, sauvegarde hors support et reprise après coupure.

## 6. Confidentialité et gouvernance

Le store exige un CanonicalStoreAccessController non optionnel. Chaque lecture, écriture, effacement, export, restauration et purge de projection demande une autorisation distincte à ce contrôleur. L'adaptateur de plateforme doit y appliquer une identité racine locale authentifiée, des preuves cryptographiques protégées par matériel, le MFA hors ligne et les permissions déléguées/révocables conformes au §9.1.8. Les tests injectent un contrôleur permissif uniquement comme substitut synthétique ; ce contrôleur ne doit jamais être utilisé en production. Aucun appel vocal, distant ou non authentifié ne doit contourner cette couche. L'arrêt d'urgence physique reste libre et indépendant de l'accès au stockage.

L'effacement doit être autorisé par la politique d'accès, mais une fois autorisé, il ne doit pas conserver de copie de contenu dans l'audit. Les sauvegardes contenant des données personnelles doivent être protégées comme le stockage canonique et incluses dans le périmètre des demandes d'effacement selon la politique de rétention.

## 7. Limites explicites

- Le store de référence est en mémoire : il ne prouve pas encore la durabilité après redémarrage ni la résistance à une panne matérielle.
- Les marqueurs de projection doivent être consommés par un adaptateur explicite ; aucun worker ou traitement en arrière-plan n'est créé.
- La fermeture des données appartenant à un agrégat est fournie explicitement par la couche domaine.
- Aucun test logiciel ne certifie à lui seul la conformité réglementaire ni la sûreté globale du système.
