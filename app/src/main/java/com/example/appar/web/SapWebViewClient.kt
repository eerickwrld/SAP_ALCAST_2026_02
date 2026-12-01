package com.example.appar.web

import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class SapWebViewClient(
    val tabIndex: Int,
    private val listener: Listener
) : WebViewClient() {

    interface Listener {
        fun onPageStarted(tabIndex: Int, url: String?)
        fun onPageFinished(tabIndex: Int, url: String?)
        fun onMainFrameError(tabIndex: Int, errorMessage: String)
        fun onSslBypassed(tabIndex: Int)
        fun isNetworkAvailable(): Boolean
    }

    var mainFrameFailed = false
        private set
    var clearHistoryPending = false

    /** Indica que o SAP ITS respondeu "Session timed out or not found" (sessão perdida no servidor). */
    var sessionExpired = false
        private set

    var lastFailedUrl: String? = null
        private set

    var lastErrorMessage: String? = null
        private set

    private var cacheMissRetried = false

    fun resetErrorState() {
        mainFrameFailed = false
        sessionExpired = false
        lastFailedUrl = null
        lastErrorMessage = null
        cacheMissRetried = false
    }

    fun restoreErrorState(failed: Boolean, message: String?) {
        mainFrameFailed = failed
        lastErrorMessage = if (failed) message else null
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        mainFrameFailed = false
        sessionExpired = false
        lastErrorMessage = null
        listener.onPageStarted(tabIndex, url)
    }

    override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?
    ) {
        if (request?.isForMainFrame == true) {
            val errorCode = error?.errorCode ?: 0
            val description = error?.description?.toString().orEmpty()

            // Tenta recarregar apenas uma vez se for erro de cache/POST resubmission
            val isCacheMiss = description.contains("CACHE_MISS", ignoreCase = true) ||
                description.contains("ERR_CACHE", ignoreCase = true)
            if (isCacheMiss && !cacheMissRetried) {
                cacheMissRetried = true
                view?.post { view.reload() }
                return
            }

            mainFrameFailed = true
            lastFailedUrl = request.url?.toString() ?: view?.url
            val errorMessage = when {
                !listener.isNetworkAvailable() ->
                    "Sem conexão de rede. Verifique o Wi-Fi e tente novamente."
                errorCode == ERROR_TIMEOUT ->
                    "Tempo limite esgotado ao conectar ao SAP. Tente novamente."
                errorCode == ERROR_HOST_LOOKUP || errorCode == ERROR_CONNECT ->
                    "Não foi possível conectar ao servidor SAP. Verifique a rede ou tente novamente."
                else ->
                    "Não foi possível abrir o SAP${if (description.isNotBlank()) " ($description)" else ""}. Tente novamente ou reabra do início."
            }
            lastErrorMessage = errorMessage
            listener.onMainFrameError(tabIndex, errorMessage)
        }
    }

    override fun onReceivedHttpError(
        view: WebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?
    ) {
        if (request?.isForMainFrame != true || errorResponse == null) return

        val status = errorResponse.statusCode
        if (status < 400) return

        val url = request.url?.toString().orEmpty()
        mainFrameFailed = true
        lastFailedUrl = url.ifBlank { view?.url }

        val errorMessage = if (status == 400 && (url.contains("its", ignoreCase = true) || url.contains("sap", ignoreCase = true))) {
            // SAP ITS: "400 Session timed out or not found" — a sessão do servidor foi perdida
            sessionExpired = true
            "A sessão do SAP expirou ou foi perdida (400). Toque em TENTAR NOVAMENTE para reabrir o SAP."
        } else if (status in 401..499) {
            if (url.contains("its", ignoreCase = true)) {
                sessionExpired = true
            }
            "Sessão ou acesso expirado no servidor ($status). Tente novamente ou reabra o SAP do início."
        } else {
            "Servidor SAP indisponível ($status). Tente novamente ou reabra do início."
        }
        lastErrorMessage = errorMessage
        listener.onMainFrameError(tabIndex, errorMessage)
    }

    override fun onReceivedSslError(
        view: WebView?,
        handler: SslErrorHandler?,
        error: SslError?
    ) {
        handler?.proceed()
        listener.onSslBypassed(tabIndex)
    }

    override fun onFormResubmission(
        view: WebView?,
        dontResend: android.os.Message?,
        resend: android.os.Message?
    ) {
        // Resolve o erro ERR_CACHE_MISS ao reenviar formulários POST do SAP
        resend?.sendToTarget()
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        // Restaura modo de cache padrão após recarregamentos forçados (LOAD_NO_CACHE)
        if (view?.settings?.cacheMode == WebSettings.LOAD_NO_CACHE) {
            view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        }

        if (!mainFrameFailed) {
            cacheMissRetried = false
            lastFailedUrl = null
        }

        if (clearHistoryPending) {
            view?.clearHistory()
            clearHistoryPending = false
        }
        CookieManager.getInstance().flush()

        if (!mainFrameFailed) {
            listener.onPageFinished(tabIndex, url)
        }

        // Auto-foco inteligente após aplicar o layout Velocity: posiciona o cursor no primeiro
        // campo editável real (ignorando botões, banners e campos ocultos) para o leitor de código de barras.
        view?.postDelayed({
            try {
                view.requestFocus()
                view.evaluateJavascript(
                    """
                    (function() {
                        try {
                            var selector = 'input:not([type="hidden"]):not([type="button"]):not([type="submit"]):not([type="reset"]):not([type="image"]):not([type="checkbox"]):not([type="radio"]):not([readonly]):not([disabled]), textarea:not([readonly]):not([disabled])';
                            var inputs = document.querySelectorAll(selector);
                            for (var i = 0; i < inputs.length; i++) {
                                var inp = inputs[i];
                                if (inp.classList && (inp.classList.contains('appar-msg-banner') || inp.classList.contains('appar-msg-input-hidden'))) continue;
                                var inpVal = (inp.value || '').replace(/\u00a0/g, ' ').trim();
                                if (/^[EWIS]:\s+\S/.test(inpVal)) continue;
                                if (inp.offsetWidth > 0 || inp.offsetHeight > 0) {
                                    inp.focus({ preventScroll: true });
                                    if (inp.type === 'text' && inpVal.length > 0 && typeof inp.select === 'function') {
                                        inp.select();
                                    }
                                    break;
                                }
                            }
                        } catch(e) {}
                    })();
                    """.trimIndent(),
                    null
                )
            } catch (_: Exception) {}
        }, 120)

        // Oculta o teclado virtual automaticamente para que não cubra a tela em coletores industriais
        view?.postDelayed({
            try {
                val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(view.windowToken, 0)
            } catch (_: Exception) {}
        }, 220)
    }
}
