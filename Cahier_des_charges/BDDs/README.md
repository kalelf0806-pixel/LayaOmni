# Bases de données — emplacement

Les bases de données de LayaOmni (`annuaire_rom.db`, `cognition_ref.db`,
`lexicon_fr.db`, `medical_fts.db`) vivent sur le téléphone de Kal, dans
`Download/Sauvegarde_pour_Laya/Cahier_des_charges/BDDs/`, avec sauvegarde
dans Dropbox au même chemin relatif `Cahier_des_charges/BDDs/`.

Elles ne sont pas dans ce dépôt GitHub : fichiers binaires volumineux
(372 Mo au total, dont `medical_fts.db` à 242 Mo, au-delà de la limite
GitHub de 100 Mo par fichier) et données sensibles pour la base médicale.

Ce fichier garde la même structure de dossiers partout et indique où se
trouvent les vraies bases. Voir `JOURNAL_DE_BORD.md` à la racine du projet.
