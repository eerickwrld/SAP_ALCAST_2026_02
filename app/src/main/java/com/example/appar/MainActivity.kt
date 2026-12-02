package com.example.appar

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.ViewGroupCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.appar.data.PreferencesRepository
import com.example.appar.databinding.ActivityMainBinding
import com.example.appar.ui.AppDialogs
import com.example.appar.update.AppUpdateManager
import com.example.appar.util.NetworkUtils
import com.example.appar.util.UrlValidator
import com.example.appar.web.SapSessionManager
import com.example.appar.web.SapWebViewClient
import com.example.appar.web.TabCookieManager
import com.google.android.material.button.MaterialButton

/**
 * Controladora principal da interface do aplicativo AppAR.
 *
 * Gerencia a navegação em abas duplas independentes do SAP ITS Mobile em coletores Android,
 * articulando serviços de persistência, diálogo, sessão web e isolamento de cookies por aba.
 */
class MainActivity : AppCompatActivity(), SapWebViewClient.Listener, AppDialogs.MenuCallback {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefsRepository: PreferencesRepository
    private lateinit var sessionManager: SapSessionManager
    private lateinit var clientTab1: SapWebViewClient
    private lateinit var clientTab2: SapWebViewClient
    private lateinit var appDialogs: AppDialogs
    private lateinit var appUpdateManager: AppUpdateManager
    private val tabCookieManager: TabCookieManager
        get() = sharedTabCookieManager

    private var activeTab: Int = 1
    private var tab2Loaded: Boolean = false
    private var currentUrlTab1: String = UrlValidator.DEFAULT_SAP_URL
    private var currentUrlTab2: String = UrlValidator.DEFAULT_SAP_URL
    private var backPressedTimestamp: Long = 0L

    private var samlRedirectCountTab1: Int = 0
    private var samlRedirectCountTab2: Int = 0
    private var samlWindowStartTab1: Long = 0L
    private var samlWindowStartTab2: Long = 0L
    private var samlRecoveryTimestamp: Long = 0L

    private val activeWebView: WebView
        get() = if (activeTab == 1) binding.sapWebView1 else binding.sapWebView2

    private val activeClient: SapWebViewClient
        get() = if (activeTab == 1) clientTab1 else clientTab2

    override fun onCreate(savedInstanceState: Bundle?) {
        val barColor = Color.parseColor("#101820")
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(barColor),
            navigationBarStyle = SystemBarStyle.dark(barColor)
        )
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupEdgeToEdgeInsets()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Em builds de depuração, permite inspecionar a tela do SAP pelo Chrome do PC (chrome://inspect)
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        prefsRepository = PreferencesRepository(this)
        sessionManager = SapSessionManager()
        clientTab1 = SapWebViewClient(tabIndex = 1, listener = this)
        clientTab2 = SapWebViewClient(tabIndex = 2, listener = this)
        appDialogs = AppDialogs(this)
        appUpdateManager = AppUpdateManager(this)
        val shortVersion = appUpdateManager.getCurrentVersionName().substringBefore(" ").trim()
        if (shortVersion.isNotEmpty() && shortVersion != "Desconhecida") {
            binding.txtVersionBadge.text = "v$shortVersion"
        }

        currentUrlTab1 = UrlValidator.sanitizeInitialUrl(intent.getStringExtra("urlInicial"))

        // Remove eventuais cookies duplicados legados com Domain=s4.alcast.com.br que causam loop SAML2
        tabCookieManager.sanitizeLegacyDomainCookies(UrlValidator.DEFAULT_SAP_URL)

        setupWebViews()
        setupListeners()
        setupBackPressedHandler()
        updateF9ButtonVisibility()
        updateBackButton()

        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt(KEY_ACTIVE_TAB, 1)
            tab2Loaded = savedInstanceState.getBoolean(KEY_TAB2_LOADED, false)
            currentUrlTab1 = savedInstanceState.getString(KEY_URL_TAB1, currentUrlTab1)
            currentUrlTab2 = savedInstanceState.getString(KEY_URL_TAB2, currentUrlTab2)
            clientTab1.restoreErrorState(
                savedInstanceState.getBoolean(KEY_TAB1_FAILED, false),
                savedInstanceState.getString(KEY_TAB1_ERR_MSG)
            )
            clientTab2.restoreErrorState(
                savedInstanceState.getBoolean(KEY_TAB2_FAILED, false),
                savedInstanceState.getString(KEY_TAB2_ERR_MSG)
            )
        } else {
            // Verifica automaticamente se há atualização na Vercel ao abrir o aplicativo
            appUpdateManager.checkForUpdates(manualCheck = false)
        }

        val wv1State = savedInstanceState?.getBundle(KEY_WEBVIEW1_STATE)
        val restoredWv1 = if (wv1State != null) {
            binding.sapWebView1.restoreState(wv1State) != null
        } else if (savedInstanceState != null) {
            binding.sapWebView1.restoreState(savedInstanceState) != null
        } else {
            false
        }
        if (!restoredWv1) {
            binding.sapWebView1.loadUrl(currentUrlTab1)
        }

