package com.bennoura.laya.skills.outlook

import android.util.Base64
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.security.SecretVault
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
    private val mailDao: MailEventDao
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val clientId = "9e5f94bc-e8a4-4e73-b8be-63364c29d753"
    private val scopes = "offline_access https://outlook.office.com/IMAP.AccessAsUser.All"
    private val tokenUrl = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token"
    private val deviceUrl = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode"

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
                    ?: error(obj["error_description"]?.jsonPrimitive?.content ?: "Validation en attente")
                vault.setOutlookRefreshToken(rt)
                "Outlook connecté !"
            }
        }
    }

    suspend fun syncInboxAndDrafts(): Result<String> = withContext(Dispatchers.IO) {
        val refresh = vault.getOutlookRefreshToken()
            ?: return@withContext Result.failure(IllegalStateException("Outlook non connecté (clique sur 'Connecter Outlook' dans Emploi)."))
        val accessToken = runCatching { refreshAccessToken(refresh) }.getOrElse { return@withContext Result.failure(it) }
        val email = vault.getOutlookEmail()
        val knownMsgs = mailDao.getKnownMessageIds().toHashSet()
        val jobsSnapshot = jobDao.getAllJobsSnapshot()

        val noiseKw = listOf("microsoft.com", "linkedin.com", "votre inscription", "compte a bien", "mot de passe", "alerte emploi", "nouvelles missions", "hellowork", "apec.fr", "francetravail")
        val kwRegex = Regex("(candidature|entretien|recrutement|opportunit|profil|poste|mission|application|interview|talents-handicap|ashbyhq|workday|smartrecruiters|lever\\.co|greenhouse|welcome)", RegexOption.IGNORE_CASE)
        val ackRegex = Regex("(nous avons bien re[cç]u votre candidature|merci pour votre candidature|merci d'avoir postul|candidature re[cç]ue|thank you for applying|application received)", RegexOption.IGNORE_CASE)
        val refusRegex = Regex("(ne pas donner suite|pas retenu|autres candidatures|regrettons de vous informer|unfortunately|not to move forward)", RegexOption.IGNORE_CASE)

        var ackCount = 0; var draftCount = 0
        val newEvents = mutableListOf<MailEventEntity>()

        runCatching {
            val socket = (SSLSocketFactory.getDefault().createSocket("outlook.office365.com", 993) as SSLSocket).apply { soTimeout = 20_000 }
            socket.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
                reader.readLine()
                val b64 = Base64.encodeToString("user=$email\u0001auth=Bearer $accessToken\u0001\u0001".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                sendCmd(writer, reader, "A1", "AUTHENTICATE XOAUTH2 $b64")
                sendCmd(writer, reader, "A2", "EXAMINE INBOX")
                val ids = sendCmd(writer, reader, "A3", "SEARCH ALL").firstOrNull { it.startsWith("* SEARCH") }
                    ?.removePrefix("* SEARCH")?.trim()?.split(Regex("\\s+"))
                    ?.filter { it.all(Char::isDigit) && it.isNotEmpty() }?.takeLast(45)?.reversed().orEmpty()

                var seq = 4
                for (num in ids) {
                    val hdrRaw = sendCmd(writer, reader, "A${seq++}", "FETCH $num (BODY.PEEK[HEADER.FIELDS (MESSAGE-ID FROM REPLY-TO SUBJECT)])").joinToString("\n")
                    val msgId = extractHeader(hdrRaw, "Message-ID").ifBlank { "seq_$num" }
                    if (msgId in knownMsgs) continue

                    val from = extractHeader(hdrRaw, "From"); val replyTo = extractHeader(hdrRaw, "Reply-To"); val subject = extractHeader(hdrRaw, "Subject")
                    val lowMeta = "$from $subject".lowercase()
                    if (noiseKw.any { it in lowMeta }) { knownMsgs += msgId; continue }
                    if (!kwRegex.containsMatchIn(lowMeta)) continue

                    val bodyRaw = sendCmd(writer, reader, "A${seq++}", "FETCH $num (BODY.PEEK[TEXT]<0.6000>)").joinToString("\n")
                    val cleanBody = Jsoup.parse(bodyRaw).text().take(3500)
                    val matchedJob = matchJob(jobsSnapshot, from, subject)

                    when {
                        ackRegex.containsMatchIn("$subject\n$cleanBody") -> {
                            ackCount++; matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.ACK_RECEIVED) }
                        }
                        "noreply" in "$from $replyTo".lowercase() || "no-reply" in "$from $replyTo".lowercase() -> {
                            if (refusRegex.containsMatchIn("$subject\n$cleanBody")) matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.REJECTED) }
                        }
                        else -> {
                            val prompt = """Coach carrière pour Ali Bennoura (Architecte IA & Systèmes / Senior Technical Program Manager, Paris, M2 EVA, PSM I, RQTH).
Analyse : De=$from | Reply-To=$replyTo | Sujet=$subject | Contenu=$cleanBody
JSON strict : {"categorie":"ENTRETIEN|REFUS|ACCUSE_RECEPTION|AUTRE","entreprise":"","poste":"","resume":"1 phrase","proposition_rapide":"","proposition_negociation":"","proposition_angle_technique":"","conseil_tactique":""}"""
                            val parsed = aiRouter.generate(prompt, mode = AiMode.HIGH_QUALITY, jsonOutput = true).getOrNull()
                                ?.let { runCatching { json.decodeFromString<ImapAiAnalysis>(it.text) }.getOrNull() }
                            if (parsed != null) {
                                if (parsed.categorie == "ENTRETIEN") matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.INTERVIEW) }
                                if (parsed.categorie == "REFUS") matchedJob?.let { jobDao.updateStatusOnly(it.uid, JobStatus.REJECTED) }
                                if (parsed.categorie in setOf("ENTRETIEN", "REFUS")) {
                                    draftCount++
                                    newEvents += MailEventEntity(msgId, matchedJob?.uid, from, replyTo, subject, parsed.categorie, parsed.entreprise, parsed.poste, parsed.resume, parsed.proposition_rapide, parsed.proposition_negociation, parsed.proposition_angle_technique, parsed.conseil_tactique)
                                }
                            }
                        }
                    }
                    knownMsgs += msgId
                }
                runCatching { sendCmd(writer, reader, "A999", "LOGOUT") }
            }
        }.onFailure { return@withContext Result.failure(it) }

        if (newEvents.isNotEmpty()) mailDao.insertAll(newEvents)
        Result.success("IMAP synchro OK : $ackCount accusé(s), $draftCount brouillon(s).")
    }

    private fun refreshAccessToken(refreshToken: String): String {
        val body = FormBody.Builder().add("client_id", clientId).add("grant_type", "refresh_token").add("refresh_token", refreshToken).add("scope", scopes).build()
        http.newCall(Request.Builder().url(tokenUrl).post(body).build()).execute().use { r ->
            val obj = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
            obj["refresh_token"]?.jsonPrimitive?.content?.let { vault.setOutlookRefreshToken(it) }
            return obj["access_token"]?.jsonPrimitive?.content ?: error("Refresh token Outlook expiré.")
        }
    }

    private fun sendCmd(writer: BufferedWriter, reader: BufferedReader, tag: String, cmd: String): List<String> {
        writer.write("$tag $cmd\r\n"); writer.flush()
        val lines = mutableListOf<String>(); var bytes = 0
        while (bytes < 262_144) {
            val ln = reader.readLine() ?: break
            lines += ln; bytes += ln.length
            if (ln.startsWith("$tag OK") || ln.startsWith("$tag NO") || ln.startsWith("$tag BAD")) break
        }
        return lines
    }

    private fun extractHeader(raw: String, name: String) = Regex("""(?im)^$name:\s*(.+)$""").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
    private fun matchJob(jobs: List<JobEntity>, sender: String, subject: String): JobEntity? {
        val hay = "$sender $subject".lowercase()
        return jobs.firstOrNull { (it.company.length > 3 && it.company.lowercase() in hay) || (it.title.length > 8 && it.title.lowercase().take(18) in hay) }
    }
}
