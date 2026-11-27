# AGENTS.md — Especificação do Projeto AppAR (SAP ALCAST) para Orquestração por IAs (Antigravity)

> **Propósito deste documento:** Servir como fonte única de verdade (*Single Source of Truth*) para agentes de IA e orquestradores no **Antigravity** entenderem, evoluírem, testarem e publicarem o aplicativo **AppAR (SAP ALCAST)** com segurança, sem quebrar regras críticas de produção no chão de fábrica.

---

## 1. Identidade e Regras de Comunicação

- **Nome do Projeto:** AppAR / SAP ALCAST Mobile
- **Application ID:** `com.example.appar`
- **Versão Atual:** `4.0 • Manhattan` (`versionCode = 14`)
- **Domínio de Negócio:** Cliente Android corporativo para **SAP S/4HANA EWM / ITS Mobile (`/SCWM/RFUI`)** usado em coletores de dados industriais (com leitor físico de código de barras) e smartphones Android na **Alcast do Brasil**.
- **Idioma obrigatório:** Toda comunicação com o usuário, textos de UI, diálogos, mensagens de erro e notas de release devem ser escritos em **Português do Brasil (pt-BR)**.

---

## 2. Stack Técnica e Ambiente de Build

| Camada | Tecnologia / Configuração |
| :--- | :--- |
| **Linguagem** | Kotlin `2.0.21` (JVM Target 11) |
| **UI Framework** | **Android Views (XML) + ViewBinding + Material Design 3** (`material:1.12.0`). **NÃO usa Jetpack Compose.** |
| **Android SDK** | `minSdk = 24`, `compileSdk = 35`, `targetSdk = 35` |
| **Build System** | Gradle com AGP `8.9.0` e Version Catalog (`gradle/libs.versions.toml`) |
| **Dependências Principais** | `androidx.core:core-ktx:1.16.0`, `androidx.appcompat:appcompat:1.7.0`, `com.google.android.material:material:1.12.0` |
| **Web Runtime** | `android.webkit.WebView` (2 instâncias simultâneas) + injeção de JavaScript/CSS em runtime |
| **Portal e OTA** | **Vercel** (`https://sapalcast2026.vercel.app`, pasta `public/`) + **GitHub Releases** (`eerickwrld/SAP_ALCAST_2026_02`) |

### Regra Crítica do Ambiente Windows / OneDrive
- O arquivo `build.gradle.kts` (raiz) detecta se o projeto está dentro do OneDrive no Windows e redireciona automaticamente o `buildDirectory` para fora do OneDrive:
  - **Raiz de build:** `C:/GradleBuilds/AppAR`
  - **Caminho real do APK gerado:** `C:\GradleBuilds\AppAR\app\outputs\apk\debug\app-debug.apk`
- **Comando de build:** `./gradlew app:assembleDebug`
- **Entrega padrão ao usuário:** após compilar com sucesso, copiar o APK gerado para `%USERPROFILE%\Downloads\app-debug.apk`.

---

## 3. Mapa de Arquitetura e Responsabilidades

Antes de editar qualquer arquivo, o agente deve consultar este mapa para alterar o módulo correto:

