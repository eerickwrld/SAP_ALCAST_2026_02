package com.example.appar.web

import android.webkit.CookieManager
import androidx.core.net.toUri

/**
 * Gerenciador responsável por isolar as sessões do SAP entre abas independentes.
 *
 * Como o Android CookieManager é singleton e compartilhado por todas as WebViews do processo,
 * esta classe captura e restaura os cookies específicos de cada aba durante a alternância,
 * sempre preservando o escopo host-only com Secure e SameSite=None exigido pelo SAP SAML2.
 */
class TabCookieManager {

    private var tab1Cookies: Map<String, String>? = null
    private var tab2Cookies: Map<String, String>? = null
    private var activeTab: Int = 1

    /**
     * Remove cookies legados gravados anteriormente com atributo Domain=$host
     * (que causavam duplicidade de SAP_SESSIONID e loop infinito no SAML2).
     * Não afeta cookies host-only válidos do SAP nem a sessão SSO da Microsoft.
     */
    fun sanitizeLegacyDomainCookies(domainUrl: String) {
        val cookieManager = CookieManager.getInstance()
        val host = domainUrl.toUri().host ?: DEFAULT_HOST
        val cookieTargetUrl = "https://$host"
        val currentCookies = cookieManager.getCookie(cookieTargetUrl) ?: return

        val keys = extractAllCookieKeys(currentCookies)
        if (keys.isEmpty()) return

        for (key in keys) {
            cookieManager.setCookie(
                cookieTargetUrl,
                "$key=; Path=/; Domain=$host; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; SameSite=None"
            )
            cookieManager.setCookie(
                cookieTargetUrl,
                "$key=; Path=/; Domain=.$host; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; SameSite=None"
            )
        }
        cookieManager.flush()
    }

    /**
     * Limpa todos os cookies do host SAP (host-only e legados com Domain=) para destravar loops SAML2.
     */
    fun clearHostCookies(domainUrl: String) {
        val cookieManager = CookieManager.getInstance()
        val host = domainUrl.toUri().host ?: DEFAULT_HOST
        val cookieTargetUrl = "https://$host"
        val currentCookies = cookieManager.getCookie(cookieTargetUrl) ?: return

        for (key in extractAllCookieKeys(currentCookies)) {
            expireCookieBothScopes(cookieManager, cookieTargetUrl, host, key)
        }
        cookieManager.flush()
    }

    /**
     * Salva os cookies da aba atualmente visível.
     */
    fun saveActiveTabCookies(domainUrl: String) {
        val parsed = captureSessionCookies(domainUrl)
        if (parsed.isNotEmpty()) {
            if (activeTab == 1) {
                tab1Cookies = parsed
            } else {
                tab2Cookies = parsed
            }
        }
    }

    /**
     * Atualiza os cookies em cache de uma aba específica após a conclusão de uma requisição no SAP.
     */
    fun updateCookiesForTab(tabIndex: Int, domainUrl: String) {
        val parsed = captureSessionCookies(domainUrl)
        if (parsed.isNotEmpty()) {
            if (tabIndex == 1) {
                tab1Cookies = parsed
            } else {
                tab2Cookies = parsed
            }
        }
    }

    /**
     * Alterna os cookies do host SAP para a aba de destino sem criar duplicatas de domínio.
     */
    fun switchToTabCookies(targetTab: Int, domainUrl: String, onComplete: () -> Unit) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)

        // 1. Salva a sessão atual
        saveActiveTabCookies(domainUrl)

        activeTab = targetTab
        val targetCookies = if (targetTab == 1) tab1Cookies else tab2Cookies
        val host = domainUrl.toUri().host ?: DEFAULT_HOST
        val cookieTargetUrl = "https://$host"

        // 2. Limpa todos os cookies atuais do host SAP (host-only + legados com Domain=)
        clearHostCookies(domainUrl)

        // 3. Restaura os cookies da aba de destino como host-only com Secure; SameSite=None
        if (!targetCookies.isNullOrEmpty()) {
            restoreCookiesHostOnly(cookieManager, cookieTargetUrl, targetCookies)
        }

        cookieManager.flush()
        onComplete()
    }

    /**
     * Limpa o cache de cookies da aba no momento do logoff ou recuperação de loop.
     */
    fun clearTabCookies(tabIndex: Int) {
        if (tabIndex == 1) {
            tab1Cookies = null
        } else {
            tab2Cookies = null
        }
    }

    private fun captureSessionCookies(domainUrl: String): Map<String, String> {
        val host = domainUrl.toUri().host ?: DEFAULT_HOST
        val cookieTargetUrl = "https://$host"
        val raw = CookieManager.getInstance().getCookie(cookieTargetUrl) ?: return emptyMap()

        // Usa LinkedHashMap para deduplicar pelo nome (mantendo a entrada mais recente do host)
        // e descarta cookies temporários de RelayState SAML (valores GET%23... / POST%23...).
        val result = LinkedHashMap<String, String>()
        for (part in raw.split(";")) {
            val trimmed = part.trim()
            val eqIndex = trimmed.indexOf('=')
            if (eqIndex <= 0) continue
            val key = trimmed.substring(0, eqIndex).trim()
            val value = trimmed.substring(eqIndex + 1).trim()
            if (key.isEmpty() || value.isEmpty() || value == "0") continue
            if (isTransientSamlCookie(key, value)) continue
            result[key] = value
        }
        return result
    }

    private fun restoreCookiesHostOnly(
        cookieManager: CookieManager,
        targetUrl: String,
        cookies: Map<String, String>
    ) {
        for ((key, value) in cookies) {
            // Sem atributo Domain=: grava como host-only (mesmo escopo emitido pelo SAP S/4HANA)
            cookieManager.setCookie(targetUrl, "$key=$value; Path=/; Secure; SameSite=None")
        }
    }

    private fun expireCookieBothScopes(
        cookieManager: CookieManager,
        targetUrl: String,
        host: String,
        key: String
    ) {
        cookieManager.setCookie(
            targetUrl,
            "$key=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; SameSite=None"
        )
        cookieManager.setCookie(
            targetUrl,
            "$key=; Path=/; Domain=$host; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; SameSite=None"
        )
        cookieManager.setCookie(
            targetUrl,
            "$key=; Path=/; Domain=.$host; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; SameSite=None"
        )
    }

    private fun extractAllCookieKeys(rawCookies: String): Set<String> {
        val keys = LinkedHashSet<String>()
        for (part in rawCookies.split(";")) {
            val trimmed = part.trim()
            val eqIndex = trimmed.indexOf('=')
            if (eqIndex > 0) {
                val key = trimmed.substring(0, eqIndex).trim()
                if (key.isNotEmpty()) keys.add(key)
            }
        }
        return keys
    }

    private fun isTransientSamlCookie(key: String, value: String): Boolean {
        return value.startsWith("GET%23", ignoreCase = true) ||
            value.startsWith("POST%23", ignoreCase = true) ||
            key.contains("saml", ignoreCase = true) ||
            key.contains("relaystate", ignoreCase = true)
    }

    companion object {
        private const val DEFAULT_HOST = "s4.alcast.com.br"
    }
}
