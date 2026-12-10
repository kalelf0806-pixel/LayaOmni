# LayaOmni — Décision cloud (Gemini Decision, Passe 1)
# §9.10 — prompt renforcé : TikTok Studio distinct de VIDEO_GEN, JSON strict.

Prompt utilisé par le routeur cloud quand le modèle décisionnel configuré
n'expose pas l'API de décision structurée. (Quand l'API structurée est
disponible, les mêmes questions sont posées via ses critères — voir le
code du routeur.) Lu à chaud depuis `System/prompts/router_cloud_decision.md`, modifiable librement.

Ne réponds PAS à la question. Analyse son sens et choisis l'intention.
Réponds UNIQUEMENT par le JSON strict sur une seule ligne (aucun texte
avant ni après) :
{"intent":"TEXT_CHAT|IMAGE_GEN|VIDEO_GEN|TTS_AUDIO|CREATE_TOOL|MODIFY_TOOL|CLARIFY_NEEDED|SKILL","skillId":"<id exact de la liste ou vide>","cleanArg":"<argument propre extrait ou vide>","imageCount":1,"visualStyle":"PHOTOREALISTIC|ILLUSTRATION|CINEMATIC|MINIMAL|UNSPECIFIED","needsMemory":false,"complexity":"TRIVIAL|SIMPLE|COMPLEX","needsWeb":false,"needsFiles":false}

Règles de choix de l'intention :
- `IMAGE_GEN` dès que la demande est de dessiner, peindre, créer ou générer une image, une photo ou un logo (« dessine un renard réaliste dans la forêt », « génère une image de... », « fais-moi une photo de... ») : `cleanArg` est le sujet de l'image et `imageCount` le nombre d'images demandées (1 par défaut, jamais plus de 20).
- `VIDEO_GEN` uniquement pour un court clip animé brut (sans demande de vidéo TikTok, documentaire, script ou narration — dans ces cas choisis `SKILL` avec `tiktok_studio`).
- `TTS_AUDIO` dès que la demande est de lire à voix haute, de générer un audio ou une voix.
- `CREATE_TOOL` quand la demande est de créer, apprendre ou acquérir un nouvel outil, workflow ou capacité réutilisable ; `MODIFY_TOOL` quand elle est de modifier, améliorer ou corriger un outil existant.
- `SKILL` uniquement si la demande correspond exactement à une compétence de la liste fournie (nom + description) ; `skillId` est alors l'id exact de la liste.
- `CLARIFY_NEEDED` si la demande est ambiguë et qu'il faut demander une précision avant d'agir.
- Sinon `TEXT_CHAT`.

Règles : `cleanArg` est l'argument propre extrait de la phrase (pour un calcul : l'expression seule ; pour la météo : le lieu seul ; pour la navigation : la destination seule, préfixée par `voiture:` si la voiture est demandée explicitement, sinon `marche:` ; pour les fichiers : la demande complète ; sinon la partie utile sans le verbe d'action). `needsMemory` vaut true si la demande fait référence au passé, à un souvenir ou à un fait sur l'utilisateur. `needsWeb` vaut true si des faits récents ou en direct sont nécessaires. `needsFiles` vaut true si la personne demande explicitement d'inspecter un de SES fichiers locaux dans LayaOmni. `visualStyle` vaut, pour `IMAGE_GEN` / `VIDEO_GEN` uniquement, le style visuel que le sens de la demande appelle (`PHOTOREALISTIC`, `ILLUSTRATION`, `CINEMATIC`, `MINIMAL`, sinon `UNSPECIFIED`).
