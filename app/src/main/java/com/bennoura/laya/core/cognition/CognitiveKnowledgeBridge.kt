package com.bennoura.laya.core.cognition

import com.bennoura.laya.cognition.ConversationalPrefilterEngine
import com.bennoura.laya.cognition.IterativeKnowledgeResolver
import com.bennoura.laya.cognition.SqliteLexiconRepository
import com.bennoura.laya.cognition.SqliteReadOnlyDatabase
import com.bennoura.laya.cognition.SqliteRomeRepository
import com.bennoura.laya.core.storage.StorageGuard
import java.io.File

/**
 * Lazy, read-only access to the user-provided Lexique and ROME databases.
 *
 * Missing files or a not-yet-granted storage permission are normal startup
 * states: callers receive null until both databases can be opened safely.
 */
class CognitiveKnowledgeBridge(
    private val storageReady: () -> Boolean,
    private val directory: () -> File,
    private val databaseOpener: (File) -> SqliteReadOnlyDatabase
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
            lastLoadError = "Accès au dossier des connaissances impossible : \${failure.message ?: failure::class.simpleName}."
            return false
        }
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
                lastLoadError = "Initialisation du résolveur de connaissances impossible : \${failure.message ?: failure::class.simpleName}."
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
            lastLoadError = "Base Lexique introuvable : \${file.absolutePath}."
            return
        }
        val database = runCatching { databaseOpener(file) }.getOrElse { failure ->
            lastLoadError = "Ouverture en lecture seule de \${file.absolutePath} impossible : \${failure.message ?: failure::class.simpleName}."
            return
        }
        val repository = runCatching { SqliteLexiconRepository(database) }.getOrElse { failure ->
            runCatching { database.close() }
            lastLoadError = "Lecture de la base Lexique \${file.absolutePath} impossible : \${failure.message ?: failure::class.simpleName}."
            return
        }
        lexiconDatabase = database
        lexicon = repository
    }

    private fun openRome(file: File) {
        if (!file.isFile) {
            lastLoadError = "Base ROME introuvable : \${file.absolutePath}."
            return
        }
        val database = runCatching { databaseOpener(file) }.getOrElse { failure ->
            lastLoadError = "Ouverture en lecture seule de \${file.absolutePath} impossible : \${failure.message ?: failure::class.simpleName}."
            return
        }
        val repository = runCatching { SqliteRomeRepository(database) }.getOrElse { failure ->
            runCatching { database.close() }
            lastLoadError = "Lecture de la base ROME \${file.absolutePath} impossible : \${failure.message ?: failure::class.simpleName}."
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
        lexiconDatabase = null
        romeDatabase = null
        lexicon = null
        rome = null
        prefilter = null
        resolver = null
    }

    companion object {
        const val LEXICON_FILE = "lexicon_fr.db"
        const val ROME_FILE = "annuaire_rom.db"
    }
}
