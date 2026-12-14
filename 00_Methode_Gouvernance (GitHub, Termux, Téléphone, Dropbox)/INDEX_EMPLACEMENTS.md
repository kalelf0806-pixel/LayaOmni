# LayaOmni — Index des emplacements

Ce fichier accompagne `METHODE_DE_TRAVAIL_LAYAOMNI.md`. Il indique la structure cible, sans prétendre que tous les fichiers ont déjà été classés.

| Dossier | Rôle | GitHub | Termux | Téléphone | Dropbox |
|---|---|---:|---:|---:|---:|
| `00_Methode_Gouvernance (GitHub, Termux, Téléphone, Dropbox)` | Méthode, règles, décisions et index | oui | oui | oui | oui |
| `01_Architecture (GitHub, Termux, Téléphone, Dropbox)` | Documents d'architecture et contrats de conception | oui | oui | oui | oui |
| `02_Sources_Loterre (GitHub, Termux, Téléphone, Dropbox)` | Ressources terminologiques et données Loterre | selon format/taille | oui | oui | oui |
| `03_Livres_Cognitifs_IA (Téléphone, Termux, Dropbox)` | Sources cognitives et versions préparées pour les IA | non par défaut | travail temporaire | originaux conservés | versions IA autorisées |
| `04_Bases_SQLite (Téléphone, Termux, Dropbox)` | Bases actives et éventuelles sauvegardes contrôlées | jamais | travail temporaire | bases actives | sauvegarde uniquement après décision explicite |
| `05_Bibliotheque_Generale (Téléphone, Termux)` | Bibliothèque originale personnelle | non | inventaire temporaire | oui, source originale | non pour les PDF/EPUB originaux |
| `06_Bibliotheque_Generale_IA (Téléphone, Termux, Dropbox)` | Ressources transformées et destinées aux IA | selon format/taille | oui | oui si nécessaire à Laya | oui |
| `07_Rapports_Audit (GitHub, Termux, Dropbox)` | Inventaires, résultats, rapports et preuves d'audit | synthèses utiles | rapports locaux | rapports nécessaires à Laya | rapports détaillés autorisés |
| `08_Scripts (GitHub, Termux, Téléphone, Dropbox)` | Scripts audités, outils d'inventaire et utilitaires validés | scripts versionnés et audités | scripts de travail | copies locales contrôlées | scripts et README autorisés |

## Règles transversales

- Le dépôt GitHub ne reçoit ni secrets, ni bases actives, ni originaux volumineux.
- Les clés API restent sur le téléphone et ne sont jamais inspectées par le script.
- Les PDF/EPUB originaux de la bibliothèque personnelle restent sur le téléphone.
- Dropbox `/LayaOmni` reçoit les ressources destinées aux IA, pas les originaux PDF personnels.
- Le tampon `/LayaOmni_Tampon_Termux` est indépendant et n'apparaît pas dans cette arborescence.
- Les scripts de travail ont un emplacement dédié : `08_Scripts (GitHub, Termux, Téléphone, Dropbox)`. Le script maître actuel `sync-layaomni.sh` y est conservé en lecture seule.
- Aucun ancien script ne doit être exécuté ou réintroduit sans audit préalable. Les quatre scripts retirés le 14 décembre 2026 sont consignés dans `METHODE_DE_TRAVAIL_LAYAOMNI.md`.
- Une catégorie peut avoir le même dossier dans plusieurs emplacements sans que le contenu soit identique.
- Le classement précis des fichiers, les exceptions et les directions de synchronisation seront complétés après inventaire.
- Les bases SQLite ne sont jamais transférées par défaut ; toute sauvegarde doit être approuvée séparément.
