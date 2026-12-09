package com.bennoura.laya.core.storage

import android.os.Environment
import com.bennoura.laya.core.security.SecretVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class BackupRestoreReport(
    val backupFound: Boolean,
    val medicalDbRestored: Boolean = false,
    val corpusRestored: Boolean = false,
    val csvRestored: Boolean = false,
    val importedKeys: List<String> = emptyList(),
    val importedSettings: List<String> = emptyList()
)

/**
 * Auto-restauration permanente (LECTURE SEULE) depuis
 * `Download/Sauvegarde_pour_Laya/`.
 *
 * RÈGLE ABSOLUE : le dossier source n'est JAMAIS modifié ni effacé.
 * On ne fait que COPIER (quand l'élément manque dans `LayaOmni`) et
 * LIRE (clés → coffre chiffré, sans écraser une clé existante).
 * L'effacement sécurisé ne s'applique qu'aux fichiers déposés
 * temporairement dans `Download/LayaOmni/Keys/` ou
 * `Download/LayaOmni/config_laya.txt` (voir [SecretVault]) — jamais ici.
 *
 * Déclenchée à chaque démarrage (et à chaque reprise avec permission) :
 * l'opération est idempotente — copie uniquement si la destination est
 * absente, import de clés uniquement si le coffre ne les a pas — donc
 * une réinstallation à neuf est immédiatement prête, et un élément
 * supprimé ensuite est restauré au lancement suivant.
 */
class BackupRestore(
    private val storageGuard: StorageGuard,
    private val vault: SecretVault
) {
    companion object {
        const val BACKUP_DIR_NAME = "Sauvegarde_pour_Laya"
        const val MEDICAL_DB_NAME = "medical_fts.db"
        const val CORPUS_NAME = "Corpus_Carriere_Consolide_Ali_Bennoura.txt"
        const val SUIVI_CSV_NAME = "suivi_candidatures.csv"
    }

    /** Dossier source de la sauvegarde, dans Download (lecture seule). */
    fun backupDir(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), BACKUP_DIR_NAME)

    fun isBackupPresent(): Boolean {
        val dir = backupDir()
        return dir.exists() && dir.isDirectory
    }

    suspend fun restoreIfNeeded(): BackupRestoreReport = withContext(Dispatchers.IO) {
        if (!storageGuard.isStorageReady) return@withContext BackupRestoreReport(backupFound = false)
        val src = backupDir()
        if (!src.exists() || !src.isDirectory) return@withContext BackupRestoreReport(backupFound = false)

        var medical = false
        var corpus = false
        var csv = false
        runCatching {
            val srcDb = File(src, MEDICAL_DB_NAME)
            val destDb = File(storageGuard.memoireDir, MEDICAL_DB_NAME)
            if (srcDb.exists() && srcDb.canRead() && !destDb.exists()) {
                srcDb.copyTo(destDb, overwrite = false)
                medical = destDb.exists()
            }
        }
        runCatching {
            val srcCorpus = File(src, CORPUS_NAME)
            val destCorpus = File(storageGuard.emploiDir, CORPUS_NAME)
            if (srcCorpus.exists() && srcCorpus.canRead() && !destCorpus.exists()) {
                srcCorpus.copyTo(destCorpus, overwrite = false)
                corpus = destCorpus.exists()
            }
        }
        runCatching {
            val srcCsv = File(src, SUIVI_CSV_NAME)
            val destCsv = File(storageGuard.emploiDir, SUIVI_CSV_NAME)
            if (srcCsv.exists() && srcCsv.canRead() && !destCsv.exists()) {
                srcCsv.copyTo(destCsv, overwrite = false)
                csv = destCsv.exists()
            }
        }
        val keysReport = runCatching { vault.importFromBackupDir(src) }.getOrNull()
        BackupRestoreReport(
            backupFound = true,
            medicalDbRestored = medical,
            corpusRestored = corpus,
            csvRestored = csv,
            importedKeys = keysReport?.importedKeys.orEmpty(),
            importedSettings = keysReport?.importedSettings.orEmpty()
        )
    }
}