```text
app/src/main/
├── AndroidManifest.xml                   # Permissões (INTERNET, ACCESS_NETWORK_STATE, REQUEST_INSTALL_PACKAGES), MainActivity, FileProvider
├── java/com/example/appar/
│   ├── MainActivity.kt                   # Orquestrador central: lifecycle, Edge-to-Edge/Insets, Abas 1 & 2, anti-loop SAML2,
│   │                                     # botões VOLTAR/F4/F9/CONFIRMAR, injeção de layout Velocity (JS/CSS)
│   ├── KeepAliveService.kt               # Service simples START_STICKY
│   ├── data/
│   │   └── PreferencesRepository.kt      # Persistência em SharedPreferences ("appar_interface"): textScale (padrão 160), showF9Button (padrão false)
│   ├── ui/
│   │   └── AppDialogs.kt                 # BottomSheetDialog do menu (com switch do F9) + AlertDialogs com ThemeOverlay.AppAR.DarkDialog
│   ├── update/
│   │   └── AppUpdateManager.kt           # OTA: busca version.json na Vercel, compara versionCode, baixa APK seguindo redirects e instala via FileProvider
│   ├── util/
│   │   ├── NetworkUtils.kt               # Checa conectividade ativa via NetworkCapabilities.NET_CAPABILITY_INTERNET
│   │   └── UrlValidator.kt               # Whitelist obrigatória da URL inicial (apenas https://s4.alcast.com.br)
│   └── web/
│       ├── SapSessionManager.kt          # Configuração padrão de WebSettings e fluxo completo de Logoff
│       ├── SapWebViewClient.kt           # Intercepta erros HTTP/rede (incl. 400 Session timed out e ERR_CACHE_MISS), SSL, auto-foco e hideSoftInput
│       └── TabCookieManager.kt           # Isolamento de cookies por aba (host-only, Secure, SameSite=None)
└── res/
    ├── layout/
    │   ├── activity_main.xml             # Estrutura: topBar -> tabBar -> divider -> webViewContainer (2 WebViews + progress + errorPanel) -> statusBarContainer -> bottomBar
    │   └── bottom_sheet_menu.xml         # Menu escuro inferior com botões de ação e MaterialSwitch do F9
    ├── values/
    │   ├── colors.xml                    # Tokens de cor do design system
    │   ├── themes.xml                    # Theme.SAP, ColetorTab, ColetorAction, ThemeOverlay.AppAR.DarkDialog
    │   └── strings.xml                   # Strings de status e rótulos das abas
    ├── color/                            # Seletores switch_track_tint.xml e switch_thumb_tint.xml
    ├── drawable/                         # Ícones vetoriais (ic_*), shapes (bg_*) e ícone adaptativo do launcher
    └── xml/file_paths.xml                # Diretórios updates/ liberados ao FileProvider
```

---

## 4. Invariantes Críticos (NUNCA QUEBRAR)

Agentes orquestrados **DEVEM** respeitar rigorosamente os invariantes abaixo. Violar qualquer um deles causa falhas graves em produção na fábrica:

### 4.1 Isolamento de Cookies e SAML2 (`TabCookieManager.kt`)
- `CookieManager` no Android é um **singleton compartilhado** por todas as `WebView`s do processo.
- **NUNCA** incluir `Domain=` ao restaurar cookies do SAP (`restoreCookiesHostOnly`). Os cookies precisam ser gravados como **host-only** com `Path=/; Secure; SameSite=None`. Gravar `Domain=s4.alcast.com.br` cria cookies duplicados de `SAP_SESSIONID` e gera **loop infinito no SAML2**.
- **NUNCA** persistir cookies temporários de `RelayState` SAML (`GET%23`, `POST%23`, ou chaves contendo `saml`/`relaystate`).
- Manter a proteção anti-loop SAML2 na `MainActivity` (`handlePossibleSamlLoop`: 4 redirecionamentos em 10s limpam cookies do host/aba e reiniciam a sessão).

### 4.2 Edge-to-Edge e WindowInsets com WebView (`MainActivity.kt`)
- Com `targetSdk = 35`, o Android 15+ força *edge-to-edge*.
- Em `setupEdgeToEdgeInsets()`, o listener em `binding.root` aplica padding para `systemBars() or displayCutout()`.
- **NUNCA** retornar `WindowInsetsCompat.CONSUMED` nesse listener, pois isso bloqueia os insets de teclado (`ime()`) de chegarem à `WebView`. Sempre usar `WindowInsetsCompat.Builder(windowInsets).setInsets(systemTypes, Insets.NONE).build()`.

### 4.3 Navegação Segura e Teclas SAP (`MainActivity.kt`)
- **VOLTAR (`navigateBack`):** em telas SAP, aciona botão de `F7`/Voltar ou `setFKey(7)`. Em telas web, `performSafeWebBack()` **NUNCA** pode voltar para URLs de login Microsoft/SAML (`isLoginOrSsoUrl`), para não invalidar tokens.
- **CONFIRMAR (`confirmFocusedField`):** avança o foco para o próximo campo editável visível de `form#mobileform` (pulando `readonly`, `disabled`, `hidden` e `.appar-msg-banner`); só envia `KeyEvent.KEYCODE_ENTER` quando está no último campo ou sem próximo campo.
- **F4 e F9:** tentam clicar em botão visível correspondente na tela; se não houver, disparam `setFKey(4)`/`setFKey(9)` ou fallback `setOkCode('F4')`/`setOkCode('F9')`. O botão F9 é controlado pelo toggle no menu (`PreferencesRepository.showF9Button`, padrão `false`).

