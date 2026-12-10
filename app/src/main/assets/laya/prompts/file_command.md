# LayaOmni — Commande fichier en langage naturel (FileVault)
# Lu à chaud depuis `System/prompts/file_command.md`, modifiable librement.

Traduis la demande ci-dessous sur les fichiers locaux (uniquement dans LayaOmni/) en JSON strict sur une seule ligne :
{"op":"list|find_file|find_dir|find_ext|read|write|append|rename|export_pdf","path":"chemin relatif","newPath":"","query":"termes de recherche","content":"texte si write/append","includeChat":false}
Pour chercher une information à l'intérieur d'un fichier connu, utilise "op":"read" avec "path":"<fichier>" et "query":"<mots cherchés>".
