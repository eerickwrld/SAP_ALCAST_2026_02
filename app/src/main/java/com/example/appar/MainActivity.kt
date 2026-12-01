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
        val initialScale1 = if (isLoginOrSsoUrl(currentUrlTab1)) 100 else prefsRepository.textScale
        sessionManager.configureDefaults(binding.sapWebView1, initialScale1)
        binding.sapWebView1.webViewClient = clientTab1

        val initialScale2 = if (isLoginOrSsoUrl(currentUrlTab2)) 100 else prefsRepository.textScale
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
        if (targetWebView.settings.textZoom != 100) {
            targetWebView.settings.textZoom = 100
        }
        val isSap = !isLoginOrSsoUrl(url) && url?.contains("its", ignoreCase = true) == true
        if (isSap) {
            targetWebView.settings.loadWithOverviewMode = false
            targetWebView.setInitialScale(100)
        } else {
            targetWebView.settings.loadWithOverviewMode = true
            targetWebView.setInitialScale(0)
        }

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

    // --- Dynamic Zoom & Velocity-Style Centering ---

    private fun applyDynamicZoom(webView: WebView, url: String?) {
        // Mantém textZoom em 100 para não distorcer as proporções em 'em' do SAP;
        // nas telas do SAP, a escala e centralização são feitas via viewport + CSS responsivo.
        if (webView.settings.textZoom != 100) {
            webView.settings.textZoom = 100
        }
        val isSap = !isLoginOrSsoUrl(url) && url?.contains("its", ignoreCase = true) == true
        if (isSap) {
            webView.settings.loadWithOverviewMode = false
            webView.setInitialScale(100)
            applySapVelocityLayout(webView, prefsRepository.textScale)
        } else {
            webView.settings.loadWithOverviewMode = true
            webView.setInitialScale(0)
        }
    }

    private fun applySapVelocityLayout(webView: WebView, scalePercent: Int) {
        val baseFontPx = (14.0 + (scalePercent - 100) * 0.075).coerceIn(12.5, 24.0)
        val baseFontCss = String.format(java.util.Locale.US, "%.1f", baseFontPx)
        val script = """
            (function() {
                try {
                    var form = document.getElementById('mobileform') || document.querySelector('form[name="mobileform"]');
                    if (!form || !document.body) return;

                    var vp = document.querySelector('meta[name="viewport"]');
                    if (!vp) {
                        vp = document.createElement('meta');
                        vp.name = 'viewport';
                        document.head.appendChild(vp);
                    }
                    vp.content = 'width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no';

                    // Limpeza idempotente de elementos gerados anteriormente
                    var oldRestored = form.querySelectorAll('.appar-restored-fkeys, .appar-msg-mirror');
                    for (var o = 0; o < oldRestored.length; o++) {
                        if (oldRestored[o].parentNode) oldRestored[o].parentNode.removeChild(oldRestored[o]);
                    }
                    var hiddenMsgInputs = form.querySelectorAll('.appar-msg-input-hidden');
                    for (var h = 0; h < hiddenMsgInputs.length; h++) {
                        hiddenMsgInputs[h].classList.remove('appar-msg-input-hidden');
                    }

                    // Remove spans espaçadores invisíveis e linhas vazias do SAP ITS para liberar toda a largura
                    var area = form.querySelector('.MobileUserArea, .MobileSubScreen') || form;
                    var spans = area.querySelectorAll('span');
                    for (var i = 0; i < spans.length; i++) {
                        var sp = spans[i];
                        if (sp.classList.contains('MobileLabel') || sp.classList.contains('MobileEdit')) continue;
                        var txt = (sp.textContent || '').replace(/\u00a0/g, '').trim();
                        if (sp.children.length === 0 && txt === '' && (sp.style.height === '1px' || sp.style.marginLeft)) {
                            sp.classList.add('appar-hidden-spacer');
                        }
                    }

                    // Normaliza &nbsp; nos botões SAP (permitindo quebra de linha) e marca botões de paginação (v / ^)
                    var areaBtns = area.querySelectorAll('input[type="button"], input[type="submit"], button:not(.appar-clear-btn), input.MobileButton');
                    var deposBtn = null;
                    var listaBtn = null;
                    for (var b = 0; b < areaBtns.length; b++) {
                        var btnEl = areaBtns[b];
                        btnEl.classList.remove('appar-pager-btn');
                        if (btnEl.tagName === 'INPUT' && typeof btnEl.value === 'string' && btnEl.value.indexOf('\u00a0') !== -1) {
                            btnEl.value = btnEl.value.replace(/\u00a0+/g, ' ').replace(/\s+/g, ' ').trim();
                        }
                        var btnLabel = (btnEl.value || btnEl.innerText || '').replace(/\u00a0/g, ' ').replace(/\s+/g, ' ').trim();
                        var lowLabel = btnLabel.toLowerCase();
                        var btnName = (btnEl.name || '').toLowerCase();
                        if (/pg(dn|up)/.test(btnName) || /^(v|\^|pgdn|pgup)$/.test(lowLabel)) {
                            btnEl.classList.add('appar-pager-btn');
                        }
                        if (lowLabel.indexOf('f1') === 0 && lowLabel.indexOf('depos') !== -1) {
                            deposBtn = { fkey: 1, label: btnLabel };
                        } else if (lowLabel.indexOf('f2') === 0 && lowLabel.indexOf('lista') !== -1) {
                            listaBtn = { fkey: 2, label: btnLabel };
                        }
                    }

                    // Destaca mensagens semânticas do SAP (E: erro, W: aviso, S: sucesso, I: info) ANTES do clear-btn
                    // e cria espelho quebrável para <input readonly/disabled> para nunca truncar mensagens longas
                    var msgNode = null;
                    var allMsgNodes = area.querySelectorAll('input[type="text"], input.MobileEdit, input.MobileEditDisabled, span, div');
                    for (var mn = 0; mn < allMsgNodes.length; mn++) {
                        var elMsg = allMsgNodes[mn];
                        if (elMsg.classList && (elMsg.classList.contains('appar-clear-btn') || elMsg.classList.contains('appar-input-wrap') || elMsg.classList.contains('appar-msg-mirror'))) continue;
                        if (elMsg.tagName !== 'INPUT' && elMsg.children.length > 0) continue;
                        elMsg.classList.remove('appar-msg-banner', 'appar-msg-error', 'appar-msg-warn', 'appar-msg-success', 'appar-msg-info');
                        var rawMsg = (elMsg.value !== undefined && elMsg.value !== '' ? elMsg.value : elMsg.textContent || '').replace(/\u00a0/g, ' ').replace(/\s+/g, ' ').trim();
                        var msgTypeClass = null;
                        if (/^E:\s+\S/.test(rawMsg)) {
                            msgTypeClass = 'appar-msg-error';
                        } else if (/^W:\s+\S/.test(rawMsg)) {
                            msgTypeClass = 'appar-msg-warn';
                        } else if (/^S:\s+\S/.test(rawMsg)) {
                            msgTypeClass = 'appar-msg-success';
                        } else if (/^I:\s+\S/.test(rawMsg)) {
                            msgTypeClass = 'appar-msg-info';
                        }
                        if (msgTypeClass) {
                            if (!msgNode) msgNode = elMsg;
                            elMsg.classList.add('appar-msg-banner', msgTypeClass);
                            if (elMsg.tagName === 'INPUT' && (elMsg.readOnly || elMsg.disabled)) {
                                var mirror = document.createElement('div');
                                mirror.className = 'appar-msg-mirror appar-msg-banner ' + msgTypeClass;
                                mirror.setAttribute('role', 'alert');
                                mirror.textContent = rawMsg;
                                if (elMsg.parentNode) {
                                    elMsg.parentNode.insertBefore(mirror, elMsg.nextSibling);
                                }
                                elMsg.classList.add('appar-msg-input-hidden');
                            }
                        }
                    }

                    // Preserva F1 DePos / F2 Lista mesmo se outro botão (ex.: F7 Voltar) permanecer na tela de mensagem
                    var isMenuScreen = !!area.querySelector('input[name*="-menu1"]');
                    try {
                        if (deposBtn || listaBtn) {
                            var savedList = [];
                            if (deposBtn) savedList.push(deposBtn);
                            if (listaBtn) savedList.push(listaBtn);
                            window.sessionStorage.setItem('appar_saved_fkeys', JSON.stringify(savedList));
                            window.sessionStorage.setItem('appar_saved_fkeys_active', '1');
                        } else if (
                            window.sessionStorage.getItem('appar_saved_fkeys_active') === '1' &&
                            msgNode &&
                            !isMenuScreen
                        ) {
                            var restored = JSON.parse(window.sessionStorage.getItem('appar_saved_fkeys') || '[]');
                            if (restored.length > 0) {
                                var fkeyRow = document.createElement('div');
                                fkeyRow.className = 'MobileRow appar-restored-fkeys ' + (restored.length === 1 ? 'appar-single-btn-row' : 'appar-multi-btn-row');
                                for (var rf = 0; rf < restored.length; rf++) {
                                    (function(item) {
                                        var rb = document.createElement('input');
                                        rb.type = 'button';
                                        rb.className = 'MobileButton appar-restored-fkey-btn';
                                        rb.value = item.label;
                                        rb.addEventListener('click', function() {
                                            if (typeof setFKey === 'function') {
                                                setFKey(item.fkey);
                                            } else if (typeof setOkCode === 'function') {
                                                setOkCode('F' + item.fkey);
                                            }
                                        });
                                        fkeyRow.appendChild(rb);
                                    })(restored[rf]);
                                }
                                var msgRow = msgNode.closest ? msgNode.closest('.MobileRow') : null;
                                if (msgRow && msgRow.parentNode) {
                                    msgRow.parentNode.insertBefore(fkeyRow, msgRow);
                                } else {
                                    area.appendChild(fkeyRow);
                                }
                            }
                        } else if (!msgNode) {
                            window.sessionStorage.removeItem('appar_saved_fkeys_active');
                        }
                    } catch (storageErr) {}

                    var rows = area.querySelectorAll('.MobileRow');
                    for (var r = 0; r < rows.length; r++) {
                        var row = rows[r];
                        row.classList.remove('appar-empty-row', 'appar-single-btn-row', 'appar-multi-btn-row', 'appar-multi-field-row');
                        var hasWidget = !!row.querySelector('input:not([type="hidden"]), select, textarea, button:not(.appar-clear-btn), a, img, table, .appar-msg-mirror');
                        var rowTxt = (row.textContent || '').replace(/\u00a0/g, '').trim();
                        if (!hasWidget && rowTxt === '') {
                            row.classList.add('appar-empty-row');
                            continue;
                        }
                        var rowBtns = row.querySelectorAll('input[type="button"], input[type="submit"], button:not(.appar-clear-btn), input.MobileButton');
                        var rowInputs = row.querySelectorAll('input[type="text"]:not(.appar-msg-banner), input[type="password"], input[type="number"], input.MobileEdit:not(.appar-msg-banner), input.MobileEditDisabled:not(.appar-msg-banner), select, textarea');
                        var rowLabels = row.querySelectorAll('.MobileLabel, label');
                        var hasInput = rowInputs.length > 0;
                        if (hasInput && (rowInputs.length >= 2 || rowLabels.length >= 2)) {
                            row.classList.add('appar-multi-field-row');
                        }
                        if (!hasInput && rowBtns.length === 1) {
                            row.classList.add('appar-single-btn-row');
                        } else if (!hasInput && rowBtns.length > 1) {
                            row.classList.add('appar-multi-btn-row');
                        }
                    }

                    // Botão rápido de limpar (✕) dentro de campos de texto editáveis (excluindo banners)
                    var editableInputs = area.querySelectorAll('input.MobileEdit, input[type="text"], input[type="number"], input[type="search"]');
                    for (var ei = 0; ei < editableInputs.length; ei++) {
                        (function(inp) {
                            var inpType = (inp.getAttribute('type') || 'text').toLowerCase();
                            if (inpType === 'hidden' || inpType === 'button' || inpType === 'submit' || inpType === 'checkbox' || inpType === 'radio') return;
                            if (inp.readOnly || inp.disabled) return;
                            if (inp.classList && (inp.classList.contains('appar-msg-banner') || inp.classList.contains('appar-msg-input-hidden'))) return;
                            if (inp.offsetWidth === 0 && inp.offsetHeight === 0) return;

                            var wrap = inp.parentNode;
                            if (!wrap || !wrap.classList || !wrap.classList.contains('appar-input-wrap')) {
                                var wasFocused = (document.activeElement === inp);
                                wrap = document.createElement('span');
                                wrap.className = 'appar-input-wrap';
                                inp.parentNode.insertBefore(wrap, inp);
                                wrap.appendChild(inp);

                                var clearBtn = document.createElement('button');
                                clearBtn.type = 'button';
                                clearBtn.className = 'appar-clear-btn';
                                clearBtn.setAttribute('aria-label', 'Limpar campo');
                                clearBtn.tabIndex = -1;
                                clearBtn.textContent = '\u00D7';
                                wrap.appendChild(clearBtn);

                                var syncClearState = function() {
                                    if ((inp.value || '').length > 0 && !inp.readOnly && !inp.disabled) {
                                        wrap.classList.add('has-value');
                                    } else {
                                        wrap.classList.remove('has-value');
                                    }
                                };

                                clearBtn.addEventListener('mousedown', function(ev) {
                                    ev.preventDefault();
                                });
                                clearBtn.addEventListener('click', function(ev) {
                                    ev.preventDefault();
                                    ev.stopPropagation();
                                    inp.value = '';
                                    syncClearState();
                                    try {
                                        inp.dispatchEvent(new Event('input', { bubbles: true }));
                                        inp.dispatchEvent(new Event('change', { bubbles: true }));
                                    } catch (e2) {}
                                    inp.focus({ preventScroll: true });
                                });

                                inp.addEventListener('input', syncClearState);
                                inp.addEventListener('change', syncClearState);
                                inp.addEventListener('focus', syncClearState);
                                inp.addEventListener('blur', syncClearState);
                                if (wasFocused) {
                                    inp.focus({ preventScroll: true });
                                }
                            }

                            if ((inp.value || '').length > 0) {
                                wrap.classList.add('has-value');
                            } else {
                                wrap.classList.remove('has-value');
                            }
                        })(editableInputs[ei]);
                    }

                    var styleId = 'appar-velocity-style';
                    var st = document.getElementById(styleId);
                    if (!st) {
                        st = document.createElement('style');
                        st.id = styleId;
                        document.head.appendChild(st);
                    }
                    st.textContent =
                        'html { margin: 0 !important; padding: 0 !important; width: 100% !important; min-height: 100% !important; background-color: #F2F5F9 !important; }' +
                        'body.MobileBody { margin: 0 !important; padding: 8px !important; box-sizing: border-box !important; width: 100% !important; min-height: 100vh !important; display: flex !important; flex-direction: column !important; align-items: stretch !important; background-color: #F2F5F9 !important; overflow-x: hidden !important; overflow-y: auto !important; }' +
                        'form#mobileform { display: block !important; width: 100% !important; max-width: 100% !important; box-sizing: border-box !important; margin: auto 0 !important; padding: 14px !important; font-size: ${baseFontCss}px !important; background-color: #FFFFFF !important; border: 1px solid #CFD9E3 !important; border-radius: 18px !important; box-shadow: 0 2px 12px rgba(16, 24, 32, 0.08) !important; overflow-x: hidden !important; }' +
                        'form#mobileform table.MobileCuaArea { width: 100% !important; margin-bottom: 14px !important; background-color: #19232D !important; border: 1px solid #2B3846 !important; border-radius: 12px !important; overflow: hidden !important; border-collapse: separate !important; border-spacing: 0 !important; }' +
                        'form#mobileform table.MobileCuaArea tr, form#mobileform table.MobileCuaArea td { background-color: transparent !important; color: #FFFFFF !important; font-size: 1em !important; }' +
                        'form#mobileform table.MobileCuaArea td { padding: 8px 12px !important; }' +
                        'form#mobileform table.MobileCuaArea span, form#mobileform table.MobileCuaArea font, form#mobileform table.MobileCuaArea b, form#mobileform table.MobileCuaArea div { color: #FFFFFF !important; font-weight: 700 !important; background-color: transparent !important; }' +
                        'form#mobileform table.MobileCuaArea td:nth-child(2) > * { display: none !important; }' +
                        'form#mobileform table.MobileCuaArea td:nth-child(2) { text-align: right !important; vertical-align: middle !important; }' +
                        'form#mobileform table.MobileCuaArea td:nth-child(2)::after { content: "RF • EWM"; display: inline-block; padding: 2px 8px; border-radius: 6px; background-color: #24303C; border: 1px solid #3B4B5B; color: #C6EF45; font-size: 0.72em; font-weight: 700; letter-spacing: 0.04em; }' +
                        'form#mobileform table.MobileCuaArea tr:first-child td:first-child { border-top-left-radius: 12px !important; border-bottom-left-radius: 12px !important; }' +
                        'form#mobileform table.MobileCuaArea tr:first-child td:last-child { border-top-right-radius: 12px !important; border-bottom-right-radius: 12px !important; }' +
                        'form#mobileform .MobileUserArea, form#mobileform .MobileSubScreen { width: 100% !important; max-width: 100% !important; height: auto !important; min-height: 0 !important; box-sizing: border-box !important; white-space: normal !important; overflow-x: hidden !important; }' +
                        'form#mobileform .MobileRow { display: flex !important; flex-wrap: wrap !important; align-items: center !important; gap: 8px !important; width: 100% !important; min-height: 0 !important; margin: 0 0 10px 0 !important; padding: 0 !important; white-space: normal !important; box-sizing: border-box !important; }' +
                        'form#mobileform .MobileRow:last-child { margin-bottom: 0 !important; }' +
                        'form#mobileform .appar-hidden-spacer, form#mobileform .MobileRow.appar-empty-row, form#mobileform .appar-msg-input-hidden { display: none !important; margin: 0 !important; padding: 0 !important; height: 0 !important; }' +
                        'form#mobileform .MobileUserArea .MobileLabel, form#mobileform .MobileSubScreen .MobileLabel, form#mobileform .MobileUserArea label, form#mobileform .MobileSubScreen label { width: auto !important; max-width: 100% !important; min-width: 4.8em !important; font-size: 0.94em !important; line-height: 1.3 !important; white-space: normal !important; word-break: break-word !important; color: #475A6E !important; font-weight: 600 !important; box-sizing: border-box !important; }' +
                        'form#mobileform .MobileUserArea .MobileHeader, form#mobileform .MobileSubScreen .MobileHeader, form#mobileform .MobileUserArea .MobileMsg, form#mobileform .MobileSubScreen .MobileMsg { width: auto !important; max-width: 100% !important; min-width: 4.8em !important; font-size: 1.02em !important; line-height: 1.3 !important; white-space: normal !important; word-break: break-word !important; color: #101820 !important; font-weight: 700 !important; box-sizing: border-box !important; }' +
                        'form#mobileform .MobileRow > span.MobileLabel:only-child { flex: 1 1 100% !important; }' +
                        'form#mobileform .appar-input-wrap { position: relative !important; display: flex !important; align-items: center !important; flex: 1 1 110px !important; min-width: 64px !important; max-width: 100% !important; box-sizing: border-box !important; }' +
                        'form#mobileform .MobileUserArea input.MobileEdit, form#mobileform .MobileSubScreen input.MobileEdit, form#mobileform .MobileUserArea input.MobileEditDisabled, form#mobileform .MobileSubScreen input.MobileEditDisabled, form#mobileform .MobileUserArea input[type="text"], form#mobileform .MobileSubScreen input[type="text"], form#mobileform .MobileUserArea input[type="password"], form#mobileform .MobileSubScreen input[type="password"], form#mobileform .MobileUserArea input[type="number"], form#mobileform .MobileSubScreen input[type="number"], form#mobileform .MobileUserArea select, form#mobileform .MobileSubScreen select, form#mobileform .MobileUserArea textarea, form#mobileform .MobileSubScreen textarea { flex: 1 1 110px !important; width: auto !important; min-width: 64px !important; max-width: 100% !important; min-height: 46px !important; height: auto !important; padding: 8px 14px !important; font-size: 1em !important; font-weight: 600 !important; line-height: 1.3 !important; box-sizing: border-box !important; border: 1.5px solid #CFD9E3 !important; border-radius: 14px !important; background-color: #F8FAFC !important; color: #101820 !important; }' +
                        'form#mobileform .MobileUserArea .appar-input-wrap input, form#mobileform .MobileSubScreen .appar-input-wrap input, form#mobileform .appar-input-wrap input.MobileEdit { flex: 1 1 auto !important; width: 100% !important; min-width: 0 !important; padding: 8px 42px 8px 14px !important; }' +
                        'form#mobileform .MobileRow.appar-multi-field-row .MobileLabel, form#mobileform .MobileRow.appar-multi-field-row label { min-width: 0 !important; flex: 0 0 auto !important; }' +
                        'form#mobileform .MobileRow.appar-multi-field-row .appar-input-wrap, form#mobileform .MobileRow.appar-multi-field-row input.MobileEdit, form#mobileform .MobileRow.appar-multi-field-row input.MobileEditDisabled, form#mobileform .MobileRow.appar-multi-field-row input[type="text"] { flex: 1 1 72px !important; min-width: 56px !important; }' +
                        'form#mobileform .appar-clear-btn { position: absolute !important; right: 8px !important; top: 50% !important; transform: translateY(-50%) !important; width: 28px !important; height: 28px !important; min-width: 28px !important; min-height: 28px !important; padding: 0 !important; margin: 0 !important; border: none !important; border-radius: 50% !important; background: #DCE4EC !important; color: #263747 !important; font-size: 17px !important; font-weight: 700 !important; line-height: 1 !important; display: none !important; align-items: center !important; justify-content: center !important; cursor: pointer !important; box-shadow: none !important; }' +
                        'form#mobileform .appar-input-wrap.has-value .appar-clear-btn { display: flex !important; }' +
                        'form#mobileform .appar-clear-btn:active { background: #C4D1DE !important; transform: translateY(-50%) scale(0.92) !important; }' +
                        'form#mobileform .MobileUserArea input:focus, form#mobileform .MobileSubScreen input:focus, form#mobileform .MobileUserArea select:focus, form#mobileform .MobileSubScreen select:focus, form#mobileform .MobileUserArea textarea:focus, form#mobileform .MobileSubScreen textarea:focus { background-color: #FFFFFF !important; border-color: #23884A !important; box-shadow: 0 0 0 3px rgba(198, 239, 69, 0.35) !important; outline: none !important; }' +
                        'form#mobileform .MobileUserArea input[readonly], form#mobileform .MobileSubScreen input[readonly], form#mobileform .MobileUserArea input[disabled], form#mobileform .MobileSubScreen input[disabled] { background-color: #EEF3F7 !important; border-color: #CFD9E3 !important; color: #263747 !important; }' +
                        'form#mobileform .appar-msg-banner, form#mobileform .MobileUserArea input.appar-msg-banner:not(.appar-msg-input-hidden), form#mobileform .MobileSubScreen input.appar-msg-banner:not(.appar-msg-input-hidden) { display: block !important; width: 100% !important; flex: 1 1 100% !important; box-sizing: border-box !important; border-radius: 12px !important; padding: 10px 12px !important; font-weight: 700 !important; white-space: normal !important; word-break: break-word !important; overflow-wrap: break-word !important; height: auto !important; min-height: 44px !important; line-height: 1.35 !important; }' +
                        'form#mobileform .MobileUserArea input.appar-msg-input-hidden, form#mobileform .MobileSubScreen input.appar-msg-input-hidden, form#mobileform .appar-msg-input-hidden { display: none !important; margin: 0 !important; padding: 0 !important; height: 0 !important; min-height: 0 !important; border: none !important; }' +
                        'form#mobileform .appar-msg-error, form#mobileform .MobileUserArea input.appar-msg-error, form#mobileform .MobileSubScreen input.appar-msg-error { background-color: #FEF2F2 !important; border: 1.5px solid #EF4444 !important; color: #991B1B !important; }' +
                        'form#mobileform .appar-msg-warn, form#mobileform .MobileUserArea input.appar-msg-warn, form#mobileform .MobileSubScreen input.appar-msg-warn { background-color: #FFFBEB !important; border: 1.5px solid #F59E0B !important; color: #92400E !important; }' +
                        'form#mobileform .appar-msg-success, form#mobileform .MobileUserArea input.appar-msg-success, form#mobileform .MobileSubScreen input.appar-msg-success { background-color: #F0FDF4 !important; border: 1.5px solid #22C55E !important; color: #166534 !important; }' +
                        'form#mobileform .appar-msg-info, form#mobileform .MobileUserArea input.appar-msg-info, form#mobileform .MobileSubScreen input.appar-msg-info { background-color: #EFF6FF !important; border: 1.5px solid #3B82F6 !important; color: #1E40AF !important; }' +
                        'form#mobileform .MobileUserArea input.MobileButton, form#mobileform .MobileSubScreen input.MobileButton, form#mobileform .MobileUserArea input[type="button"], form#mobileform .MobileSubScreen input[type="button"], form#mobileform .MobileUserArea input[type="submit"], form#mobileform .MobileSubScreen input[type="submit"], form#mobileform .MobileUserArea button:not(.appar-clear-btn), form#mobileform .MobileSubScreen button:not(.appar-clear-btn) { flex: 1 1 42% !important; width: auto !important; max-width: 100% !important; min-height: 48px !important; height: auto !important; padding: 12px 14px !important; font-size: 1em !important; font-weight: 700 !important; line-height: 1.25 !important; white-space: normal !important; word-break: break-word !important; overflow-wrap: break-word !important; box-sizing: border-box !important; background: #F4F7FA !important; background-image: none !important; color: #19232D !important; border: 1.5px solid #CFD9E3 !important; border-radius: 12px !important; box-shadow: 0 1px 3px rgba(16, 24, 32, 0.06) !important; transition: transform 0.08s ease, background-color 0.12s ease, border-color 0.12s ease !important; }' +
                        'form#mobileform .MobileUserArea input.MobileButton:active, form#mobileform .MobileSubScreen input.MobileButton:active, form#mobileform .MobileUserArea input[type="button"]:active, form#mobileform .MobileSubScreen input[type="button"]:active, form#mobileform .MobileUserArea input[type="submit"]:active, form#mobileform .MobileSubScreen input[type="submit"]:active, form#mobileform .MobileUserArea button:not(.appar-clear-btn):active, form#mobileform .MobileSubScreen button:not(.appar-clear-btn):active { background: #E2ECF5 !important; border-color: #23884A !important; transform: scale(0.98) !important; }' +
                        'form#mobileform .appar-single-btn-row input.MobileButton, form#mobileform .appar-single-btn-row input[type="button"], form#mobileform .appar-single-btn-row input[type="submit"], form#mobileform .appar-single-btn-row button:not(.appar-clear-btn) { flex: 1 1 100% !important; width: 100% !important; text-align: left !important; }' +
                        'form#mobileform .appar-multi-btn-row input.MobileButton, form#mobileform .appar-multi-btn-row input[type="button"], form#mobileform .appar-multi-btn-row input[type="submit"], form#mobileform .appar-multi-btn-row button:not(.appar-clear-btn) { flex: 1 1 42% !important; text-align: center !important; }' +
                        'form#mobileform .MobileUserArea input.appar-pager-btn, form#mobileform .MobileSubScreen input.appar-pager-btn { flex: 0 0 54px !important; width: 54px !important; min-width: 54px !important; max-width: 54px !important; padding: 10px 0 !important; text-align: center !important; }' +
                        'form#mobileform table:not(.MobileCuaArea) { width: 100% !important; max-width: 100% !important; border-collapse: separate !important; border-spacing: 0 !important; border: 1px solid #CFD9E3 !important; border-radius: 12px !important; overflow: hidden !important; background-color: #FFFFFF !important; }' +
                        'form#mobileform table:not(.MobileCuaArea) th { font-size: 0.9em !important; padding: 8px !important; background-color: #EEF3F7 !important; color: #19232D !important; font-weight: 700 !important; border-bottom: 1.5px solid #CFD9E3 !important; text-align: left !important; }' +
                        'form#mobileform table:not(.MobileCuaArea) td { font-size: 0.92em !important; padding: 8px !important; border-bottom: 1px solid #E2E8F0 !important; color: #101820 !important; }' +
                        'form#mobileform table:not(.MobileCuaArea) tr:nth-child(even) td { background-color: #F8FAFC !important; }' +
                        'form#mobileform table:not(.MobileCuaArea) tr:last-child td { border-bottom: none !important; }';

                    form.style.zoom = '1';
                } catch(e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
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