### 4.4 Injeção de Layout Velocity (`MainActivity.applySapVelocityLayout`)
- O script JS/CSS injetado em `onPageFinished` **DEVE ser 100% idempotente** (pode rodar várias vezes na mesma página quando o usuário muda o zoom ou troca de aba):
  - Sempre remover `.appar-restored-fkeys` antes de recriar.
  - Nunca duplicar `.appar-input-wrap` nem `.appar-clear-btn` em inputs já envolvidos.
  - Preservar o mecanismo de resgate dos botões `F1 DePos` e `F2 Lista` via `window.sessionStorage` quando o SAP exibe mensagens `E:/W:/I:/S:`.
  - Manter `webView.settings.textZoom = 100` nas telas SAP (a escala visual é controlada pela fonte base em CSS `baseFontPx`, não por `textZoom`, para não quebrar proporções em `em`).

### 4.5 Ergonomia de Coletor Industrial (`SapWebViewClient.kt` e `MainActivity.kt`)
- Manter `FLAG_KEEP_SCREEN_ON`.
- Manter o auto-foco no primeiro campo editável + ocultação automática do teclado virtual (`hideSoftInputFromWindow`) em `SapWebViewClient.onPageFinished`, essencial para operadores que usam scanner físico.
- Manter `UrlValidator.sanitizeInitialUrl` restringindo a URL inicial ao host `https://s4.alcast.com.br`.

---

## 5. Sistema de Design (Design Tokens)

Qualquer agente de UI/Design deve seguir exatamente a identidade visual da **v4.0**:

| Token / Uso | Valor Hex | Referência |
| :--- | :--- | :--- |
| Fundo raiz / System Bars | `#101820` | `activity_main` root, `SystemBarStyle.dark` |
| Cabeçalho (`topBar`) e barra inferior (`bottomBar`) | `#19232D` | `header_bg`, `AppAR.AlertDialog` |
| Faixa secundária (`tabBar`, `statusBarContainer`) | `#151E27` | `container_bg`, `status_bar_bg` |
| Superfície de botões escuros | `#24303C` | `btn_surface` (borda `#3B4B5B`, pressed `#3A4959`) |
| Divisores sutis | `#2B3846` | Dividers `1dp` entre seções |
| Cor de destaque principal (Verde-Volt) | `#C6EF45` | `sap_green_border`, aba ativa, borda CONFIRMAR, switch ON, progress bar, laser do ícone |
| Área de fundo do SAP (`webViewContainer`) | `#F2F5F9` | Card do formulário `#FFFFFF` com borda `#CFD9E3` |
| Banners semânticos SAP | Erro `#EF4444` / Aviso `#F59E0B` / Sucesso `#22C55E` / Info `#3B82F6` | Classes `.appar-msg-*` no CSS injetado |
| Raios de borda | Botões `12dp`, Inputs `14px`, Cards/Diálogos `18dp` | `themes.xml` e CSS |

---

## 6. Pipeline de Release e Atualização OTA

O sistema de atualização automática conecta **4 pontos obrigatórios**. Todos precisam estar sincronizados:

1. **`app/build.gradle.kts`**:
   - Incrementar `versionCode` (inteiro). O `AppUpdateManager` só oferece atualização se `version.json.versionCode > app.versionCode`.
   - Atualizar `versionName` usando a convenção de **cidades globais** adotada a partir da v4.0 (ex.: `"4.0 • Manhattan"`, `"4.1 • Tokyo"`, `"4.2 • Berlim"`).
2. **`public/version.json`** (servido em `https://sapalcast2026.vercel.app/version.json` sem cache via `vercel.json`):
   - Deve conter `versionCode`, `versionName`, `apkUrl`, `releaseNotes`, `forceUpdate`.
3. **`public/index.html`**:
   - Atualizar os valores de fallback estáticos (`versionName`, `versionCode`, `DEFAULT_APK_URL`).
4. **GitHub Releases (`eerickwrld/SAP_ALCAST_2026_02`)**:
   - **Atenção crítica contra HTTP 404:** A **tag** da Release no GitHub e o **nome do arquivo anexado** (ex.: `app-debug.apk`) devem corresponder **caractere por caractere** ao campo `apkUrl` em `public/version.json`!
   - Ordem recomendada: **(1)** Compilar APK -> **(2)** Publicar Release no GitHub com o APK anexado -> **(3)** Validar HTTP 200 na URL do APK -> **(4)** Commit & Push na `main` para a Vercel publicar o novo `version.json`.

---

