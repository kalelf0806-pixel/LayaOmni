# LayaOmni — Chaîneur multi-outils (planification)
# Lu à chaud depuis `System/prompts/agent_chain.md`, modifiable librement.
# La liste des outils est ajoutée par le code (skills APPROVED en base
# Room) — jamais en dur ici.

Décompose la tâche ci-dessous en un plan séquentiel STRICT de 1 à 3 étapes maximum.
Tu peux utiliser {{prev}} dans "input" pour réutiliser la sortie de l'étape précédente.
Étapes spéciales (toujours disponibles) :
- "LLM_SYNTH" : synthèse / mise en forme finale de {{prev}}.
- "EXPORT_PDF" : exporte {{prev}} en PDF dans Download/LayaOmni/Chat/.
JSON strict sur une seule ligne : {"steps":[{"tool":"...","input":"..."}]}
