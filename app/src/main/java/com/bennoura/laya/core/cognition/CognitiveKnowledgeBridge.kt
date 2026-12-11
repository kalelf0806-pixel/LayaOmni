package com.bennoura.laya.core.cognition

import com.bennoura.laya.cognition.ConversationalPrefilterEngine
import com.bennoura.laya.cognition.IterativeKnowledgeResolver
import com.bennoura.laya.cognition.SqliteLexiconRepository
import com.bennoura.laya.cognition.SqliteReadOnlyDatabase
import com.bennoura.laya.cognition.SqliteReadOnlyQueryPort
import com.bennoura.laya.cognition.SqliteRomeRepository
import com.bennoura.laya.core.storage.StorageGuard
import java.io.File

data class CognitionReferenceHit(val typeEntite: String, val titre: String, val contenu: String)

/**
 * Lazy, read-only access to the user-provided Lexique and ROME databases.
 *
 * Missing files or a not-yet-granted storage permission are normal startup
 * states: callers receive null until both databases can be opened safely.
 */
class CognitiveKnowledgeBridge(
    private val storageReady: () -> Boolean,
    private val directory: () -> File,
    private val databaseOpener: (File) -> SqliteReadOnlyDatabase,
    private val referenceDatabaseOpener: (File) -> SqliteReadOnlyQueryPort = { file -> AndroidSqliteReadOnlyQueryPort.openReadOnly(file.absolutePath) }
) : AutoCloseable {

    constructor(storageGuard: StorageGuard) : this(
        storageReady = { storageGuard.isStorageReady },
        directory = { storageGuard.memoireDir },
        databaseOpener = { file ->
            SqliteReadOnlyDatabase(AndroidSqliteReadOnlyQueryPort.openReadOnly(file.absolutePath))
        }
    )

    private var lexiconDatabase: SqliteReadOnlyDatabase? = null
    private var romeDatabase: SqliteReadOnlyDatabase? = null
    private var referenceDatabase: SqliteReadOnlyQueryPort? = null
    private var lexicon: SqliteLexiconRepository? = null
    private var rome: SqliteRomeRepository? = null
    private var prefilter: ConversationalPrefilterEngine? = null
    private var resolver: IterativeKnowledgeResolver? = null
    private var closed = false

    @Volatile
    var lastLoadError: String? = null
        private set

    /** Rechecks absent databases after permission changes or external file copies. */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (closed) {
            lastLoadError = "Le pont de connaissances est fermé."
            return false
        }
        if (!storageReady()) {
            lastLoadError = "Accès au stockage externe indisponible : autorisation MANAGE_EXTERNAL_STORAGE non accordée."
            return false
        }
        val root = runCatching(directory).getOrElse { failure ->
            lastLoadError = "Accès au dossier des connaissances impossible : ${failure.message ?: failure::class.simpleName}."
            return false
        }
        if (referenceDatabase == null) openCognitionReference(File(root, COGNITION_REFERENCE_FILE))
        if (lexicon == null) openLexicon(File(root, LEXICON_FILE))
        if (rome == null) openRome(File(root, ROME_FILE))
        if (lexicon != null && rome != null && prefilter == null) {
            runCatching {
                val lexical = requireNotNull(lexicon)
                val occupational = requireNotNull(rome)
                val loadedPrefilter = ConversationalPrefilterEngine(lexical)
                val loadedResolver = IterativeKnowledgeResolver(lexical, occupational, loadedPrefilter)
                prefilter = loadedPrefilter
                resolver = loadedResolver
            }.onFailure { failure ->
                lastLoadError = "Initialisation du résolveur de connaissances impossible : ${failure.message ?: failure::class.simpleName}."
            }
        }
        if (resolver != null) lastLoadError = null
        else if (lastLoadError == null) {
            lastLoadError = "Les deux bases lexicon_fr.db et annuaire_rom.db sont nécessaires."
        }
        return resolver != null
    }

    @Synchronized
    fun refresh(): Boolean = ensureLoaded()

    /** Search the optional CogMemo FTS5 index independently of Lexique and ROME. */
    @Synchronized
    fun searchCognitionReference(query: String, limit: Int = 5): List<CognitionReferenceHit> {
        if (query.isBlank() || closed || !storageReady()) return emptyList()
        val terms = FTS_TERM.findAll(query.take(MAX_QUERY_LENGTH)).map { it.value }.distinct().take(MAX_QUERY_TERMS).toList()
        if (terms.isEmpty()) return emptyList()
        val root = runCatching(directory).getOrNull() ?: return emptyList()
        if (referenceDatabase == null) openCognitionReference(File(root, COGNITION_REFERENCE_FILE))
        val port = referenceDatabase ?: return emptyList()
        val boundedLimit = limit.coerceIn(1, MAX_REFERENCE_RESULTS)
        val quotedTerms = terms.joinToString(" ") { "\\\"" + it + "\\\"" }
        val andExpression = quotedTerms.replace(" ", " AND ")
        val orExpression = quotedTerms.replace(" ", " OR ")
        fun execute(expression: String): List<CognitionReferenceHit> = port.query(
            "SELECT type_entite, titre, contenu FROM fts_cognition WHERE fts_cognition MATCH ? ORDER BY bm25(fts_cognition) ASC LIMIT ?",
            listOf(expression, boundedLimit)
        ).mapNotNull { row ->
            val title = row.string("titre") ?: return@mapNotNull null
            CognitionReferenceHit(row.string("type_entite").orEmpty(), title, row.string("contenu").orEmpty())
        }
        val strict = runCatching { execute(andExpression) }.getOrDefault(emptyList())
        return if (strict.isNotEmpty() || terms.size == 1) strict else runCatching { execute(orExpression) }.getOrDefault(emptyList())
    }

    private fun openCognitionReference(file: File) {
        if (file.isFile) referenceDatabase = runCatching { referenceDatabaseOpener(file) }.getOrNull()
    }

    @Synchronized
    fun prefilterEngine(): ConversationalPrefilterEngine? {
        ensureLoaded()
        return prefilter
    }

    @Synchronized
    fun knowledgeResolver(): IterativeKnowledgeResolver? {
        ensureLoaded()
        return resolver
    }

    @Synchronized
    fun lexiconRepository(): SqliteLexiconRepository? {
        ensureLoaded()
        return lexicon
    }

    @Synchronized
    fun romeRepository(): SqliteRomeRepository? {
        ensureLoaded()
        return rome
    }

    private fun openLexicon(file: File) {
        if (!file.isFile) {
            lastLoadError = "Base Lexique introuvable : ${file.absolutePath}."
            return
        }
        val database = runCatching { databaseOpener(file) }.getOrElse { failure ->
            lastLoadError = "Ouverture en lecture seule de ${file.absolutePath} impossible : ${failure.message ?: failure::class.simpleName}."
            return
        }
        val repository = runCatching { SqliteLexiconRepository(database) }.getOrElse { failure ->
            runCatching { database.close() }
            lastLoadError = "Lecture de la base Lexique ${file.absolutePath} impossible : ${failure.message ?: failure::class.simpleName}."
            return
        }
        lexiconDatabase = database
        lexicon = repository
    }

    private fun openRome(file: File) {
        if (!file.isFile) {
            lastLoadError = "Base ROME introuvable : ${file.absolutePath}."
            return
        }
        val database = runCatching { databaseOpener(file) }.getOrElse { failure ->
            lastLoadError = "Ouverture en lecture seule de ${file.absolutePath} impossible : ${failure.message ?: failure::class.simpleName}."
            return
        }
        val repository = runCatching { SqliteRomeRepository(database) }.getOrElse { failure ->
            runCatching { database.close() }
            lastLoadError = "Lecture de la base ROME ${file.absolutePath} impossible : ${failure.message ?: failure::class.simpleName}."
            return
        }
        romeDatabase = database
        rome = repository
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { lexiconDatabase?.close() }
        runCatching { romeDatabase?.close() }
        runCatching { referenceDatabase?.close() }
        lexiconDatabase = null
        romeDatabase = null
        referenceDatabase = null
        lexicon = null
        rome = null
        prefilter = null
        resolver = null
    }

    companion object {
        const val COGNITION_REFERENCE_FILE = "cognition_ref.db"
        private const val MAX_QUERY_LENGTH = 512
        private const val MAX_QUERY_TERMS = 12
        private const val MAX_REFERENCE_RESULTS = 50
        private val FTS_TERM = Regex("[\\\\p{L}\\\\p{N}_]+")
        const val LEXICON_FILE = "lexicon_fr.db"
        const val ROME_FILE = "annuaire_rom.db"
    }
}
