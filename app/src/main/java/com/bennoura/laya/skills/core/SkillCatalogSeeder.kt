package com.bennoura.laya.skills.core

import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.db.SkillEntity

object SkillCatalogSeeder {
    /**
     * Étape 3 — Connecteurs dynamiques livrés avec l'application.
     * Ils sont approuvés par construction (revus dans le code livré, avec
     * des workflows fixes) : le verrou d'exécution de `SkillRegistry`
     * les laisse passer sans manifeste d'approbation, contrairement aux
     * compétences générées ou déposées par l'utilisateur.
     */
    val BUILTIN_DYNAMIC_IDS: Set<String> = setOf(
        "conn_github_explorer", "conn_rss_reader", "conn_rest_json", "conn_memory_fts"
    )

    private fun s(id: String, name: String, dom: String, desc: String, kw: String, native: Boolean = false, offline: Boolean = false) =
        SkillEntity(id = id, name = name, domain = dom, description = desc, keywords = kw, isNative = native, offlineCapable = offline)

    suspend fun seedIfEmpty(dao: SkillDao) {
        seedIfEmpty(dao, null)
    }

    suspend fun seedIfEmpty(dao: SkillDao, storageGuard: com.bennoura.laya.core.storage.StorageGuard?) {
        seedCatalog(dao)
        // Manifeste APPROVED pour les connecteurs livrés, quand le stockage est prêt.
        if (storageGuard != null) {
            val staging = SkillStagingStore(storageGuard)
            BUILTIN_DYNAMIC_IDS.forEach { id ->
                val entity = dao.getById(id) ?: return@forEach
                if (staging.readProductionManifest(id) == null) {
                    staging.writeLegacyApprovedManifest(
                        id = id, name = entity.name, domain = entity.domain,
                        description = entity.description, kind = SkillKind.CONNECTOR
                    )
                }
            }
        }
    }

