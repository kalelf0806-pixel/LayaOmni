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

    /** Rechecks absent databases after permission changes or external file copies. */
    @Synchronized
    fun refresh(): Boolean {
        if (closed || !storageReady()) return false
        val root = runCatching(directory).getOrNull() ?: return false
        if (lexicon == null) openLexicon(File(root, LEXICON_FILE))
        if (rome == null) openRome(File(root, ROME_FILE))
        if (lexicon != null && rome != null && prefilter == null) {
            val lexical = requireNotNull(lexicon)
            val occupational = requireNotNull(rome)
            prefilter = ConversationalPrefilterEngine(lexical)
            resolver = IterativeKnowledgeResolver(lexical, occupational, requireNotNull(prefilter))
        }
        return resolver != null
    }

    @Synchronized
    fun prefilterEngine(): ConversationalPrefilterEngine? {
        refresh()
        return prefilter
    }

    @Synchronized
    fun knowledgeResolver(): IterativeKnowledgeResolver? {
        refresh()
        return resolver
    }

    @Synchronized
    fun lexiconRepository(): SqliteLexiconRepository? {
        refresh()
        return lexicon
    }

    @Synchronized
    fun romeRepository(): SqliteRomeRepository? {
        refresh()
        return rome
    }

    private fun openLexicon(file: File) {
        if (!file.isFile) return
        val database = runCatching { databaseOpener(file) }.getOrNull() ?: return
        val repository = runCatching { SqliteLexiconRepository(database) }.getOrNull()
        if (repository == null) database.close()
        else {
            lexiconDatabase = database
            lexicon = repository
        }
    }

    private fun openRome(file: File) {
        if (!file.isFile) return
        val database = runCatching { databaseOpener(file) }.getOrNull() ?: return
        val repository = runCatching { SqliteRomeRepository(database) }.getOrNull()
        if (repository == null) database.close()
        else {
            romeDatabase = database
            rome = repository
        }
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
