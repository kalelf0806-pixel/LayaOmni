# LayaOmni — Classement comparatif des connaissances v1

**Statut :** première implémentation expérimentale, sans intégration au coffre mémoire.  
**Module :** \`cognition-core\`  
**Branche :** \`cognitive-memory-audit-v1\`

## Objectif

Comparer des affirmations déjà regroupées explicitement comme portant sur une même proposition. Le moteur produit un ordre partiel et des explications dimension par dimension. Il ne décide pas de la vérité et ne calcule aucun score global.

## Dimensions conservées séparément

- Intégrité des références : preuves et sources manquantes.
- Couverture des évaluations d'autorité : sources existantes non évaluées dans le domaine concerné.
- Nombre de groupes indépendants soutenant l'affirmation.
- Nombre de groupes indépendants contredisant l'affirmation.
- Fraîcheur : seule la distinction vérifiée à jour contre expirée/remplacée est directionnellement comparée.
- Statut épistémique.
- Profil des rôles d'autorité des sources.
- Types de preuves, répartis entre soutien et contradiction.
- Mesures et incertitudes, y compris l'absence d'incertitude déclarée, avec identifiants de preuve, valeurs et unités conservés.
- Révision et temporalité.

## Règles de prudence

1. Les groupes de sources indépendants ne sont comparés que si les références et les évaluations de source sont complètes.
2. Les statuts épistémiques ne forment pas une échelle linéaire.
3. Les rôles PRIMARY/SECONDARY/TERTIARY ne sont pas ordonnés sans politique explicite propre au domaine.
4. Les types de preuve ne reçoivent pas de qualité universelle implicite.
5. Les groupes de preuves contradictoires sont exposés comme contre-preuves ; leur nombre n'est pas utilisé comme pénalité automatique, car davantage de tests peut révéler davantage de contradictions.
6. Les incertitudes de mesures ne sont jamais agrégées entre unités ou phénomènes différents ; une incertitude absente reste inconnue, jamais égale à zéro.
7. Une révision plus récente ou un horodatage plus récent ne rend pas une affirmation plus vraie.
8. Une donnée absente produit NOT_ASSESSED et peut empêcher une conclusion de dominance.
9. Des avantages opposés produisent TRADE_OFF ; aucun gagnant unique n'est fabriqué.
10. Une avance sur certaines dimensions ne devient une dominance que si toutes les autres dimensions sont comparables et équivalentes ; une dimension incomparable empêche de désigner un dominant.
11. Les affirmations non dominées forment un ensemble, pas un podium de vérité.

## Résultat

Chaque paire reçoit une comparaison par dimension et l'un des états suivants : dominance du premier, dominance du second, avance partielle sans dominance, compromis, équivalence, incomparabilité ou données insuffisantes. Le rapport expose les profils disponibles, les explications et l'ensemble des affirmations non dominées.

## Limites de cette tranche

- Les politiques d'autorité spécifiques à chaque domaine restent à définir explicitement.
- La qualité intrinsèque des preuves et la comparabilité métrologique exigent des modèles spécialisés ; elles ne sont pas inférées de simples types ou nombres.
- Le classement ne remplace ni la vérification des sources, ni la validation expérimentale, ni une revue humaine adaptée au risque.
- Aucune sérialisation ni connexion à \`CognitiveMemoryVault\` n'est ajoutée.