## 7. Guia de Orquestração Multi-Agente (Antigravity)

Ao receber uma demanda complexa do usuário, o agente orquestrador pode dividir o trabalho entre subagentes especializados seguindo esta matriz:

| Especialidade do Agente | Escopo de Arquivos | Responsabilidade |
| :--- | :--- | :--- |
| **Agente de UI / Design** | `res/layout/*`, `res/values/*`, `res/drawable/*`, `res/color/*`, `ui/AppDialogs.kt` | Componentes Material 3, tema escuro industrial, ícones vetoriais, ergonomia touch e acessibilidade. |
| **Agente WebView / SAP DOM** | `MainActivity.kt` (`applySapVelocityLayout`, `confirmFocusedField`, `triggerF4`/`F9`), `web/SapWebViewClient.kt` | Injeção JS/CSS responsiva, compatibilidade com `/SCWM/RFUI`, tratamento de teclas F1–F9 e foco de scanner. |
| **Agente de Sessão & Segurança** | `web/TabCookieManager.kt`, `web/SapSessionManager.kt`, `util/UrlValidator.kt`, `AndroidManifest.xml` | Isolamento de cookies entre abas, estabilidade SAML2/SSO, sanitização de URLs e política SSL. |
| **Agente de Release & OTA** | `app/build.gradle.kts`, `public/version.json`, `public/index.html`, `update/AppUpdateManager.kt`, `vercel.json` | Versionamento, build do APK, validação de links OTA (HTTP 200), notas de versão e checklist de publicação. |
| **Agente de QA / Validação** | Emulador Android (`adb` / `ui_state` / `take_screenshot`), `app/src/test/*` | Análise estática (`analyze_file`), build Gradle, deploy no emulador, validação visual de bordas/cliques/fluxos e testes unitários. |

---

## 8. Protocolo Obrigatório de Execução para Qualquer Agente

Todo agente que modificar código neste repositório deve seguir este fluxo:

1. **Snapshot de Rollback ANTES de editar (obrigatório):**
   - Criar uma tag Git local antes de alterações significativas: `git tag -f rollback-pre-<descricao-curta>`
   - **Nunca deletar** tags `rollback-*` existentes.
2. **Edição Segura:**
   - Editar arquivos apenas com ferramentas dedicadas do editor/IDE (nunca usar `sed`, `awk` ou redirecionamento shell para modificar código).
   - Nunca incluir arquivos internos `.idea/` nos commits (já ignorados no `.gitignore`).
3. **Validação Obrigatória após Edição:**
   - Rodar análise estática nos arquivos Kotlin/XML modificados (zero erros).
   - Compilar com `./gradlew app:assembleDebug`.
   - Se houver mudança visual ou de interação: fazer deploy no emulador conectado, inspecionar hierarquia de UI (`ui_state`) e screenshot para confirmar ausência de sobreposições (status bar, navigation bar, botões cortados).
   - Copiar o APK compilado (`C:\GradleBuilds\AppAR\app\outputs\apk\debug\app-debug.apk`) para `%USERPROFILE%\Downloads\app-debug.apk`.
4. **Handoff Claro ao Usuário:**
   - Responder em português de forma concisa, listando exatamente o que mudou, quais validações passaram, onde está o APK atualizado e o nome da tag de rollback criada.

---

## 9. Backlog Técnico Conhecido (Oportunidades para Evolução)

Itens mapeados que podem ser delegados futuramente a agentes no Antigravity:
1. **Modularização da `MainActivity.kt` (~1.160 linhas):** extrair `applySapVelocityLayout` para `web/SapStyleInjector.kt` e os comandos SAP para `web/SapKeyDispatcher.kt`.
2. **Coroutines no OTA:** substituir `Executors` + `Handler` em `AppUpdateManager.kt` por Kotlin Coroutines com cancelamento atrelado ao lifecycle.
3. **Endurecimento de SSL:** migrar `handler?.proceed()` genérico em `SapWebViewClient.kt` para validação via `network_security_config.xml` com a CA corporativa da Alcast ou pinning de certificado do host `s4.alcast.com.br`.
4. **Cobertura de Testes Unitários:** adicionar testes JUnit para `UrlValidator`, `TabCookieManager` (lógica de parsing/filtro SAML) e `PreferencesRepository`.
5. **Assinatura de Release (`assembleRelease`):** configurar keystore corporativa + R8 para distribuir APK release assinado via OTA em vez de `app-debug.apk`.
