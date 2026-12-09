package com.bennoura.laya.core.security

import java.net.InetAddress
import java.net.URI

/**
 * ÉTAPE 3 — Validateur d'URL anti-SSRF, central et unique.
 *
 * Règles (fail-closed : tout doute = rejet) :
 * - schéma `https` uniquement, sauf si `allowHttpForSkills` est vrai
 *   (réglage dans `laya_settings.json`, jamais en dur ici) ;
 * - l'hôte doit figurer dans l'allowlist configurable
 *   (`allowedSkillHosts` dans `defaults.json` / `laya_settings.json`),
 *   en correspondance exacte ou en sous-domaine ;
 * - l'hôte est résolu en DNS et CHAQUE adresse résolue est contrôlée :
 *   loopback, lien-local, site-local, any-local, multicast, réservée,
 *   CGNAT (100.64/10) et métadonnées cloud (169.254/16) sont rejetées,
 *   sauf si `allowPrivateNetworkForSkills` est vrai ;
 * - une adresse IP littérale n'est jamais autorisée (l'allowlist porte
 *   sur des noms d'hôtes), sauf si elle figure explicitement dans
 *   l'allowlist ET que le réseau privé est autorisé.
 *
 * Les redirections sont contrôlées séparément : le client HTTP des
 * workflows ne suit pas les redirections automatiquement, chaque
 * `Location` est re-validée par [validateRedirect].
 */
data class UrlCheck(val ok: Boolean, val reason: String = "") {
    companion object {
        fun ok() = UrlCheck(true)
        fun fail(reason: String) = UrlCheck(false, reason)
    }
}

class SsrfUrlValidator(private val vault: SecretVault? = null) {

    private fun allowedHosts(): List<String> =
        vault?.getAllowedSkillHosts().orEmpty().map { it.trim().lowercase() }.filter { it.isNotBlank() }

    private fun allowHttp(): Boolean = vault?.isHttpAllowedForSkills() ?: false

    private fun allowPrivateNetwork(): Boolean = vault?.isPrivateNetworkAllowedForSkills() ?: false

    fun validate(rawUrl: String): UrlCheck {
        val url = rawUrl.trim()
        if (url.isBlank()) return UrlCheck.fail("URL vide")
        val uri = runCatching { URI(url) }.getOrNull() ?: return UrlCheck.fail("URL invalide : $url")
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https" && !(scheme == "http" && allowHttp())) {
            return UrlCheck.fail("Schéma non autorisé : $scheme (https requis)")
        }
        val host = uri.host?.lowercase()?.trimEnd('.').orEmpty()
        if (host.isBlank()) return UrlCheck.fail("Hôte absent : $url")
        if (isIpLiteral(host)) {
            if (!allowPrivateNetwork() || host !in allowedHosts()) {
                return UrlCheck.fail("Adresse IP littérale non autorisée : $host")
            }
        } else if (!isHostAllowed(host)) {
            return UrlCheck.fail("Hôte non autorisé par l'allowlist : $host")
        }
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: return UrlCheck.fail("Résolution DNS impossible : $host")
        if (addresses.isEmpty()) return UrlCheck.fail("Aucune adresse résolue : $host")
        for (addr in addresses) {
            if (isPrivateOrReserved(addr) && !allowPrivateNetwork()) {
                return UrlCheck.fail("Adresse privée/réservée bloquée : $host -> ${addr.hostAddress}")
            }
        }
        return UrlCheck.ok()
    }

    /** Valide une redirection `Location` (absolue ou relative) depuis [currentUrl]. */
    fun validateRedirect(currentUrl: String, location: String): UrlCheck {
        if (location.isBlank()) return UrlCheck.fail("Redirection sans Location")
        val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
            ?: return UrlCheck.fail("Redirection invalide : $location")
        return validate(resolved)
    }

    private fun isHostAllowed(host: String): Boolean {
        val allowed = allowedHosts()
        return allowed.any { a -> host == a || host.endsWith(".$a") }
    }

    private fun isIpLiteral(host: String): Boolean {
        val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)
        val ipv6 = host.contains(':')
        return ipv4 || ipv6
    }

    private fun isPrivateOrReserved(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress ||
            addr.isAnyLocalAddress || addr.isMulticastAddress
        ) return true
        val b = addr.address ?: return true
        if (b.size == 4) {
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 169.254.0.0/16 (métadonnées),
            // 192.0.0.0/24, 192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24 (TEST-NET),
            // 198.18.0.0/15 (benchmark), 240.0.0.0/4 (réservé).
            return b0 == 0 || (b0 == 100 && b1 in 64..127) || (b0 == 169 && b1 == 254) ||
                (b0 == 192 && b1 == 0 && (b[2].toInt() and 0xFF) in listOf(0, 2)) ||
                (b0 == 198 && b1 == 51 && (b[2].toInt() and 0xFF) == 100) ||
                (b0 == 203 && b1 == 0 && (b[2].toInt() and 0xFF) == 113) ||
                (b0 == 198 && b1 in 18..19) || b0 >= 240
        }
        // IPv6 : ::1, fe80::/10, fc00::/7 (ULA), ::/128, 100::/64, 2001:db8::/32.
        if (b.size == 16) {
            val first = b[0].toInt() and 0xFF
            val second = b[1].toInt() and 0xFF
            if (first == 0xFE && (second and 0xC0) == 0x80) return true
            if (first == 0xFC || first == 0xFD) return true
            if (first == 0x20 && second == 0x01) {
                val third = b[2].toInt() and 0xFF
                val fourth = b[3].toInt() and 0xFF
                if (third == 0x0D && fourth == 0xB8) return true
            }
        }
        return false
    }
}
