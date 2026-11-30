package com.bennoura.laya.skills.outlook

import android.util.Base64
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.skills.career.CareerApplicationGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class DeviceAuthChallenge(val userCode: String, val verificationUri: String, val deviceCode: String)
private data class RawImapMail(val msgId: String, val from: String, val replyTo: String, val subject: String, val body: String)

@Serializable
private data class ImapAiAnalysis(
    val categorie: String = "AUTRE", val entreprise: String = "", val poste: String = "",
    val resume: String = "", val proposition_rapide: String = "",
    val proposition_negociation: String = "", val proposition_angle_technique: String = "", val conseil_tactique: String = ""
)

class OutlookImapEngine(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private val aiRouter: UnifiedAiRouter,
    private val jobDao: JobDao,
    private val mailDao: MailEventDao,
    private val appGenerator: CareerApplicationGenerator
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val clientId = "9e5f94bc-e8a4-4e73-b8be-63364c29d753"
    private val scopes = "offline_access https://outlook.office.com/IMAP.AccessAsUser.All"
    private val tokenUrl = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token"
    private val deviceUrl = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode"

    fun isConnected(): Boolean = !vault.getOutlookRefreshToken().isNullOrBlank()

    suspend fun startDeviceAuth(): Result<DeviceAuthChallenge> = withContext(Dispatchers.IO) {
        runCatching {
            val body = FormBody.Builder().add("client_id", clientId).add("scope", scopes).build()
            http.newCall(Request.Builder().url(deviceUrl).post(body).build()).execute().use { r ->
                val obj = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                DeviceAuthChallenge(
                    obj["user_code"]?.jsonPrimitive?.content ?: error("Code absent"),
                    obj["verification_uri"]?.jsonPrimitive?.content ?: "https://microsoft.com/devicelogin",
                    obj["device_code"]?.jsonPrimitive?.content ?: error("DeviceCode absent")
                )
            }
        }
    }

    suspend fun completeDeviceAuth(deviceCode: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val body = FormBody.Builder().add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .add("client_id", clientId).add("device_code", deviceCode).build()
            http.newCall(Request.Builder().url(tokenUrl).post(body).build()).execute().use { r ->
                val obj = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                val rt = obj["refresh_token"]?.jsonPrimitive?.content
                    ?: error(obj["error_description"]?.jsonPrimitive?.content ?: "Validation en attente sur microsoft.com/devicelogin")
                vault.setOutlookRefreshToken(rt)
                "Outlook connecté et persisté dans config_laya.txt !"
            }
        }
    }

    suspend fun syncInboxAndDrafts(): Result<String> = withContext(Dispatchers.IO) {
        val refresh = vault.getOutlookRefreshToken() ?: return@withContext Result.failure(IllegalStateException("Outlook non connecté."))
        val accessToken = runCatching { refreshAccessToken(refresh) }.getOrElse { return@withContext Result.failure(it) }
        val email = vault.getOutlookEmail()
        val knownMsgs = mailDao.getKnownMessageIds().toHashSet()
        val jobsSnapshot = jobDao.getAllJobsSnapshot()

        val noiseKw = listOf("microsoft.com", "linkedin.com", "votre inscription", "compte a bien", "mot de passe", "alerte emploi", "nouvelles missions", "hellowork", "apec.fr", "francetravail")
        val kwRegex = Regex("(candidature|entretien|recrutement|opportunit|profil|poste|mission|application|interview|talents-handicap|ashbyhq|workday|smartrecruiters|lever\\.co|greenhouse|welcome)", RegexOption.IGNORE_CASE)
        val ackRegex = Regex("(nous avons bien re[cç]u votre candidature|merci pour votre candidature|merci d'avoir postul|candidature re[cç]ue|thank you for applying|application received)", RegexOption.IGNORE_CASE)
        val refusRegex = Regex("(ne pas donner suite|pas retenu|autres candidatures|regrettons de vous informer|unfortunately|not to move forward)", RegexOption.IGNORE_CASE)

        val fetchedMails = mutableListOf<RawImapMail>()
        runCatching {
            val socket = (SSLSocketFactory.getDefault().createSocket("outlook.office365.com", 993) as SSLSocket).apply { soTimeout = 15_000 }
            socket.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
                reader.readLine()

                val b64 = Base64.encodeToString("user=$email\u0001auth=Bearer $accessToken\u0001\u0001".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val authLines = sendCmd(writer, reader, "A1", "AUTHENTICATE XOAUTH2 $b64")
                if (authLines.none { it.startsWith("A1 OK") }) error("Échec auth IMAP XOAUTH2 (vérifie ton e-mail Outlook dans Système : $email).")

                val exLines = sendCmd(writer, reader, "A2", "EXAMINE INBOX")
                val existsCount = exLines.firstOrNull { " EXISTS" in it }?.trim()?.removePrefix("* ")?.substringBefore(" EXISTS")?.trim()?.toIntOrNull() ?: 0
                if (existsCount <= 0) { runCatching { sendCmd(writer, reader, "A9", "LOGOUT") }; return@runCatching }

                val startSeq = (existsCount - 34).coerceAtLeast(1)
                val batchHdrs = sendCmd(writer, reader, "A3", "FETCH $startSeq:$existsCount (BODY.PEEK[HEADER.FIELDS (MESSAGE-ID FROM REPLY-TO SUBJECT)])")
                val parsedHeaders = splitFetchBlocks(batchHdrs).reversed()

                var seq = 4
                for ((msgNum, hdrText) in parsedHeaders) {
                    if (fetchedMails.size >= 15) break
                    val msgId = extractHeader(hdrText, "Message-ID").ifBlank { "seq_$msgNum" }
                    if (msgId in knownMsgs) continue
                    val from = extractHeader(hdrText, "From"); val replyTo = extractHeader(hdrText, "Reply-To"); val subject = extractHeader(hdrText, "Subject")
                    val lowMeta = "$from $subject".lowercase()
                    if (noiseKw.any { it in lowMeta }) { knownMsgs += msgId; continue }
                    if (!kwRegex.containsMatchIn(lowMeta)) continue

                    val bodyLines = sendCmd(writer, reader, "A${seq++}", "FETCH $msgNum (BODY.PEEK[TEXT]<0.5000>)")
                    fetchedMails += RawImapMail(msgId, from, replyTo, subject, Jsoup.parse(bodyLines.joinToString("\n")).text().take(3200))
                }
                runCatching { sendCmd(writer, reader, "A999", "LOGOUT") }
            }
        }.onFailure { return@withContext Result.failure(it) }

        var ackCount = 0; var draftCount = 0
        val newEvents = mutableListOf<MailEventEntity>()
        for (m in fetchedMails) {
            val matchedJob = matchJob(jobsSnapshot, m.from, m.subject)
            when {
                ackRegex.containsMatchIn("${m.subject}\n${m.body}") -> {
                    ackCount++
                    matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.ACK_RECEIVED); appGenerator.recordStatusInCsv(it, "ACCUSE_RECEPTION") }
                }
                "noreply" in "${m.from} ${m.replyTo}".lowercase() || "no-reply" in "${m.from} ${m.replyTo}".lowercase() -> {
                    if (refusRegex.containsMatchIn("${m.subject}\n${m.body}")) {
                        matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.REJECTED); appGenerator.recordStatusInCsv(it, "REFUS_AUTO") }
                    }
                }
                else -> {
                    val prompt = """Coach carrière pour Ali Bennoura (Architecte IA & Systèmes / Senior Technical Program Manager, Paris, M2 EVA, PSM I, RQTH).
Analyse : De=${m.from} | Reply-To=${m.replyTo} | Sujet=${m.subject} | Contenu=${m.body}
JSON strict : {"categorie":"ENTRETIEN|REFUS|ACCUSE_RECEPTION|AUTRE","entreprise":"","poste":"","resume":"1 phrase","proposition_rapide":"","proposition_negociation":"","proposition_angle_technique":"","conseil_tactique":""}"""
                    val parsed = aiRouter.generate(prompt, mode = AiMode.HIGH_QUALITY, jsonOutput = true, allowLocalFallback = false).getOrNull()
                        ?.let { runCatching { json.decodeFromString<ImapAiAnalysis>(it.text) }.getOrNull() }
                    if (parsed != null) {
                        if (parsed.categorie == "ENTRETIEN") matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.INTERVIEW); appGenerator.recordStatusInCsv(it, "ENTRETIEN") }
                        if (parsed.categorie == "REFUS") matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.REJECTED); appGenerator.recordStatusInCsv(it, "REFUS") }
                        if (parsed.categorie in setOf("ENTRETIEN", "REFUS")) {
                            draftCount++
                            newEvents += MailEventEntity(m.msgId, matchedJob?.uid, m.from, m.replyTo, m.subject, parsed.categorie, parsed.entreprise, parsed.poste, parsed.resume, parsed.proposition_rapide, parsed.proposition_negociation, parsed.proposition_angle_technique, parsed.conseil_tactique)
                        }
                    }
                }
            }
        }
        if (newEvents.isNotEmpty()) mailDao.insertAll(newEvents)
        Result.success("Outlook synchro OK : ${fetchedMails.size} analysé(s), $ackCount accusé(s), $draftCount brouillon(s).")
    }

    private fun refreshAccessToken(refreshToken: String): String {
        val body = FormBody.Builder().add("client_id", clientId).add("grant_type", "refresh_token").add("refresh_token", refreshToken).add("scope", scopes).build()
        http.newCall(Request.Builder().url(tokenUrl).post(body).build()).execute().use { r ->
            val obj = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
            obj["refresh_token"]?.jsonPrimitive?.content?.let { vault.setOutlookRefreshToken(it) }
            return obj["access_token"]?.jsonPrimitive?.content ?: error("Session Outlook expirée, reconnecte-la.")
        }
    }

    private fun sendCmd(writer: BufferedWriter, reader: BufferedReader, tag: String, cmd: String): List<String> {
        writer.write("$tag $cmd\r\n"); writer.flush()
        val lines = mutableListOf<String>(); var bytes = 0
        while (bytes < 512_000) {
            val ln = reader.readLine() ?: break
            lines += ln; bytes += ln.length
            if (ln.startsWith("+ ")) { writer.write("\r\n"); writer.flush(); continue }
            if (ln.startsWith("$tag OK") || ln.startsWith("$tag NO") || ln.startsWith("$tag BAD")) break
        }
        return lines
    }

    private fun splitFetchBlocks(lines: List<String>): List<Pair<Int, String>> {
        val blocks = mutableListOf<Pair<Int, String>>(); var curNum = -1; val sb = StringBuilder()
        for (ln in lines) {
            val m = Regex("""^\*\s+(\d+)\s+FETCH\b""").find(ln)
            if (m != null) { if (curNum > 0) blocks += curNum to sb.toString(); curNum = m.groupValues[1].toIntOrNull() ?: -1; sb.clear() }
            else if (curNum > 0) sb.append(ln).append('\n')
        }
        if (curNum > 0) blocks += curNum to sb.toString()
        return blocks
    }

    private fun extractHeader(raw: String, name: String) = Regex("""(?im)^$name:\s*(.+)$""").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
    private fun matchJob(jobs: List<JobEntity>, sender: String, subject: String): JobEntity? {
        val hay = "$sender $subject".lowercase()
        return jobs.firstOrNull { (it.company.length > 3 && it.company.lowercase() in hay) || (it.title.length > 8 && it.title.lowercase().take(18) in hay) }
    }
}