        val wv2State = savedInstanceState?.getBundle(KEY_WEBVIEW2_STATE)
        if (tab2Loaded) {
            if (wv2State == null || binding.sapWebView2.restoreState(wv2State) == null) {
                binding.sapWebView2.loadUrl(currentUrlTab2)
            }
        }

        if (activeTab == 2) {
            selectTab(2, force = true)
        } else {
            updateTabButtonsUI(1)
            if (savedInstanceState != null) {
                applyDynamicZoom(binding.sapWebView1, binding.sapWebView1.url ?: currentUrlTab1)
                updateStatusAndNavigation()
            }
        }
    }

    private fun setupEdgeToEdgeInsets() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        ViewGroupCompat.installCompatInsetsDispatch(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val systemTypes =
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            val sysInsets = windowInsets.getInsets(systemTypes)
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomPadding = maxOf(sysInsets.bottom, imeInsets.bottom)
            view.setPadding(sysInsets.left, sysInsets.top, sysInsets.right, bottomPadding)

            WindowInsetsCompat.Builder(windowInsets)
                .setInsets(systemTypes, Insets.NONE)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .build()
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun setupWebViews() {
        val initialScale1 = if (isLoginOrSsoUrl(currentUrlTab1)) 100 else resolveSapTextZoom(prefsRepository.textScale)
        sessionManager.configureDefaults(binding.sapWebView1, initialScale1)
        binding.sapWebView1.webViewClient = clientTab1

        val initialScale2 = if (isLoginOrSsoUrl(currentUrlTab2)) 100 else resolveSapTextZoom(prefsRepository.textScale)
        sessionManager.configureDefaults(binding.sapWebView2, initialScale2)
        binding.sapWebView2.webViewClient = clientTab2
    }

    private fun setupListeners() {
        binding.btnTab1.setOnClickListener { selectTab(1) }
        binding.btnTab2.setOnClickListener { selectTab(2) }

        binding.btnMenu.setOnClickListener {
            appDialogs.showMainMenu(
                callback = this,
                currentScale = prefsRepository.textScale,
                isF9Enabled = prefsRepository.showF9Button
            )
        }
        binding.btnReload.setOnClickListener { reload() }
        binding.btnRetry.setOnClickListener { reload() }
        binding.btnRestartSap.setOnClickListener { restartSapFromBeginning() }
        binding.btnVoltar.setOnClickListener { navigateBack() }
        binding.btnF4.setOnClickListener { triggerF4() }
        binding.btnF9.setOnClickListener { triggerF9() }
        binding.btnConfirmar.setOnClickListener { confirmFocusedField() }
    }

    private fun selectTab(tabIndex: Int, force: Boolean = false) {
        if (!force) {
            if (activeTab == tabIndex && tabIndex == 2 && !tab2Loaded) {
                // Permitir primeiro carregamento da aba 2
            } else if (activeTab == tabIndex) {
                return
            }
        }

        tabCookieManager.switchToTabCookies(tabIndex, UrlValidator.DEFAULT_SAP_URL) {
            activeTab = tabIndex

            val shownWebView: WebView
            if (tabIndex == 1) {
                binding.sapWebView1.visibility = View.VISIBLE
                binding.sapWebView2.visibility = View.GONE
                shownWebView = binding.sapWebView1
            } else {
                binding.sapWebView1.visibility = View.GONE
                binding.sapWebView2.visibility = View.VISIBLE
                shownWebView = binding.sapWebView2

                if (!tab2Loaded) {
                    tab2Loaded = true
                    binding.sapWebView2.loadUrl(currentUrlTab2)
                }
            }

            shownWebView.alpha = 0f
            shownWebView.animate().alpha(1f).setDuration(130L).start()

            applyDynamicZoom(activeWebView, activeWebView.url)
            updateTabButtonsUI(tabIndex)
            updateStatusAndNavigation()
        }
    }

    private fun formatTabLabel(label: String, isLoaded: Boolean): CharSequence {
        if (!isLoaded) return label
        val spannable = SpannableString("●  $label")
        val dotColor = ContextCompat.getColor(this, R.color.sap_green_border)
        spannable.setSpan(
            ForegroundColorSpan(dotColor),
            0,
            1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return spannable
    }

    private fun updateTabButtonsUI(activeTab: Int) {
        val activeBg = ContextCompat.getColor(this, R.color.tab_active_bg)
        val activeStroke = ContextCompat.getColor(this, R.color.tab_active_stroke)
        val activeText = ContextCompat.getColor(this, R.color.tab_active_text)
        val inactiveBg = ContextCompat.getColor(this, R.color.tab_inactive_bg)
        val inactiveStroke = ContextCompat.getColor(this, R.color.tab_inactive_stroke)
        val inactiveText = ContextCompat.getColor(this, R.color.tab_inactive_text)
        val activeStrokeWidth = dpToPx(2)
        val inactiveStrokeWidth = dpToPx(1)

        binding.btnTab1.text = formatTabLabel(getString(R.string.tab_1), true)
        binding.btnTab2.text = formatTabLabel(getString(R.string.tab_2), tab2Loaded)

        if (activeTab == 1) {
            binding.btnTab1.backgroundTintList = ColorStateList.valueOf(activeBg)
            binding.btnTab1.strokeColor = ColorStateList.valueOf(activeStroke)
            binding.btnTab1.strokeWidth = activeStrokeWidth
            binding.btnTab1.setTextColor(activeText)

            binding.btnTab2.backgroundTintList = ColorStateList.valueOf(inactiveBg)
            binding.btnTab2.strokeColor = ColorStateList.valueOf(inactiveStroke)
            binding.btnTab2.strokeWidth = inactiveStrokeWidth
            binding.btnTab2.setTextColor(inactiveText)
        } else {
            binding.btnTab1.backgroundTintList = ColorStateList.valueOf(inactiveBg)
            binding.btnTab1.strokeColor = ColorStateList.valueOf(inactiveStroke)
            binding.btnTab1.strokeWidth = inactiveStrokeWidth
            binding.btnTab1.setTextColor(inactiveText)

            binding.btnTab2.backgroundTintList = ColorStateList.valueOf(activeBg)
            binding.btnTab2.strokeColor = ColorStateList.valueOf(activeStroke)
            binding.btnTab2.strokeWidth = activeStrokeWidth
            binding.btnTab2.setTextColor(activeText)
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun pulseButtonColor(
        button: MaterialButton,
        highlightColorRes: Int,
        highlightTextColorRes: Int? = null,
        durationMs: Long = 280L
    ) {
        val normalBg = ContextCompat.getColor(this, R.color.btn_surface)
        val highlightBg = ContextCompat.getColor(this, highlightColorRes)
        val normalTextColor = ContextCompat.getColor(this, R.color.white)
        (button.tag as? Runnable)?.let { button.removeCallbacks(it) }
        button.backgroundTintList = ColorStateList.valueOf(highlightBg)
        if (highlightTextColorRes != null) {
            val highlightTextColor = ContextCompat.getColor(this, highlightTextColorRes)
            button.setTextColor(highlightTextColor)
            button.iconTint = ColorStateList.valueOf(highlightTextColor)
        }
        val resetRunnable = Runnable {
            button.backgroundTintList = ColorStateList.valueOf(normalBg)
            if (highlightTextColorRes != null) {
                button.setTextColor(normalTextColor)
                button.iconTint = ColorStateList.valueOf(normalTextColor)
            }
            button.tag = null
        }
        button.tag = resetRunnable
        button.postDelayed(resetRunnable, durationMs)
    }

    private fun setupBackPressedHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val currentUrl = activeWebView.url.orEmpty()
                val isSap = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)

                if (isSap || activeWebView.canGoBack()) {
                    navigateBack()
                } else {
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - backPressedTimestamp < 2000L) {
                        finish()
                    } else {
                        backPressedTimestamp = currentTime
                        Toast.makeText(this@MainActivity, "Pressione Voltar novamente para sair do SAP", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    private fun restartSapFromBeginning() {
        binding.errorPanel.visibility = View.GONE
        binding.loadingIndicator.visibility = View.VISIBLE
        setStatus(R.string.status_loading, R.color.status_loading)

        activeWebView.stopLoading()
        activeWebView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        activeClient.resetErrorState()
        activeClient.clearHistoryPending = true

        if (activeTab == 1) {
            currentUrlTab1 = UrlValidator.DEFAULT_SAP_URL
        } else {
            currentUrlTab2 = UrlValidator.DEFAULT_SAP_URL
        }
        activeWebView.loadUrl(UrlValidator.DEFAULT_SAP_URL)
    }

    private fun reload() {
        if (activeClient.sessionExpired) {
            restartSapFromBeginning()
            return
        }

        binding.errorPanel.visibility = View.GONE
        binding.loadingIndicator.visibility = View.VISIBLE
        setStatus(R.string.status_loading, R.color.status_loading)

        activeWebView.stopLoading()
        activeWebView.settings.cacheMode = WebSettings.LOAD_NO_CACHE

        if (activeClient.mainFrameFailed) {
            val candidateUrl = listOfNotNull(
                activeClient.lastFailedUrl,
                activeWebView.url,
                if (activeTab == 1) currentUrlTab1 else currentUrlTab2
            ).firstOrNull {
                it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true)
            } ?: UrlValidator.DEFAULT_SAP_URL

            activeClient.resetErrorState()
            if (activeWebView.url == candidateUrl) {
                activeWebView.reload()
            } else {
                activeWebView.loadUrl(candidateUrl)
            }
            return
        }

        val currentUrl = activeWebView.url
        if (!currentUrl.isNullOrBlank() &&
            (currentUrl.startsWith("http://", ignoreCase = true) ||
                currentUrl.startsWith("https://", ignoreCase = true))
        ) {
            activeWebView.reload()
        } else {
            val fallbackUrl = if (activeTab == 1) currentUrlTab1 else currentUrlTab2
            activeWebView.loadUrl(fallbackUrl)
        }
    }

    private fun navigateBack() {
        pulseButtonColor(binding.btnVoltar, R.color.btn_surface_pressed, durationMs = 220L)
        val currentUrl = activeWebView.url.orEmpty()
        val isSapScreen = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)

        if (isSapScreen) {
            // No SAP EWM / ITS Mobile:
            // 1. Prioriza botão visível de F7 / Voltar / Back / Retornar / Anterior (sem confundir com F8 Cancelar)
            // 2. Se não houver botão explícito (comum em submenus do EWM RFUI), aciona setFKey(7) (F7 = Back padrão EWM)
            // 3. Apenas como último fallback, busca botão de Cancelar
            activeWebView.evaluateJavascript(
                """
                (function() {
                    var buttons = document.querySelectorAll('input[type="button"], input[type="submit"], button, a');
                    var backKeywords = ['voltar', 'back', 'retornar', 'anterior'];
                    var cancelCandidate = null;
                    for (var i = 0; i < buttons.length; i++) {
                        var btn = buttons[i];
                        if (btn.disabled || (btn.offsetWidth === 0 && btn.offsetHeight === 0)) continue;
                        var val = (btn.value || btn.innerText || btn.title || '').replace(/\u00a0/g, ' ').trim().toLowerCase();
                        if (/^f7(\b|\s|:|-|$)/.test(val)) { btn.click(); return 'clicked'; }
                        for (var k = 0; k < backKeywords.length; k++) {
                            if (val.indexOf(backKeywords[k]) !== -1) { btn.click(); return 'clicked'; }
                        }
                        if (!cancelCandidate && val.indexOf('cancelar') !== -1) {
                            cancelCandidate = btn;
                        }
                    }
                    if (typeof setFKey === 'function') {
                        setFKey(7);
                        return 'fkey7';
                    }
                    if (cancelCandidate) {
                        cancelCandidate.click();
                        return 'clicked';
                    }
                    return 'none';
                })();
                """.trimIndent()
            ) { result ->
                val cleanResult = result?.replace("\"", "").orEmpty()
                if (cleanResult != "clicked" && cleanResult != "fkey7") {
                    Toast.makeText(this, "Esta tela do SAP não possui opção de Voltar", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            performSafeWebBack()
        }
    }

    private fun performSafeWebBack() {
        if (!activeWebView.canGoBack()) {
            Toast.makeText(this, "Início da sessão atingido", Toast.LENGTH_SHORT).show()
            return
        }

        val history = activeWebView.copyBackForwardList()
        val currentIndex = history.currentIndex
        if (currentIndex > 0) {
            val prevUrl = history.getItemAtIndex(currentIndex - 1)?.url.orEmpty()
            // Se a tela anterior for endpoint de autenticação do SAML2/IdP ou Microsoft 365,
            // impedir o retorno para não expirar o token nem derrubar a sessão do SAP
            if (isLoginOrSsoUrl(prevUrl)) {
                Toast.makeText(this, "Início do SAP atingido", Toast.LENGTH_SHORT).show()
                return  //sap é uma porcaria
            }
        }
        activeWebView.goBack()
    }

    private fun triggerF4() {
        binding.btnF4.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        pulseButtonColor(binding.btnF4, R.color.btn_surface_pressed, durationMs = 220L)
        val currentUrl = activeWebView.url.orEmpty()
        val isSapScreen = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)
        if (!isSapScreen) {
            Toast.makeText(this, "Disponível apenas nas telas do SAP", Toast.LENGTH_SHORT).show()
            return
        }

        activeWebView.evaluateJavascript(
            """
            (function() {
                var buttons = document.querySelectorAll('input[type="button"], input[type="submit"], button, a');
                for (var i = 0; i < buttons.length; i++) {
                    var btn = buttons[i];
                    if (btn.disabled || (btn.offsetWidth === 0 && btn.offsetHeight === 0)) continue;
                    var val = (btn.value || btn.innerText || btn.title || '').replace(/\u00a0/g, ' ').trim().toLowerCase();
                    if (/^f4(\b|\s|:|-|$)/.test(val)) {
                        btn.click();
                        return 'clicked';
                    }
                }
                if (typeof setFKey === 'function') {
                    setFKey(4);
                    return 'fkey4';
                }
                if (typeof setOkCode === 'function') {
                    setOkCode('F4');
                    return 'okcode4';
                }
                return 'none';
            })();
            """.trimIndent()
        ) { result ->
            val cleanResult = result?.replace("\"", "").orEmpty()
            if (cleanResult != "clicked" && cleanResult != "fkey4" && cleanResult != "okcode4") {
                Toast.makeText(this, "Esta tela do SAP não possui opção F4", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerF9() {
        binding.btnF9.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        pulseButtonColor(binding.btnF9, R.color.btn_surface_pressed, durationMs = 220L)
        val currentUrl = activeWebView.url.orEmpty()
        val isSapScreen = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)
        if (!isSapScreen) {
            Toast.makeText(this, "Disponível apenas nas telas do SAP", Toast.LENGTH_SHORT).show()
            return
        }

        activeWebView.evaluateJavascript(
            """
            (function() {
                var buttons = document.querySelectorAll('input[type="button"], input[type="submit"], button, a');
                for (var i = 0; i < buttons.length; i++) {
                    var btn = buttons[i];
                    if (btn.disabled || (btn.offsetWidth === 0 && btn.offsetHeight === 0)) continue;
                    var val = (btn.value || btn.innerText || btn.title || '').replace(/\u00a0/g, ' ').trim().toLowerCase();
                    if (/^f9(\b|\s|:|-|$)/.test(val)) {
                        btn.click();
                        return 'clicked';
                    }
                }
                if (typeof setFKey === 'function') {
                    setFKey(9);
                    return 'fkey9';
                }
                if (typeof setOkCode === 'function') {
                    setOkCode('F9');
                    return 'okcode9';
                }
                return 'none';
            })();
            """.trimIndent()
        ) { result ->
            val cleanResult = result?.replace("\"", "").orEmpty()
            if (cleanResult != "clicked" && cleanResult != "fkey9" && cleanResult != "okcode9") {
                Toast.makeText(this, "Esta tela do SAP não possui opção F9", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateF9ButtonVisibility() {
        val showF9 = prefsRepository.showF9Button
        binding.btnF9.visibility = if (showF9) View.VISIBLE else View.GONE
        val f4Params = binding.btnF4.layoutParams
        val targetF4Width = dpToPx(if (showF9) 50 else 72)
        if (f4Params.width != targetF4Width) {
            f4Params.width = targetF4Width
            binding.btnF4.layoutParams = f4Params
        }
        val f9Params = binding.btnF9.layoutParams
        val targetF9Width = dpToPx(50)
        if (f9Params.width != targetF9Width) {
            f9Params.width = targetF9Width
            binding.btnF9.layoutParams = f9Params
        }
    }

    private fun confirmFocusedField() {
        binding.btnConfirmar.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        pulseButtonColor(
            binding.btnConfirmar,
            highlightColorRes = R.color.sap_green_border,
            highlightTextColorRes = R.color.sap_volt_text,
            durationMs = 300L
        )

        val currentUrl = activeWebView.url.orEmpty()
        val isSapScreen = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)
        if (!isSapScreen) {
            dispatchEnterToWebView()
            return
        }

        activeWebView.evaluateJavascript(
            """
            (function() {
                try {
                    var form = document.getElementById('mobileform') || document.querySelector('form[name="mobileform"]') || document;
                    var rawInputs = form.querySelectorAll('input.MobileEdit, input[type="text"], input[type="password"], input[type="number"], input[type="search"], select, textarea');
                    var inputs = [];
                    for (var i = 0; i < rawInputs.length; i++) {
                        var el = rawInputs[i];
                        var t = (el.getAttribute('type') || 'text').toLowerCase();
                        if (t === 'hidden' || t === 'button' || t === 'submit' || t === 'checkbox' || t === 'radio') continue;
                        if (el.disabled || el.readOnly) continue;
                        if (el.classList && (el.classList.contains('appar-msg-banner') || el.classList.contains('appar-msg-input-hidden'))) continue;
                        if (el.offsetWidth === 0 && el.offsetHeight === 0) continue;
                        var st = window.getComputedStyle(el);
                        if (st.display === 'none' || st.visibility === 'hidden') continue;
                        inputs.push(el);
                    }

                    var active = document.activeElement;
                    var idx = inputs.indexOf(active);
                    var nextEl = null;
                    if (idx >= 0 && idx + 1 < inputs.length) {
                        nextEl = inputs[idx + 1];
                    } else if (idx === -1) {
                        for (var j = 0; j < inputs.length; j++) {
                            if ((inputs[j].value || '').trim() === '') {
                                nextEl = inputs[j];
                                break;
                            }
                        }
                    }
                    if (nextEl) {
                        if (active && typeof active.blur === 'function') {
                            try { active.blur(); } catch (e1) {}
                        }
                        nextEl.focus({ preventScroll: true });
                        if (typeof nextEl.scrollIntoView === 'function') {
                            try { nextEl.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch (e2) { nextEl.scrollIntoView(false); }
                        }
                        if (typeof nextEl.setSelectionRange === 'function' && nextEl.value !== undefined) {
                            try {
                                var len = nextEl.value.length;
                                nextEl.setSelectionRange(len, len);
                            } catch (e3) {}
                        }
                        return 'moved';
                    }
                    return 'submit';
                } catch (err) {
                    return 'submit';
                }
            })();
            """.trimIndent()
        ) { result ->
            val cleanResult = result?.replace("\"", "").orEmpty()
            if (cleanResult == "moved") {
                activeWebView.requestFocus()
                activeWebView.postDelayed({ hideSoftKeyboard(activeWebView) }, 80L)
            } else {
                dispatchEnterToWebView()
            }
        }
    }

    private fun hideSoftKeyboard(view: View) {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: Exception) {}
    }

    private fun dispatchEnterToWebView() {
        activeWebView.requestFocus()
        activeWebView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        activeWebView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    private fun updateBackButton() {
        val currentUrl = activeWebView.url.orEmpty()
        val isSap = !isLoginOrSsoUrl(currentUrl) && currentUrl.contains("its", ignoreCase = true)
        val canBack = isSap || activeWebView.canGoBack()
        binding.btnVoltar.isEnabled = canBack
        binding.btnVoltar.alpha = if (canBack) 1.0f else 0.55f
        binding.btnF4.isEnabled = isSap
        binding.btnF4.alpha = if (isSap) 1.0f else 0.55f
        binding.btnF9.isEnabled = isSap
        binding.btnF9.alpha = if (isSap) 1.0f else 0.55f
    }

    private fun setStatus(textRes: Int, dotColorRes: Int) {
        binding.txtStatus.text = getString(textRes)
        binding.statusDot.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
    }

    private fun updateStatusAndNavigation() {
        updateBackButton()
        if (activeClient.mainFrameFailed) {
            activeClient.lastErrorMessage?.let { binding.errorText.text = it }
            binding.errorPanel.visibility = View.VISIBLE
            setStatus(R.string.status_load_failed, R.color.status_error)
        } else {
            binding.errorPanel.visibility = View.GONE
            if (isNetworkAvailable()) {
                setStatus(R.string.status_network_available, R.color.status_ok)
            } else {
                setStatus(R.string.status_no_network, R.color.status_error)
            }
        }
    }

    // --- SapWebViewClient.Listener Callbacks ---

    override fun onPageStarted(tabIndex: Int, url: String?) {
        if (!url.isNullOrEmpty()) {
            if (tabIndex == 1) currentUrlTab1 = url else currentUrlTab2 = url
        }
        val targetWebView = if (tabIndex == 1) binding.sapWebView1 else binding.sapWebView2
        applyDynamicZoom(targetWebView, url, injectViewport = false)

        if (isSamlRedirectUrl(url)) {
            if (handlePossibleSamlLoop(tabIndex, targetWebView)) {
                return
            }
        } else if (!isLoginOrSsoUrl(url) && url?.contains("its", ignoreCase = true) == true) {
            resetSamlLoopCounter(tabIndex)
        }

        if (tabIndex == activeTab) {
            binding.loadingIndicator.visibility = View.VISIBLE
            binding.errorPanel.visibility = View.GONE
            setStatus(R.string.status_loading, R.color.status_loading)
            updateBackButton()
        }
    }

    private fun isSamlRedirectUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.contains("/saml2") || lower.contains("samlrequest=")
    }

    private fun resetSamlLoopCounter(tabIndex: Int) {
        if (tabIndex == 1) {
            samlRedirectCountTab1 = 0
            samlWindowStartTab1 = 0L
        } else {
            samlRedirectCountTab2 = 0
            samlWindowStartTab2 = 0L
        }
    }

    private fun handlePossibleSamlLoop(tabIndex: Int, targetWebView: WebView): Boolean {
        val now = System.currentTimeMillis()
        val windowStart = if (tabIndex == 1) samlWindowStartTab1 else samlWindowStartTab2
        val count = if (now - windowStart > 10_000L) {
            if (tabIndex == 1) {
                samlWindowStartTab1 = now
                samlRedirectCountTab1 = 1
                1
            } else {
                samlWindowStartTab2 = now
                samlRedirectCountTab2 = 1
                1
            }
        } else {
            if (tabIndex == 1) ++samlRedirectCountTab1 else ++samlRedirectCountTab2
        }

        if (count < 4) return false

        resetSamlLoopCounter(tabIndex)
        targetWebView.stopLoading()
        tabCookieManager.clearHostCookies(UrlValidator.DEFAULT_SAP_URL)
        tabCookieManager.clearTabCookies(tabIndex)

        if (now - samlRecoveryTimestamp < 30_000L) {
            if (tabIndex == activeTab) {
                binding.loadingIndicator.visibility = View.GONE
                binding.errorPanel.visibility = View.VISIBLE
                binding.errorText.text =
                    "Loop de autenticação detectado no SAP. Toque em REABRIR SAP DO INÍCIO ou faça Logoff no menu."
                setStatus(R.string.status_load_failed, R.color.status_error)
            }
            return true
        }

        samlRecoveryTimestamp = now
        Toast.makeText(this, "Reiniciando sessão do SAP...", Toast.LENGTH_SHORT).show()
        targetWebView.loadUrl(UrlValidator.DEFAULT_SAP_URL)
        return true
    }

    override fun onPageFinished(tabIndex: Int, url: String?) {
        if (!isLoginOrSsoUrl(url) && url?.contains("its", ignoreCase = true) == true) {
            tabCookieManager.updateCookiesForTab(tabIndex, UrlValidator.DEFAULT_SAP_URL)
        }
        val targetWebView = if (tabIndex == 1) binding.sapWebView1 else binding.sapWebView2
        applyDynamicZoom(targetWebView, url)

        // Limpa o histórico assim que o usuário ingressa no SAP após a autenticação Microsoft/SAML
        // Isso impede que qualquer tentativa de "Voltar" caia de volta nas telas de login da Microsoft
        if (!isLoginOrSsoUrl(url) && url?.contains("its", ignoreCase = true) == true) {
            val history = targetWebView.copyBackForwardList()
            var hasLoginInHistory = false
            for (i in 0 until history.size) {
                val itemUrl = history.getItemAtIndex(i)?.url
                if (isLoginOrSsoUrl(itemUrl)) {
                    hasLoginInHistory = true
                    break
                }
            }
            if (hasLoginInHistory) {
                targetWebView.clearHistory()
            }
        }

        if (tabIndex == activeTab) {
            binding.loadingIndicator.visibility = View.GONE
            updateStatusAndNavigation()
        }
    }

    override fun onMainFrameError(tabIndex: Int, errorMessage: String) {
        if (tabIndex == activeTab) {
            binding.loadingIndicator.visibility = View.GONE
            binding.errorPanel.visibility = View.VISIBLE
            binding.errorText.text = errorMessage
            setStatus(R.string.status_load_failed, R.color.status_error)
        }
    }

    override fun onSslBypassed(tabIndex: Int) {
        if (tabIndex == activeTab) {
            binding.errorPanel.visibility = View.GONE
            setStatus(R.string.status_ssl_allowed, R.color.status_ok)
        }
    }

    override fun isNetworkAvailable(): Boolean {
        return NetworkUtils.isNetworkAvailable(this)
    }

    // --- Dynamic Zoom Management (100% on Login/SSO, Viewport + Balanced textZoom on SAP ITS Mobile) ---

    private fun resolveSapTextZoom(scalePercent: Int): Int = when {
        scalePercent <= 100 -> 100
        scalePercent <= 120 -> 105
        scalePercent <= 140 -> 110
        scalePercent <= 160 -> 120
        scalePercent <= 180 -> 130
        else -> 135
    }

    private fun resolveSapViewportMultiplier(scalePercent: Int): Double = when {
        scalePercent <= 85 -> 1.45
        scalePercent <= 100 -> 1.25
        scalePercent <= 120 -> 1.12
        scalePercent <= 140 -> 1.04
        else -> 1.0
    }

    private fun applyDynamicZoom(webView: WebView, url: String?, injectViewport: Boolean = true) {
        val isLogin = isLoginOrSsoUrl(url)
        val scalePercent = prefsRepository.textScale
        val targetTextZoom = if (isLogin) 100 else resolveSapTextZoom(scalePercent)
        webView.settings.loadWithOverviewMode = true
        webView.settings.useWideViewPort = true
        webView.setInitialScale(0)
        if (webView.settings.textZoom != targetTextZoom) {
            webView.settings.textZoom = targetTextZoom
        }

        val isSapScreen = !isLogin && url?.contains("its", ignoreCase = true) == true
        if (injectViewport && isSapScreen) {
            val multiplier = resolveSapViewportMultiplier(scalePercent)
            injectSapViewportFit(webView, multiplier)
        }
    }

    private fun injectSapViewportFit(webView: WebView, viewportMultiplier: Double) {
        val js = """
            (function() {
                try {
                    var form = document.getElementById('mobileform') || document.querySelector('form[name="mobileform"]');
                    var area = document.querySelector('.MobileUserArea') || document.querySelector('.MobileSubScreen') || form;
                    if (!area) return;

                    var contentW = window.__apparSapContentW;
                    if (!contentW || !isFinite(contentW) || contentW < 280 || contentW > 960) {
                        var areaRect = area.getBoundingClientRect();
                        var baseLeft = (areaRect && isFinite(areaRect.left) && areaRect.width > 0) ? areaRect.left : 0;
                        var maxRight = 0;

                        var nodes = area.querySelectorAll('input, button, select, textarea, a, .MobileButton, .MobileEdit, .MobileLabel, .MobileOutput, .MobileCheckBox, .MobileRadioButton');
                        for (var i = 0; i < nodes.length; i++) {
                            var el = nodes[i];
                            var t = (el.getAttribute('type') || '').toLowerCase();
                            if (t === 'hidden') continue;
                            var r = el.getBoundingClientRect();
                            if (!r || r.width <= 0 || r.height <= 0) continue;
                            var tag = el.tagName;
                            if (tag !== 'INPUT' && tag !== 'BUTTON' && tag !== 'SELECT' && tag !== 'TEXTAREA' && areaRect && areaRect.width > 0 && r.width >= areaRect.width - 2) {
                                continue;
                            }
                            var rightEdge = r.right - baseLeft;
                            if (rightEdge > maxRight) maxRight = rightEdge;
                        }

                        var cua = document.querySelector('.MobileCuaArea');
                        if (cua) {
                            var cuaRect = cua.getBoundingClientRect();
                            var cuaLeft = (cuaRect && isFinite(cuaRect.left)) ? cuaRect.left : 0;
                            var cuaNodes = cua.querySelectorAll('input, button, img, span, a');
                            for (var j = 0; j < cuaNodes.length; j++) {
                                var ce = cuaNodes[j];
                                var cr = ce.getBoundingClientRect();
                                if (!cr || cr.width <= 0 || cr.height <= 0) continue;
                                if (cuaRect && cuaRect.width > 0 && cr.width >= cuaRect.width - 2 && ce.tagName !== 'INPUT' && ce.tagName !== 'BUTTON') {
                                    continue;
                                }
                                var cRight = cr.right - cuaLeft;
                                if (cRight > maxRight && cRight < 900) maxRight = cRight;
                            }
                        }

                        contentW = (maxRight >= 280 && maxRight <= 960) ? maxRight : 538;
                        window.__apparSapContentW = contentW;
                    }

                    var fitWidth = Math.ceil(contentW + 6);
                    var viewportWidth = Math.round(fitWidth * $viewportMultiplier);
                    if (viewportWidth < 320) viewportWidth = 320;
                    if (viewportWidth > 980) viewportWidth = 980;

                    var targetContent = 'width=' + viewportWidth;
                    var existing = document.querySelectorAll('meta[name="viewport"]');
                    if (existing.length === 1 && existing[0].getAttribute('content') === targetContent) {
                        return;
                    }
                    for (var k = 0; k < existing.length; k++) {
                        existing[k].parentNode.removeChild(existing[k]);
                    }
                    var head = document.head || document.getElementsByTagName('head')[0] || document.documentElement;
                    var meta = document.createElement('meta');
                    meta.name = 'viewport';
                    meta.content = targetContent;
                    head.appendChild(meta);
                    window.scrollTo(0, 0);
                } catch (e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun isLoginOrSsoUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return lower.contains("login.microsoftonline") ||
                lower.contains("login.microsoft") ||
                lower.contains("login.live.com") ||
                lower.contains("microsoft") ||
                lower.contains("msft") ||
                lower.contains("saml2") ||
                lower.contains("adfs") ||
                lower.contains("/sso/") ||
                lower.contains("oauth") ||
                lower.contains("signin")
    }

    // --- AppDialogs.MenuCallback Callbacks ---

    override fun onReload() {
        reload()
    }

    override fun onChangeScale() {
        appDialogs.showScaleChooser(prefsRepository.textScale) { newScale ->
            prefsRepository.textScale = newScale
            applyDynamicZoom(binding.sapWebView1, binding.sapWebView1.url ?: currentUrlTab1)
            applyDynamicZoom(binding.sapWebView2, binding.sapWebView2.url ?: currentUrlTab2)
        }
    }

    override fun onToggleF9(enabled: Boolean) {
        prefsRepository.showF9Button = enabled
        updateF9ButtonVisibility()
    }

    override fun onReturnToStart() {
        appDialogs.showReturnToStartConfirmation {
            restartSapFromBeginning()
        }
    }

    override fun onCheckUpdates() {
        appUpdateManager.checkForUpdates(manualCheck = true)
    }

    override fun onShowAbout() {
        appDialogs.showAboutDialog(
            appUpdateManager.getCurrentVersionName(),
            appUpdateManager.getCurrentVersionCode()
        )
    }

    override fun onLogoffRequested() {
        appDialogs.showLogoffConfirmation {
            setStatus(R.string.status_logging_off, R.color.status_loading)
            tabCookieManager.clearTabCookies(1)
            tabCookieManager.clearTabCookies(2)
            sessionManager.performLogoff(activeWebView) {
                activeClient.clearHistoryPending = true
                if (activeTab == 1) {
                    currentUrlTab1 = UrlValidator.DEFAULT_SAP_URL
                } else {
                    currentUrlTab2 = UrlValidator.DEFAULT_SAP_URL
                }
                binding.errorPanel.visibility = View.GONE
            }
        }
    }

    // --- Activity Lifecycle ---

    override fun onResume() {
        super.onResume()
        appUpdateManager.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val wv1Bundle = Bundle()
        binding.sapWebView1.saveState(wv1Bundle)
        outState.putBundle(KEY_WEBVIEW1_STATE, wv1Bundle)
        if (tab2Loaded) {
            val wv2Bundle = Bundle()
            binding.sapWebView2.saveState(wv2Bundle)
            outState.putBundle(KEY_WEBVIEW2_STATE, wv2Bundle)
        }
        outState.putInt(KEY_ACTIVE_TAB, activeTab)
        outState.putBoolean(KEY_TAB2_LOADED, tab2Loaded)
        outState.putString(KEY_URL_TAB1, currentUrlTab1)
        outState.putString(KEY_URL_TAB2, currentUrlTab2)
        outState.putBoolean(KEY_TAB1_FAILED, clientTab1.mainFrameFailed)
        outState.putString(KEY_TAB1_ERR_MSG, clientTab1.lastErrorMessage)
        outState.putBoolean(KEY_TAB2_FAILED, clientTab2.mainFrameFailed)
        outState.putString(KEY_TAB2_ERR_MSG, clientTab2.lastErrorMessage)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        tabCookieManager.saveActiveTabCookies(UrlValidator.DEFAULT_SAP_URL)
        CookieManager.getInstance().flush()
        listOf(binding.sapWebView1, binding.sapWebView2).forEach { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "activeTab"
        private const val KEY_TAB2_LOADED = "tab2Loaded"
        private const val KEY_URL_TAB1 = "urlTab1"
        private const val KEY_URL_TAB2 = "urlTab2"
        private const val KEY_WEBVIEW1_STATE = "webview1State"
        private const val KEY_WEBVIEW2_STATE = "webview2State"
        private const val KEY_TAB1_FAILED = "tab1Failed"
        private const val KEY_TAB1_ERR_MSG = "tab1ErrMsg"
        private const val KEY_TAB2_FAILED = "tab2Failed"
        private const val KEY_TAB2_ERR_MSG = "tab2ErrMsg"
        private val sharedTabCookieManager = TabCookieManager()
    }
}



//commit numero 5 mil
//voltar versão antiga 01/12/26
// 46991290539 ou erickwrld em caso de bugs
//