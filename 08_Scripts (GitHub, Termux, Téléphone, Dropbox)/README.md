# Scripts LayaOmni — emplacement dédié

Emplacement canonique : `08_Scripts (GitHub, Termux, Téléphone, Dropbox)/`.

Ce dossier accueille uniquement les scripts de travail audités, leur documentation et les utilitaires explicitement validés.

## Script maître actuel

- `sync-layaomni.sh` : bootstrap d'inventaire strictement en lecture seule.
- Il ne synchronise rien, ne modifie aucun fichier, n'effectue aucun transfert Dropbox et ne lance aucune opération Git d'écriture.
- Le tampon Dropbox `/LayaOmni_Tampon_Termux` est exclu de toute synchronisation du projet ; il reste un canal d'échange séparé.

## Règles

- Aucun secret, jeton, base SQLite active ou contenu médical dans GitHub ou dans les rapports.
- Aucun script ne doit supprimer, écraser, déplacer, renommer, committer ou pousser automatiquement.
- Aucun script reçu d'une IA ou d'une source externe n'est exécuté avant lecture intégrale, audit, explication de ses effets et validation explicite.
- Les scripts obsolètes sont documentés comme retirés ; ils ne sont pas réintroduits par simple restauration d'une ancienne archive.
- Toute modification du script maître doit être testée sur des échantillons non sensibles et vérifiée avant diffusion.
