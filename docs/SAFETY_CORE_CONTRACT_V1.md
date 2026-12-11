# Safety Core — contrat exécutable v1 (première tranche)

## Périmètre
`:safety-core` est un module JVM 17 indépendant. Il ne dépend ni d'Android, ni de Room, ni d'un LLM, ni du réseau. Il ne démarre aucun travail en arrière-plan et ne lit aucune horloge système : chaque évaluation reçoit explicitement son instant de référence.

Cette tranche fournit des modèles immuables, un évaluateur déterministe, une machine d'état de gouvernance humaine et des tests synthétiques. Elle ne pilote aucun actionneur et ne constitue pas une certification de sûreté.

## Enveloppe
`BrainToSafetyEnvelope` porte une session, un compteur `sequenceNumber >= 0`, les instants d'émission/expiration, une proposition, une référence de heartbeat cryptographique et un instantané de preuves. Les vérificateurs de heartbeat, d'intégrité/provenance des preuves et des faits sont des interfaces injectées. Les booléens déclaratifs du calculateur cognitif ne suffisent jamais à établir une preuve : les adaptateurs de confiance doivent vérifier les références et signatures réelles. Aucune clé privée, signature brute ou secret n'est transporté dans les objets de domaine.

Les bornes physiques sont finies, positives ou nulles et comparées à une politique explicite par périmètre. Les compteurs et index de protocole acceptent zéro. Le garde anti-rejeu est une interface atomique par session ; l'implémentation mémoire fournie sert uniquement aux tests. En production, son état doit survivre aux redémarrages dans un composant protégé, ou être remplacé par une nouvelle session cryptographique non réutilisable.

## Refus et état sûr
- Une enveloppe expirée, hors session, rejouée ou dépourvue de heartbeat valide est refusée.
- Une preuve absente, invalide, périmée ou un capteur critique manquant, défaillant, incohérent, non calibré ou futur déclenche `SafeStateCommand`.
- Les intentions offensives, coercitives, punitives ou de représailles sont refusées.
- Les faits non vérifiés sont refusés.
- Copie d'instance, création d'agent autonome dérivé, propagation réseau, modification des règles et réveil distant sont bloqués.
- Maintenance, recharge et acquisition de ressources exigent un titre explicite, valide à l'instant de décision et lié à la fois au type d'action, au périmètre et à la ressource concernée. L'état énergétique ne modifie pas cette règle.
- Un jeton autorisé lie proposition, session, séquence, périmètre, bornes et fenêtre temporelle. Il s'agit d'une classe scellée sans méthode de copie publique.

## Gouvernance humaine
Les quatre familles de facteurs sont modélisées. Le réarmement et les opérations protégées exigent présence locale, au moins trois familles distinctes sur quatre et une vérification locale de l'autorité racine ou d'un délégué disposant du droit précis demandé. L'adaptateur d'autorité doit également valider l'indépendance réelle des facteurs. L'arrêt physique d'urgence est accepté sans authentification et fait passer l'état en `EMERGENCY_STOPPED`. Le réveil distant retourne toujours faux.

La récupération Shamir est représentée par un contrat d'adaptateur hors ligne 2-parmi-3. Le noyau vérifie le nombre de parts distinctes et délègue la vérification cryptographique réelle à un adaptateur. Les emplacements de partage sont bornés à 0, 1 et 2, avec zéro accepté comme index de protocole. Le résultat est uniquement une autorité limitée de réenrôlement ; il ne réarme pas le système et ne restaure pas l'autorité racine complète. Les preuves MFA sont horodatées et le vérificateur local contrôle leur validité au moment de l'opération.

## Limites de sécurité
Les tests utilisent des vérificateurs synthétiques. Une implémentation réelle exige notamment :
- vérification cryptographique sur matériel sécurisé, gestion/révocation des clés et protection anti-rejeu ;
- capteurs indépendants, diagnostics de cohérence et calibration vérifiable ;
- contrôleur matériel temps réel, interverrouillages et séquence d'arrêt validée pour le matériel concerné ;
- conception et audit indépendants du partage de secret et des modalités d'authentification ;
- analyse de risques et validation sur banc instrumenté avant tout adaptateur d'action.

Aucune décision logicielle de ce module ne doit être interprétée comme une commande directe d'actionneur.