    private suspend fun seedCatalog(dao: SkillDao) {
        dao.insertIgnore(listOf(
            s("polyglot_coder", "Codeur Polyglotte & Hardware GitHub", "Développement & Code", "Navigue dans les dépôts GitHub (EduPOSIX, learn-c, Rust, Python...), cherche les composants via Serial Number, teste et prépare la compilation cible.", "coder|c|posix|github|serial|hardware|compiler|script", native = true),
            s("elephant_goldfish", "Google Elephant-Goldfish (EGM)", "Méta-Skills & IA", "Éléphant rédige la spec complète, 3 Goldfish sans mémoire l'auditent à froid sans flatterie avant de durcir et valider.", "elephant|goldfish|egm|spec|audit|architecture", native = true)
            ,
            SkillEntity("conn_github_explorer", "Connecteur GitHub API [MCP_ONLY]", "Connecteurs & MCP", "MODE DÉTECTÉ : MCP_ONLY — Explore dépôts, releases et recherche GitHub sans Termux.", "github|repo|connecteur|mcp", isDynamic = true, workflowJson = """{"mode":"MCP_ONLY","steps":[{"type":"GITHUB_API","target":""},{"type":"LLM_TRANSFORM","promptTemplate":"Synthétise proprement cette réponse JSON GitHub pour '{{input}}' :\n{{prev}}"}]}"""),
            SkillEntity("conn_rss_reader", "Connecteur Flux RSS / Atom [MCP_ONLY]", "Connecteurs & MCP", "MODE DÉTECTÉ : MCP_ONLY — Lit et résume n'importe quel flux RSS/Atom (ex: arXiv cs.AI).", "rss|atom|flux|veille|connecteur", defaultArg = "https://export.arxiv.org/rss/cs.AI", isDynamic = true, workflowJson = """{"mode":"MCP_ONLY","steps":[{"type":"RSS_FEED","target":"https://export.arxiv.org/rss/cs.AI"},{"type":"LLM_TRANSFORM","promptTemplate":"Résume les points clés de ce flux RSS :\n{{prev}}"}]}"""),
            SkillEntity("conn_rest_json", "Connecteur REST API JSON [MCP_ONLY]", "Connecteurs & MCP", "MODE DÉTECTÉ : MCP_ONLY — Appelle une URL JSON publique et structure la réponse.", "api|rest|json|http|connecteur", defaultArg = "https://api.github.com/zen", isDynamic = true, workflowJson = """{"mode":"MCP_ONLY","steps":[{"type":"HTTP_GET","target":"{{input}}"},{"type":"LLM_TRANSFORM","promptTemplate":"Formate et explique cette réponse API :\n{{prev}}"}]}"""),
            SkillEntity("conn_memory_fts", "Connecteur Mémoire Cognitive FTS5 [MCP_ONLY]", "Connecteurs & MCP", "MODE DÉTECTÉ : MCP_ONLY — Interroge Memoire/laya_memory_fts.db par mots-clés FTS5 + BM25.", "memoire|souvenir|fts5|connecteur", isDynamic = true, offlineCapable = true, workflowJson = """{"mode":"MCP_ONLY","steps":[{"type":"SQLITE_READ","target":"memory","promptTemplate":"{{input}}"}]}""")
            ,
            s("math_calc", "Calculateur Scientifique (0-Token)", "Données & Analytics", "Calculs algébriques, trigo, binaire/hexa, stats et conversions d'unités ingénieur (dBm, bar, Mbps) en 0 token.", "calcul|math|convert|sqrt|dbm|hex|stats", native = true, offline = true),
            s("laya_files", "Gestionnaire Fichiers (Sandbox LayaOmni)", "Android & Système", "Liste, cherche, lit, modifie, renomme et exporte en PDF des fichiers strictement dans Download/LayaOmni/.", "fichier|dossier|renommer|chercher|layaomni|pdf", native = true, offline = true),
            s("agent_chain", "Chaîneur Multi-Outils (Max 3 étapes)", "Méta-Skills & IA", "Décompose et enchaîne 2 à 3 outils/connecteurs puis synthétise ou exporte le résultat en PDF.", "chainer|enchainer|multi etapes|workflow|puis exporte", native = true),
            s("zip_extractor", "Dézippeur & Archiveur Natif (0-Token)", "Android & Système", "Décompresse tout .zip partagé/sélectionné dans Unzipped/, compresse des dossiers et injecte les docs dans l'IA.", "zip|dezipper|dézipper|archive|extraire|compresser", native = true, offline = true),
            s("agri_farm", "Moteur Agricole & Saisonnier Dynamique", "Vie Quotidienne", "Calculs astronomiques hors-ligne + fiches culturales apprises via Web/IA et stockées en mémoire éditable.", "agriculture|agri|semer|planter|recolter|récolter|taille|parcelle|saison", native = true, offline = true),
            s("here_navigation", "Navigation Hybride HERE WeGo", "Vie Quotidienne", "Lance HERE WeGo hors-ligne (marche/robot ou voiture) vers GPS, parcelle en mémoire ou adresse.", "navigation|navigue|itineraire|itinéraire|here|gps|route", native = true, offline = true),
            s("tiktok_studio", "Studio TikTok & Documentaire (Enquête + Aoede + Images)", "Rédaction & Contenu", "Enquête journalistique approfondie, script calibré 7800 tokens, audio Aoede et visuels des moments forts.", "tiktok|documentaire|video tiktok|script tiktok", native = true)
        ))
        if (dao.count() >= 200) return
        val catalog = listOf(
            // === 12 SKILLS NATIFS KOTLIN ===
            s("job_radar", "Job Radar Multi-Sources", "Carrière & Emploi", "Scanne HelloWork, Free-Work, Arbeitnow et France Travail avec scoring pondéré.", "job|radar|offre|emploi|recrutement|mission", native = true),
            s("imap_sync", "Synchro Outlook IMAP & Brouillons", "Carrière & Emploi", "Scanne Outlook (OAuth2), classe accusés/refus/entretiens et génère 3 réponses.", "outlook|imap|mail|recruteur|suivi", native = true),
            s("voice_briefing", "Briefing Vocal Emploi", "Carrière & Emploi", "Lit à voix haute ton bilan candidatures et entretiens via TTS Android.", "briefing|vocal|voix|resume audio", native = true, offline = true),
            s("science_research", "Labo Recherche 6 Bases (Isolé)", "Science & Veille", "Traduit, moissonne arXiv/OpenAlex/HAL/Zenodo/S2/CyberLeninka et exporte PDF (isolé du CV).", "arxiv|openalex|hal|zenodo|science", native = true),
            s("medical_fts_lookup", "Encyclopédie Médicale Hors-Ligne", "Santé Documentaire", "Interroge medical_fts.db (maladies ou symptômes) et synthétise localement.", "medecin|symptome|maladie|diagnostic", native = true, offline = true),
            s("web_scrape", "Extracteur Web Propre", "Web & Extraction", "Télécharge une URL et extrait le texte principal sans pub ni HTML.", "scrape|url|page web|article|html", native = true),
            s("ping_diag", "Diagnostic Réseau & Latence", "Cloud, Réseau & Sécu", "Mesure la connectivité TCP et la latence vers un hôte.", "ping|latence|reseau|connectivite|dns", native = true),
            s("weather_now", "Météo Hyperlocale", "Vie Quotidienne", "Affiche la météo en temps réel pour une ville.", "meteo|temps|temperature|pluie|vent", native = true),
            s("storage_cleaner", "Nettoyeur RAM & Disque", "Android & Système", "Décharge Gemma 4 de la RAM et purge caches/fichiers temporaires.", "nettoyer|ram|rom|cache|liberer", native = true, offline = true),
            s("device_health", "État Système Android", "Android & Système", "Affiche RAM disponible, stockage libre et espace utilisé.", "systeme|ram|cpu|android|stockage", native = true, offline = true),
            s("gemini_quota_diag", "Découverte Modèles 0-Token", "Méta-Skills & IA", "Liste modèles Gemini live sans dépenser aucun token + reset Pacifique.", "gemini|quota|reset|modeles|api", native = true),

            // === DÉVELOPPEMENT & ARCHITECTURE (26) ===
            s("code_reviewer", "Code Reviewer / Simplify", "Développement & Code", "Détecte bugs, fuites mémoire, code mort et réduit la complexité.", "code review|relire|simplifier|clean code", offline = true),
            s("tdd_architect", "Test-Driven Development (TDD)", "Développement & Code", "Écrit d'abord les tests unitaires et d'intégration avant le code.", "tdd|test unitaire|junit|pytest", offline = true),
            s("systematic_debug", "Systematic Debugging", "Développement & Code", "Isole la cause racine d'un crash ou bug via hypothèses structurées.", "debug|stacktrace|bug|crash", offline = true),
            s("software_arch", "Software Architecture", "Développement & Code", "Conçoit architectures Clean/SOLID/DDD modulaires et évolutives.", "architecture|clean|solid|ddd", offline = true),
            s("mcp_builder", "MCP Server Builder", "Développement & Code", "Conçoit des serveurs Model Context Protocol sécurisés.", "mcp|model context protocol"),
            s("subagent_split", "Subagent Task Splitter", "Développement & Code", "Découpe un chantier complexe en sous-tâches parallèles.", "decouper|sous-taches|dag"),
            s("git_workflow", "Git & PR Manager", "Développement & Code", "Commits conventionnels, rebase, résolution de conflits et PR.", "git|commit|rebase|merge"),
            s("api_openapi", "API & OpenAPI Designer", "Développement & Code", "Spécifications REST/GraphQL, pagination, codes d'erreur et YAML OpenAPI.", "openapi|swagger|rest|graphql|api"),
            s("legacy_refactor", "Legacy Code Refactoring", "Développement & Code", "Modernise du code ancien avec filets de tests et migration progressive.", "refactor|legacy|dette technique"),
            s("changelog_gen", "Changelog & Release Notes", "Développement & Code", "Génère notes de version propres depuis l'historique des commits.", "changelog|release|version"),
            s("regex_forge", "Regex Builder & Tester", "Développement & Code", "Expressions régulières lisibles, testées et sans ReDoS.", "regex|expression reguliere", offline = true),
            s("sql_optimizer", "SQL & FTS5 Optimizer", "Développement & Code", "Optimise requêtes SQLite/PostgreSQL, index et plans EXPLAIN.", "sql|sqlite|fts5|postgres", offline = true),
            s("bash_posix_linter", "Validateur Shell POSIX", "Développement & Code", "Convertit un script Bash en POSIX portable sans bashismes.", "posix|shell|bash|sh"),
            s("cpp_embedded_audit", "Audit C/C++ Temps Réel", "Développement & Code", "Repère fuites mémoire, UB, pointeurs nus et règles MISRA.", "c++|misra|temps reel|valgrind"),
            s("kotlin_coroutine_audit", "Audit Coroutines & Leaks Android", "Développement & Code", "Vérifie Dispatchers, annulation structurée et fuites de Context.", "kotlin|coroutines|android|leak"),
            s("json_schema_gen", "Schéma JSON / Protobuf", "Développement & Code", "Génère JSON Schema, Kotlin Data Class ou Protobuf depuis un exemple.", "json schema|protobuf|data class"),
            s("cron_helper", "Générateur & Décodeur Cron", "Développement & Code", "Écrit et traduit toute expression Cron en français.", "cron|planification", offline = true),
            s("concurrency_guard", "Détecteur Race Conditions", "Développement & Code", "Identifie deadlocks, verrous mal ordonnés et accès concurrents.", "mutex|deadlock|thread|concurrence"),
            s("complexity_prof", "Analyse Complexité Big-O", "Développement & Code", "Évalue complexité temps/mémoire et propose structures optimales.", "complexite|big o|performance"),
            s("docstring_gen", "Générateur Docstrings & KDoc", "Développement & Code", "Documente fonctions, paramètres, exceptions et invariants.", "docstring|kdoc|javadoc"),
            s("python_typing_opt", "Python Type Hints & Asyncio", "Développement & Code", "Modernise scripts Python avec typing strict, dataclasses et asyncio.", "python|asyncio|pydantic|typing"),
            s("rust_borrow_coach", "Assistant Rust & Ownership", "Développement & Code", "Résout erreurs borrow checker, lifetimes et traits idiomatiques.", "rust|borrow|lifetime|cargo"),
            s("graphql_resolver", "Architecte GraphQL & Dataloader", "Développement & Code", "Conçoit schémas GraphQL et évite le problème N+1.", "graphql|dataloader|schema"),
            s("wasm_edge_helper", "WebAssembly & Edge Compute", "Développement & Code", "Prépare modules Wasm légers pour navigateur ou edge.", "wasm|webassembly|edge"),
            s("migration_db_safe", "Migrations DB Zero-Downtime", "Développement & Code", "Planifie migrations SQL sans verrou bloquant ni perte de données.", "migration|schema sql|alembic|room"),
            s("cli_ux_designer", "Concepteur CLI & Flags", "Développement & Code", "Structure sous-commandes, codes retour et aide --help propres.", "cli|terminal|argparse"),

            // === DESIGN, UI/UX & FRONTEND (16) ===
            s("frontend_design", "Frontend & Compose UI", "Design & UI/UX", "Interfaces Jetpack Compose ou Web modernes et ergonomiques.", "ui|compose|frontend|interface"),
            s("react_best_practices", "React & Next.js Audit", "Design & UI/UX", "Audite SSR, hydratation, re-rendus et performances React.", "react|nextjs|ssr|hydratation"),
            s("web_artifacts", "Web Artifacts Builder", "Design & UI/UX", "Mini-apps HTML/CSS/JS autonomes en un seul fichier.", "html|artifact|prototype"),
            s("theme_factory", "Theme & Design Tokens", "Design & UI/UX", "Palettes Material 3, mode sombre et échelles typographiques.", "theme|material 3|palette|tokens"),
            s("brand_enforcer", "Brand Guidelines Enforcer", "Design & UI/UX", "Vérifie cohérence graphique et ton de marque.", "charte|marque|brand"),
            s("mermaid_diagram", "Mermaid & Architecture Diagrams", "Design & UI/UX", "Transforme un flux ou une architecture en diagramme Mermaid.", "mermaid|diagramme|schema|flowchart", offline = true),
            s("svg_assets", "SVG Vector Creator", "Design & UI/UX", "Génère icônes et illustrations SVG vectorielles légères.", "svg|icone|vecteur"),
            s("motion_ui", "UI Micro-interactions", "Design & UI/UX", "Spécifie transitions fluides et animations Compose/CSS.", "animation|transition|motion"),
            s("wcag_audit", "UX Accessibility Auditor (WCAG)", "Design & UI/UX", "Contrôle contrastes, ARIA, navigation clavier et RGAA/WCAG.", "accessibilite|wcag|rgaa"),
            s("html_slides", "Interactive Slides Builder", "Design & UI/UX", "Crée présentations HTML/Reveal.js dynamiques.", "slides|presentation|deck"),
            s("wireframe_ascii", "Wireframe Mobile / Web", "Design & UI/UX", "Esquisse rapide de maquettes et parcours écrans.", "wireframe|maquette|ux"),
            s("color_contrast", "Calculateur Contraste Couleurs", "Design & UI/UX", "Vérifie ratios AA/AAA entre texte et fond.", "contraste|couleur|hex"),
            s("tailwind_layout", "Architecte Tailwind & CSS Grid", "Design & UI/UX", "Construit mises en page responsives propres sans CSS redondant.", "tailwind|css grid|flexbox"),
            s("user_flow_audit", "Audit Friction Parcours UX", "Design & UI/UX", "Repère étapes superflues et réduit les clics d'un tunnel.", "friction|ux|onboarding|tunnel"),
            s("microcopy_ux", "UX Microcopy & Messages Erreur", "Design & UI/UX", "Rédige labels boutons, tooltips et messages d'erreur clairs.", "microcopy|bouton|message erreur"),
            s("dark_mode_adapt", "Adaptation Mode Sombre", "Design & UI/UX", "Ajuste surfaces, élévations et saturation pour écrans OLED.", "dark mode|oled|mode sombre"),

            // === DONNÉES, ANALYTICS & ML (18) ===
            s("dataviz_spec", "Dashboard & DataViz Spec", "Données & Analytics", "Sélectionne KPI et graphiques pertinents pour tes données.", "dashboard|kpi|graphique|dataviz"),
            s("etl_cleaner", "ETL & Data Cleaning", "Données & Analytics", "Nettoie, dédoublonne et normalise CSV, JSON ou TSV.", "csv|tsv|json|etl|nettoyage"),
            s("product_metrics", "Product & Funnel Analytics", "Données & Analytics", "Analyse rétention, cohortes, entonnoirs et attribution.", "conversion|retention|cohorte|funnel"),
            s("pandas_polars", "Python Data Science (Pandas/Polars)", "Données & Analytics", "Écrit pipelines vectorisés rapides et propres.", "pandas|polars|dataframe"),
            s("ab_test_calc", "A/B Testing Significance", "Données & Analytics", "Calcule p-value, puissance statistique et taille d'échantillon.", "ab test|p-value|statistique"),
            s("mlops_hf", "Hugging Face & Quantization", "Données & Analytics", "Quantization LiteRT/GGUF, évals et choix de modèles.", "hugging face|quantization|litert|gguf"),
            s("root_cause_data", "Anomaly Root Cause Tracer", "Données & Analytics", "Isole la source d'une dérive sur métriques ou séries temporelles.", "anomalie|derive|metrique"),
            s("vector_rag_arch", "Vector & Hybrid RAG Architect", "Données & Analytics", "Chunking, hybridation BM25 + FAISS et reranking.", "rag|faiss|bm25|embedding"),
            s("synthetic_data", "Synthetic Dataset Generator", "Données & Analytics", "Jeux de données anonymisés de test ou fine-tuning.", "donnees synthetiques|dataset"),
            s("symbolic_math", "Math & LaTeX Equation Solver", "Données & Analytics", "Résout, dérive et formate des équations LaTeX.", "equation|latex|integrale|matrice", offline = true),
            s("graph_algo", "Algorithmique Graphes & Chemins", "Données & Analytics", "Dijkstra, DAG, tri topologique et flots.", "graphe|dijkstra|dag"),
            s("time_series", "Prévision Séries Temporelles", "Données & Analytics", "Saisonnalité, ARIMA, Prophet et détection de ruptures.", "serie temporelle|prevision|arima"),
            s("monte_carlo", "Simulateur Monte-Carlo", "Données & Analytics", "Modélise distributions d'incertitude et intervalles de confiance.", "monte carlo|simulation|probabilite"),
            s("unit_conv_eng", "Convertisseur Unités Ingénieur", "Données & Analytics", "SI/Impérial, dBm/W, ppm, Pa/bar, rad/deg.", "convertir|unites|dbm|bar", offline = true),
            s("sql_kpi_gen", "Générateur Requêtes KPI SQL", "Données & Analytics", "Fenêtres glissantes SQL, cohortes et agrégats complexes.", "sql kpi|window function"),
            s("feature_eng", "Feature Engineering ML", "Données & Analytics", "Encodages, interactions, normalisation et prévention fuite de données.", "feature engineering|machine learning"),
            s("vision_loss_coach", "Architecte Modèles Computer Vision", "Données & Analytics", "Choix YOLO/ViT/Segmentation, augmentations et métriques mAP/IoU.", "yolo|segmentation|computer vision|map"),
            s("llm_finetune_lora", "Guide Fine-Tuning LoRA / QLoRA", "Données & Analytics", "Hyperparamètres rang r, learning rate et préparation JSONL.", "lora|qlora|fine tuning|jsonl"),

            // === SCIENCE, VEILLE & PROPRIÉTÉ INTELLECTUELLE (16) ===
            s("deep_research", "Deep Research Synthèse", "Science & Veille", "Synthèse structurée multi-sources avec citations strictes.", "recherche approfondie|etat de l art"),
            s("multilang_expander", "Traducteur Booléen Scientifique", "Science & Veille", "Transforme une idée en requêtes booléennes multilingues.", "traduction scientifique|requete booleenne"),
            s("patent_pct_drafter", "Rédacteur Brevet PCT/OMPI", "Science & Veille", "Structure mémoire descriptif, revendications et abrégé PCT.", "brevet|pct|ompi|revendications"),
            s("iso_spec_writer", "Spécification Norme ISO/IEC", "Science & Veille", "Rédige spécifications normatives structurées ISO/IEC.", "iso|iec|norme|specification"),
            s("asd_ste100_writer", "Rédacteur ASD-STE100", "Science & Veille", "Documentation technique en anglais simplifié ASD-STE100.", "asd-ste100|ste100"),
            s("lit_review", "Revue de Littérature", "Science & Veille", "Compare protocoles, résultats chiffrés et biais entre articles.", "revue litterature|bibliographie"),
            s("fact_checker", "Fact-Checking & Recoupement", "Science & Veille", "Repère affirmations non sourcées et incohérences.", "fact check|verifier|fiabilite"),
            s("competitor_intel", "Veille Concurrentielle", "Science & Veille", "Matrice comparative forces/faiblesses/prix de concurrents.", "concurrence|benchmark"),
            s("legal_tech_watch", "Veille Réglementaire Tech", "Science & Veille", "Résume impacts opérationnels RGPD, AI Act et normes.", "ai act|rgpd|reglementation"),
            s("patent_prior_art", "Recherche d'Antériorité", "Science & Veille", "Formule requêtes d'antériorité brevets/littérature.", "anteriorite|brevets"),
            s("experiment_proto", "Protocole Expérimental", "Science & Veille", "Contrôle témoins, répétabilité et propagation d'incertitudes.", "protocole|metrologie|incertitude"),
            s("arxiv_summarizer", "Décrypteur Articles ArXiv", "Science & Veille", "Extrait hypothèses, équations clés, limites et données.", "papier scientifique|decrypter article"),
            s("video_transcript_sum", "Synthèse Transcription Vidéo", "Science & Veille", "Extrait chapitres, points techniques et actions d'un transcript.", "youtube|transcript|video"),
            s("browser_test_plan", "Plan de Tests E2E Playwright", "Web & Extraction", "Scénarios robustes de navigation et scraping propre.", "playwright|e2e|selenium"),
            s("bibtex_cleaner", "Gestionnaire BibTeX & Citations", "Science & Veille", "Formate et dédoublonne références BibTeX / APA / IEEE.", "bibtex|citation|reference|ieee"),
            s("hypothesis_challenger", "Avocat du Diable Scientifique", "Science & Veille", "Stress-teste une hypothèse pour révéler failles et variables cachées.", "hypothese|biais|critique"),

            // === BUREAUTIQUE & DOCUMENTS (14) ===
            s("xlsx_master", "Excel / Formules & Tableaux", "Bureautique & Docs", "Formules dynamiques, TCD, RECHERCHEX et modèles.", "excel|xlsx|formule|tcd"),
            s("pdf_toolkit_advisor", "PDF Structurer & Extract", "Bureautique & Docs", "Restructure texte brut extrait de PDF en sections claires.", "pdf|restructurer|resumer pdf"),
            s("docx_editor", "Rédacteur & Correcteur DOCX", "Bureautique & Docs", "Notes, rapports et mémos structurés.", "word|docx|rapport"),
            s("pptx_architect", "Architecte PowerPoint", "Bureautique & Docs", "Plan slide par slide, titres d'impact et notes orateur.", "powerpoint|pptx|slides"),
            s("doc_coauthor", "Co-auteur Documentaire", "Bureautique & Docs", "Co-rédaction itérative cadrée et relecture critique.", "co-ecrire|memoire"),
            s("meeting_distiller", "Analyseur de Réunions", "Bureautique & Docs", "Extrait décisions, propriétaires, échéances et blocages.", "reunion|compte rendu|decisions"),
            s("wiki_curator", "Obsidian / Wiki Curator", "Bureautique & Docs", "Organise notes Markdown, [[wikilinks]] et métadonnées YAML.", "wiki|notion|markdown|zettel"),
            s("exec_summary", "Synthèse Exécutive 1-Page", "Bureautique & Docs", "Condense un long dossier en mémo décisionnel d'une page.", "synthese executive|tldr|memo"),
            s("ocr_cleanup", "Nettoyeur OCR & Scans", "Bureautique & Docs", "Répare césures, caractères cassés et mise en page d'un scan.", "ocr|scan|nettoyer"),
            s("mail_merge_tpl", "Générateur Modèles & Publipostage", "Bureautique & Docs", "Crée templates paramétrables pour courriers/devis en série.", "template|publipostage|modele"),
            s("glossary_builder", "Extracteur de Glossaire Métier", "Bureautique & Docs", "Construit un glossaire unifié d'acronymes et définitions.", "glossaire|acronymes|definitions"),
            s("sop_writer", "Rédacteur Procédures (SOP)", "Bureautique & Docs", "Transforme un processus en mode opératoire pas-à-pas vérifiable.", "sop|procedure|mode operatoire"),
            s("table_markdown_conv", "Convertisseur Tableaux MD/CSV/LaTeX", "Bureautique & Docs", "Convertit instantanément tableaux entre Markdown, CSV et LaTeX.", "tableau|markdown|latex|convertir", offline = true),
            s("changelog_doc_diff", "Comparateur Versions Documents", "Bureautique & Docs", "Résume écarts fonctionnels et contractuels entre V1 et V2.", "comparer|diff|versions|ecarts"),

            // === RÉDACTION, CONTENU & VISIBILITÉ (14) ===
            s("content_writer", "Rédacteur Long Format", "Rédaction & Contenu", "Articles approfondis au style naturel sans clichés IA.", "article|blog|redaction"),
            s("aeo_geo_opt", "AEO / GEO Optimizer", "Rédaction & Contenu", "Optimise un texte pour les moteurs de réponse IA.", "aeo|geo|visibilite ia"),
            s("seo_audit", "Audit SEO Technique & Sémantique", "Rédaction & Contenu", "Balises, maillage interne, champ lexical et intention.", "seo|referencement"),
            s("copywriter", "Copywriting Conversion", "Rédaction & Contenu", "Pages et messages directs orientés valeur.", "copywriting|landing|accroche"),
            s("linkedin_ghostwriter", "Ghostwriter LinkedIn", "Rédaction & Contenu", "Transforme un projet technique en post LinkedIn crédible.", "linkedin|post"),
            s("newsletter_gen", "Éditeur Newsletter", "Rédaction & Contenu", "Structure infolettres claires à fort taux d'ouverture.", "newsletter|infolettre"),
            s("transcreator", "Traduction & Transcréation", "Rédaction & Contenu", "Adaptation culturelle et idiomatique FR/EN/ES.", "traduire|traduction|anglais|espagnol"),
            s("scriptwriter", "Script Vidéo & Podcast", "Rédaction & Contenu", "Scripts rythmés avec accroche et transitions.", "script|video|podcast"),
            s("proofreader", "Correcteur Orthographe & Style", "Rédaction & Contenu", "Corrige fautes, lourdeurs et incohérences de ton.", "corriger|orthographe|relecture", offline = true),
            s("internal_comms", "Communication Interne", "Rédaction & Contenu", "Annonces d'équipe, notes de service et FAQ.", "communication interne|note service"),
            s("audio_tts_prep", "Préparateur Texte Voix TTS", "Rédaction & Contenu", "Adapte sigles, nombres et ponctuation pour une lecture vocale fluide.", "tts|lecture vocale"),
            s("pitch_elevator", "Pitch 30s / 2min", "Rédaction & Contenu", "Condense ton profil ou un produit en pitch percutant.", "pitch|presentation courte"),
            s("press_release", "Communiqué de Presse Tech", "Rédaction & Contenu", "Annonce lancement produit/partenariat avec angle journalistique.", "communique presse|media"),
            s("tone_adapter", "Adaptateur de Registre", "Rédaction & Contenu", "Passe d'un texte technique à exécutif CODIR, client ou vulgarisé.", "vulgariser|executif|adapter ton"),

            // === CARRIÈRE, VENTE & RELATION (14) ===
            s("cv_ats_diff", "Comparateur ATS Offre vs CV", "Carrière & Emploi", "Compare mots-clés exacts d'une offre avec ton corpus carrière.", "ats|mots-cles|matching cv"),
            s("recruiter_reply", "Stratège Réponse Recruteur", "Carrière & Emploi", "Rédige 3 réponses : directe, négo TJM/salaire, angle technique.", "recruteur|negociation|tjm|salaire"),
            s("interview_coach", "Simulateur d'Entretien", "Carrière & Emploi", "Questions techniques/management + feedback méthode STAR.", "entretien|simulation|star"),
            s("linkedin_opt", "Optimiseur Profil LinkedIn", "Carrière & Emploi", "Titre, À propos et mots-clés recruteurs alignés sur ton corpus.", "profil linkedin|visibilite recruteur"),
            s("negotiation_prep", "Préparateur Négociation", "Carrière, Vente & CRM", "BATNA, seuils, concessions et réponses aux objections.", "negociation|batna|objections"),
            s("lead_research", "Qualification Prospects B2B", "Carrière, Vente & CRM", "Analyse enjeux, décideurs et angles d'approche B2B.", "prospect|lead|b2b"),
            s("outreach_seq", "Messages d'Approche Ciblés", "Carrière, Vente & CRM", "E-mails et InMails personnalisés sans spam.", "prospection|inmail|approche"),
            s("crm_hygiene", "Synthèse & Hygiène CRM", "Carrière, Vente & CRM", "Résume historiques d'échanges et prochaines actions CRM.", "crm|hubspot|salesforce"),
            s("rfp_responder", "Réponse Appel d'Offres / RFP", "Carrière, Vente & CRM", "Structure réponses techniques et chiffrées à un cahier des charges.", "appel d offres|rfp|cahier des charges"),
            s("support_draft", "Support Client Empathique", "Carrière, Vente & CRM", "Catégorise tickets et rédige réponses claires.", "support|ticket|sav"),
            s("voc_analyzer", "Analyse Retours Utilisateurs", "Carrière, Vente & CRM", "Extrait irritants prioritaires et demandes depuis avis/NPS.", "avis|nps|retours"),
            s("pricing_model", "Stratégie Tarifaire & Marges", "Carrière, Vente & CRM", "Compare grilles tarifaires et impact sur la rentabilité.", "tarif|pricing|marge"),
            s("ecommerce_merch", "Optimiseur Fiches E-commerce", "Carrière, Vente & CRM", "Titres, bénéfices, attributs structurés et cross-sell.", "fiche produit|ecommerce|catalogue"),
            s("churn_retention", "Prévention Attrition & Rétention", "Carrière, Vente & CRM", "Signaux faibles de désabonnement et plans d'action.", "churn|retention|fidelisation"),

            // === EMBARQUÉ, IOT, INDUSTRIE & PILOTAGE PROJET (20) ===
            s("doors_tracer", "Exigences & Traçabilité DOORS", "Embarqué, IoT & Industrie", "Décompose des exigences système testables et traçables.", "doors|exigences|tracabilite"),
            s("asil_safety", "Analyse Sûreté ASIL / ISO 26262", "Embarqué, IoT & Industrie", "Qualifie criticité, détection de fautes et couverture sécurité.", "asil|iso 26262|safety"),
            s("amdec_fmea", "Matrice AMDEC / FMEA", "Embarqué, IoT & Industrie", "Modes de défaillance, gravité, occurrence, détection et actions.", "amdec|fmea|defaillance"),
            s("can_decoder", "Analyse Trames CAN / Bus Terrain", "Embarqué, IoT & Industrie", "Décode signaux DBC, endianness, bitmasks et trames CAN/Modbus.", "can|dbc|modbus|trame"),
            s("lora_rf_budget", "Bilan de Liaison RF / LoRa / BLE", "Embarqué, IoT & Industrie", "Calcule atténuations, budget de liaison et placement balises.", "lora|bluetooth|ble|hertzien|rf"),
            s("cv_defect_spec", "Vision Industrielle & Métrologie", "Embarqué, IoT & Industrie", "Cadre cadence ms, éclairage, caméras ToF/stéréo et faux rejets.", "vision industrielle|lidar|tof|camera"),
            s("matlab_help", "Assistant MATLAB / Simulink", "Embarqué, IoT & Industrie", "Scripts d'analyse de bancs d'essais et traitement du signal.", "matlab|simulink|signal"),
            s("hse_plan", "Plan de Prévention HSE", "Embarqué, IoT & Industrie", "Risques site industriel, EPI et consignes sécurité.", "hse|epi|prevention"),
            s("fpga_vhdl", "Linter VHDL / Verilog / FPGA", "Embarqué, IoT & Industrie", "Vérifie domaines d'horloge, inférence de latches et timing.", "fpga|vhdl|verilog"),
            s("cem_emc_check", "Checklist CEM / EMC Matériel", "Embarqué, IoT & Industrie", "Plans de masse, blindage, ESD et pré-qualification CEM.", "cem|emc|esd|blindage"),
            s("copil_codir", "Préparateur COPIL / CODIR", "Pilotage & Gouvernance", "Météo projet, jalons, risques majeurs et arbitrages CODIR.", "copil|codir|comite"),
            s("gantt_raf", "Planification Gantt & RAF", "Pilotage & Gouvernance", "Charges, chemin critique, reste à faire et jalons.", "gantt|raf|reste a faire"),
            s("jira_stories", "Backlog Jira & User Stories", "Pilotage & Gouvernance", "Epics, User Stories INVEST et critères Gherkin.", "jira|user story|scrum|agile"),
            s("change_amendment", "Avenant & Change Management", "Pilotage & Gouvernance", "Chiffre impacts coûts/délais et rédige avenants contractuels.", "avenant|change management|devis"),
            s("swot_mitigation", "SWOT & Plan de Mitigation", "Pilotage & Gouvernance", "Analyse forces/faiblesses et plans de réduction des risques.", "swot|mitigation|risques"),
            s("raci_matrix", "Matrice RACI & Gouvernance", "Pilotage & Gouvernance", "Clarifie rôles MOA, MOE, Validation et Fournisseurs.", "raci|moa|moe|gouvernance"),
            s("post_mortem", "Post-Mortem Sans Blâme", "Pilotage & Gouvernance", "Chronologie incident, 5 Pourquoi et plan d'action.", "post-mortem|5 pourquoi"),
            s("vendor_sla", "Négociation Fournisseurs & SLA", "Pilotage & Gouvernance", "Définit pénalités, SLA, réversibilité et critères de recette.", "fournisseur|sla|recette"),
            s("okr_kpi", "Définition OKR & KPI", "Pilotage & Gouvernance", "Aligne objectifs mesurables et indicateurs avancés.", "okr|kpi|indicateurs"),
            s("v_cycle_test", "Plan V&V / Cahier de Recette", "Pilotage & Gouvernance", "Matrice de couverture tests unitaires, intégration et FAT/SAT.", "recette|fat|sat|v&v|validation"),

            // === CLOUD, DEVOPS & CYBERSÉCURITÉ (16) ===
            s("terraform_iac", "Terraform & Cloud Architect", "Cloud, Réseau & Sécu", "Modules Terraform propres AWS/GCP/Cloudflare.", "terraform|iac|gcp|aws"),
            s("docker_k8s", "Docker & Kubernetes Audit", "Cloud, Réseau & Sécu", "Dockerfiles multi-stage non-root et manifestes K8s.", "docker|kubernetes|helm"),
            s("cicd_builder", "CI/CD GitHub / GitLab", "Cloud, Réseau & Sécu", "Workflows build, test, lint et signature d'artefacts.", "ci/cd|github actions|gitlab ci"),
            s("cloud_iam_sec", "Audit Permissions Cloud IAM", "Cloud, Réseau & Sécu", "Principe du moindre privilège sur GCP/AWS IAM.", "iam|gcp|permissions cloud"),
            s("sast_audit", "Audit Sécurité Code (SAST)", "Cloud, Réseau & Sécu", "Détecte injections, XSS, secrets et failles OWASP.", "owasp|sast|vulnerabilite"),
            s("incident_resp", "Réponse à Incident Prod", "Cloud, Réseau & Sécu", "Triage d'urgence, confinement et remise en service.", "incident prod|urgence serveur"),
            s("log_correlator", "Analyseur & Corrélateur de Logs", "Cloud, Réseau & Sécu", "Repère erreurs récurrentes et pics de latence dans des logs.", "logs|erreurs|latence|stack"),
            s("finops_opt", "FinOps & Coûts Cloud", "Cloud, Réseau & Sécu", "Réduction des coûts GPU, stockage et API.", "finops|couts cloud"),
            s("prompt_guardrails", "Testeur Prompt Injection", "Cloud, Réseau & Sécu", "Audite la résistance d'un agent IA aux injections.", "prompt injection|jailbreak|guardrails"),
            s("backup_dr", "Stratégie Sauvegarde & PRA/PCA", "Cloud, Réseau & Sécu", "RPO/RTO, réplication et tests de restauration.", "sauvegarde|backup|pra|pca"),
            s("crypto_lwe", "Cryptographie & Post-Quantique", "Cloud, Réseau & Sécu", "AES-GCM, TLS, JWT, Kyber/Dilithium et bonnes pratiques clés.", "cryptographie|aes|jwt|tls|kyber"),
            s("http_headers_audit", "Analyseur En-têtes HTTP & TLS", "Cloud, Réseau & Sécu", "Diagnostique CORS, CSP, HSTS et redirections.", "cors|csp|hsts|headers"),
            s("linux_admin", "Admin Linux & Systemd", "Cloud, Réseau & Sécu", "Commandes systemd, ssh, permissions et dépannage.", "linux|systemd|ssh|chmod"),
            s("webhook_tester", "Concepteur & Debug Webhooks", "Cloud, Réseau & Sécu", "Signatures HMAC, retries idempotents et payloads.", "webhook|hmac|idempotence"),
            s("wireguard_vpn", "Configurateur VPN WireGuard", "Cloud, Réseau & Sécu", "Génère paires de clés, AllowedIPs et règles NAT propres.", "wireguard|vpn|tunnel"),
            s("threat_model_stride", "Modélisation Menaces STRIDE", "Cloud, Réseau & Sécu", "Analyse surface d'attaque et contre-mesures d'architecture.", "stride|threat model|securite"),

            // === FINANCE, JURIDIQUE & RH (14) ===
            s("contract_redliner", "Analyseur Contrats & NDA", "Finance, Juridique & RH", "Signale clauses risquées (PI, responsabilité, rupture) et reformule.", "contrat|nda|clause|juridique"),
            s("invoice_auditor", "Vérificateur Factures & TVA", "Finance, Juridique & RH", "Contrôle mentions obligatoires, TVA, totaux et écarts.", "facture|tva|comptabilite"),
            s("financial_model", "Prévisionnel & Cashflow", "Finance, Juridique & RH", "Budget prévisionnel, point mort et scénarios de sensibilité.", "previsionnel|tresorerie|roi"),
            s("rgpd_checker", "Vérificateur Conformité RGPD", "Finance, Juridique & RH", "Finalités, durée de rétention, sous-traitants et droits.", "rgpd|gdpr|confidentialite"),
            s("freelance_tjm", "Simulateur TJM / Port / SASU", "Finance, Juridique & RH", "Estime net après charges entre CDI, portage, micro et SASU.", "tjm|portage|sasu|net"),
            s("micro_urssaf", "Calculateur Micro-Entreprise FR", "Finance, Juridique & RH", "Cotisations URSSAF, versement libératoire et seuils TVA.", "micro-entreprise|urssaf"),
            s("portfolio_risk", "Analyse Risque Portefeuille", "Finance, Juridique & RH", "Diversification, volatilité, corrélations et allocation.", "portefeuille|patrimoine|etf"),
            s("grant_cir_cii", "Montage Dossiers CIR / CII / BPI", "Finance, Juridique & RH", "Structure verrous techniques et état de l'art pour aides R&D.", "cir|cii|bpi|subvention"),
            s("admin_france", "Courriers Administratifs France", "Finance, Juridique & RH", "Lettres formelles (litige, préfecture, banque, bail, RQTH).", "courrier|mise en demeure|rqth"),
            s("candidate_screen", "Grille Évaluation Candidat", "Finance, Juridique & RH", "Critères objectifs d'entretien technique et grille de notation.", "recrutement|grille entretien"),
            s("onboarding_plan", "Plan d'Onboarding 30/60/90j", "Finance, Juridique & RH", "Parcours d'intégration structuré pour nouvel arrivant.", "onboarding|integration"),
            s("crisis_playbook", "Plan de Gestion de Crise", "Finance, Juridique & RH", "Matrice d'escalade et continuité d'activité.", "gestion de crise|continuite"),
            s("job_desc_crafter", "Rédacteur Fiche de Poste", "Finance, Juridique & RH", "Fiches de poste inclusives et réalistes alignées marché.", "fiche de poste|job description"),
            s("compound_tax_sim", "Simulateur Intérêts Composés & PEA", "Finance, Juridique & RH", "Projection épargne long terme nette d'inflation et fiscalité.", "interets composes|pea|epargne"),

            // === MÉTA-SKILLS, PRODUCTIVITÉ, SANTÉ DOC, APPRENTISSAGE & VIE (24) ===
            s("prompt_engineer", "Prompt Engineer & Few-Shot", "Méta-Skills & IA", "Optimise prompts système, contraintes strictes et formats JSON.", "prompt|system prompt|few-shot"),
            s("ai_evals", "Créateur d'Evals IA", "Méta-Skills & IA", "Jeux de tests et métriques pour mesurer fiabilité d'un agent.", "evals|benchmark ia"),
            s("context_compress", "Compresseur de Contexte", "Méta-Skills & IA", "Résume un historique dense en faits structurés sans perte.", "compresser contexte|memoire"),
            s("agent_workflow_n8n", "Architecte Automatisation n8n/Make", "Méta-Skills & IA", "Traduit un besoin métier en graphe d'automatisation fiable.", "n8n|make|zapier|automatisation"),
            s("decision_matrix", "Matrice de Décision Pondérée", "Productivité & Coaching", "Compare plusieurs choix selon critères pondérés et réversibilité.", "decision|comparer|matrice"),
            s("inbox_triage", "Triage & Réponses E-mails", "Productivité & Coaching", "Résume longs fils de mails et propose des réponses concises.", "email|triage|reponse mail"),
            s("time_blocker", "Planificateur Time-Blocking", "Productivité & Coaching", "Organise ta journée avec blocs de concentration réalistes.", "planning|time blocking|priorites"),
            s("pareto_focus", "Tri 80/20 Pareto & Priorités", "Productivité & Coaching", "Isole les 20% d'actions générant 80% d'impact immédiat.", "pareto|prioriser|80/20"),
            s("socratic_tutor", "Tuteur Technique Socratique", "Apprentissage & Pédagogie", "Enseigne un sujet difficile par questions guidées et analogies.", "apprendre|tuteur|expliquer", offline = true),
            s("exam_quiz", "Générateur de Quiz & Flashcards", "Apprentissage & Pédagogie", "Crée QCM progressifs et flashcards de mémorisation active.", "quiz|qcm|flashcards|revision", offline = true),
            s("language_partner", "Partenaire Langues (EN/ES)", "Apprentissage & Pédagogie", "Pratique conversationnelle et correction douce de niveau C1.", "anglais|espagnol|conversation"),
            s("code_kata", "Entraînement Algo & Coding", "Apprentissage & Pédagogie", "Propose exercices algorithmiques progressifs avec indices.", "algorithme|kata|leetcode"),
            s("feynman_explainer", "Explication Technique Feynman", "Apprentissage & Pédagogie", "Vérifie ta compréhension en reformulant simplement sans jargon.", "feynman|vulgariser|concept"),
            s("first_aid_doc", "Rappels Premiers Secours (Doc)", "Santé Documentaire", "Rappels documentaires standards (en cas d'urgence : 15 ou 112).", "secours|premiers gestes", offline = true),
            s("nutrition_macros", "Calculateur Nutrition & Macros", "Santé Documentaire", "Estime apports caloriques, protéines, glucides et lipides.", "nutrition|calories|proteines|macros", offline = true),
            s("sleep_hygiene", "Optimiseur Sommeil & Rythme", "Santé Documentaire", "Recommandations factuelles de récupération et lumière.", "sommeil|recuperation|fatigue"),
            s("lab_units", "Explicateur Termes Analyses Labo", "Santé Documentaire", "Explique significations générales et unités (hors avis médical).", "prise de sang|analyse|unite"),
            s("rqth_rights_fr", "Guide Droits & Aides RQTH FR", "Santé Documentaire", "Rappelle démarches MDPH, Agefiph, aménagements et OETH.", "rqth|mdph|agefiph|amenagement"),
            s("cooking_fridge", "Chef Anti-Gaspi Frigo", "Vie Quotidienne", "Idées de plats rapides avec ce que tu as sous la main.", "recette|cuisine|frigo|repas", offline = true),
            s("travel_planner", "Itinéraire & Budget Voyage", "Vie Quotidienne", "Programme jour par jour optimisé avec transports et coûts.", "voyage|itineraire|vacances"),
            s("consumer_dispute", "Médiation & Litige Conso", "Vie Quotidienne", "Appuie réclamations sur garanties légales (conformité, vices).", "litige|garantie|remboursement|sav"),
            s("lease_checker", "Vérificateur Bail Location FR", "Vie Quotidienne", "Repère clauses abusives fréquentes dans un bail d'habitation.", "bail|loyer|etat des lieux"),
            s("subscription_audit", "Traqueur Abonnements Inutiles", "Vie Quotidienne", "Analyse dépenses récurrentes pour repérer économies rapides.", "abonnement|economies|depenses"),
            s("home_checklist", "Checklist Entretien & Déménagement", "Vie Quotidienne", "Listes complètes administratives et techniques.", "demenagement|checklist|maison")
        )
        dao.insertIgnore(catalog)
    }
}
