package io.github.brealorg.subshell.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import io.github.brealorg.subshell.MainActivity
import android.webkit.CookieManager
import android.webkit.WebStorage
import io.github.brealorg.subshell.data.auth.AUTH_CALLBACK_CANCELLED_TOKEN
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.auth.reddit.RedditOAuth
import io.github.brealorg.subshell.inbox.NotificationLaunchKey

class RedReaderCompatibilityLoginActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private var callbackHandled = false
    private var authorizationResumes = 0
    private var freshWindow = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // LOW9_LOGIN_WINDOW_KEEPS_ITS_ONCE_ONLY_STATE_V1 (OCB-438): the resume
        // budget and the handled flag survive rotation and process recreation.
        callbackHandled = savedInstanceState?.getBoolean(CALLBACK_HANDLED_STATE) ?: false
        authorizationResumes = savedInstanceState?.getInt(AUTHORIZATION_RESUMES_STATE) ?: 0
        // AUTHAUDIT04_A_RECREATED_WINDOW_DELIVERS_ITS_INTERRUPTED_RESULT_V1: a
        // window is finished as soon as it sends its one result, so a window
        // that comes back with the callback handled lost its result while the
        // callback was being stored (rotation, process death). It used to stay
        // open with Allow blocked and Back doing nothing. It now goes back at
        // once; the app finishes the sign-in if the callback was stored and
        // offers a retry if not.
        if (callbackHandled) {
            returnToMain(INTERRUPTED_RESULT_TOKEN)
            return
        }
        val freshAccountSession =
            intent.getBooleanExtra(
                FRESH_ACCOUNT_SESSION_EXTRA,
                false,
            )
        val authorizationUrl = intent.getStringExtra(AUTHORIZATION_URL_EXTRA)
        val authorizationUri = authorizationUrl
            ?.takeIf { url -> isLoginWindowLaunchSealed(this, intent, url, freshAccountSession) }
            ?.toUri()
            ?.takeIf(::isRedditAuthorizationPage)
            ?: run {
                returnToMain(MISSING_URI_RESULT_TOKEN)
                return
            }

        // Only a launch Subshell sealed may drop cookies at its end (SECLEAD04).
        freshWindow = freshAccountSession
        webView = createLoginWebView()
        setContentView(loginWindowContent(webView))
        onBackPressedDispatcher.addCallback(this) {
            if (webView.canGoBack()) {
                webView.goBack()
            } else {
                // LOW9 (OCB-595): one result per login window; Back after the
                // callback was handled sends nothing more.
                cancelLogin()
            }
        }

        val restored =
            savedInstanceState != null && webView.restoreState(savedInstanceState) != null
        if (!restored) {
            loadAuthorization(
                authorizationUri = authorizationUri,
                freshAccountSession = freshAccountSession,
            )
        }
    }

    private fun loadAuthorization(
        authorizationUri: Uri,
        freshAccountSession: Boolean,
    ) {
        if (!freshAccountSession) {
            webView.loadUrl(authorizationUri.toString())
            return
        }

        webView.clearCache(true)
        webView.clearHistory()
        WebStorage.getInstance().deleteAllData()

        val cookieManager = CookieManager.getInstance()
        cookieManager.removeAllCookies {
            cookieManager.flush()
            runOnUiThread {
                if (
                    !isFinishing &&
                    !isDestroyed &&
                    ::webView.isInitialized
                ) {
                    webView.loadUrl(
                        authorizationUri.toString(),
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(CALLBACK_HANDLED_STATE, callbackHandled)
        outState.putInt(AUTHORIZATION_RESUMES_STATE, authorizationResumes)
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    // ISSUE242_LOGIN_WINDOW_KEEPS_CLEAR_OF_THE_SYSTEM_BARS_V1 (#242): Android
    // 15+ draws every window edge to edge, so Reddit's page sat under the status
    // bar and its buttons under the gesture bar, and the keyboard covered the
    // sign-in fields (no window resize any more). The page is padded by the
    // system bars, the display cutout and the keyboard.
    private fun loginWindowContent(page: WebView): View = FrameLayout(this).apply {
        addView(
            page,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val clear = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(clear.left, clear.top, clear.right, clear.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun createLoginWebView(): WebView = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        allowDarkPage(settings)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                if (!request.isForMainFrame) return false
                return handleNavigation(request.url)
            }

            @Deprecated("Required for WebView callback compatibility below API 24")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                handleNavigation(url.toUri())

            // SECHARDEN02_A_PAGE_OFF_THE_LIST_IS_STOPPED_AS_IT_STARTS_V1 (security audit run 1, h06):
            // a main-frame form POST never reaches shouldOverrideUrlLoading, so a page an allowed
            // page posted to another host is stopped here and the window steps back.
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                val started = url?.toUri()
                if (started != null && loginPageStartIsBlocked(started)) {
                    view.stopLoading()
                    if (view.canGoBack()) view.goBack() else cancelLogin()
                    return
                }
                super.onPageStarted(view, url, favicon)
            }

            // Reddit may leave the login page with a script navigation that
            // shouldOverrideUrlLoading never sees; the history update does.
            override fun doUpdateVisitedHistory(
                view: WebView,
                url: String?,
                isReload: Boolean,
            ) {
                if (url != null && isRedditFrontPage(url.toUri())) {
                    leaveFrontPage()
                }
            }
        }
    }

    private fun handleNavigation(uri: Uri): Boolean = when (
        loginNavigationFor(uri, callbackUri = loginCallbackUriOf(intent.getStringExtra(AUTHORIZATION_URL_EXTRA)))
    ) {
        LoginNavigation.CALLBACK -> {
            if (!callbackHandled) {
                callbackHandled = true
                lifecycleScope.launch {
                    returnToMain(processAuthCallbackOffMain(applicationContext, uri).toResultToken())
                }
            }
            true
        }
        LoginNavigation.LEAVE_FRONT_PAGE -> {
            leaveFrontPage()
            true
        }
        LoginNavigation.LOAD -> false
        LoginNavigation.BLOCK -> true
    }

    // SUBSHELL_AUTHCALLBACK07_LOGIN_FRONT_PAGE_CANCELS_V1
    // Reddit's own close (X) on its login page goes to the front page, which
    // left the user browsing reddit.com inside the login window. Reaching the
    // front page ends the login as cancelled, exactly like Back.
    // SUBSHELL_AUTHCALLBACK08_SIGNED_IN_FRONT_PAGE_RESUMES_V1
    // A Google/Apple/2FA sign-in can land on the front page after it
    // succeeded, when Reddit loses the way back to the authorization. Signed
    // in, the window reopens the authorization page once so the user can
    // allow it; signed out, the front page means Reddit's own close.
    private fun leaveFrontPage() {
        if (callbackHandled) return
        val signedIn = hasRedditSessionCookie(
            CookieManager.getInstance().getCookie(REDDIT_COOKIE_URL),
        )
        val authorizationUrl = intent.getStringExtra(AUTHORIZATION_URL_EXTRA)
        when (
            loginFrontPageAction(
                signedIn = signedIn,
                authorizationResumes = authorizationResumes,
                hasAuthorizationUrl = authorizationUrl != null,
            )
        ) {
            LoginFrontPageAction.RESUME_AUTHORIZATION -> {
                authorizationResumes += 1
                webView.loadUrl(requireNotNull(authorizationUrl))
            }
            LoginFrontPageAction.CANCEL -> cancelLogin()
        }
    }

    private fun cancelLogin() {
        if (callbackHandled) return
        callbackHandled = true
        returnToMain(AUTH_CALLBACK_CANCELLED_TOKEN)
    }

    private fun returnToMain(resultToken: String) {
        // SECHARDEN02_A_SIGN_IN_NOT_KEPT_LEAVES_NO_WEB_LOGIN_V1 (h06): a fresh window began with no
        // cookies, so a web login left after a cancel, a refusal or a failed callback is this
        // attempt's own and has no owner record; it goes now instead of at the next logout.
        if (freshWindow && loginWindowResultDropsWebLogin(resultToken)) {
            // SECHARDEN02REVIEW01_THE_COOKIES_ARE_GONE_BEFORE_THE_WINDOW_IS_V1 (review): removal is
            // asynchronous; the window finishes once it is done and flushed, as loadAuthorization waits.
            freshWindow = false
            val removed = runCatching {
                val cookies = CookieManager.getInstance()
                cookies.removeAllCookies {
                    cookies.flush()
                    runOnUiThread { returnToMain(resultToken) }
                }
            }
            if (removed.isSuccess) return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putAuthCallbackResult(resultToken),
        )
        finish()
    }

    companion object {
        private const val CALLBACK_HANDLED_STATE = "subshell.login.callback_handled"
        private const val AUTHORIZATION_RESUMES_STATE = "subshell.login.authorization_resumes"
        private const val AUTHORIZATION_URL_EXTRA =
            "io.github.brealorg.subshell.auth.REDREADER_AUTHORIZATION_URL"
        private const val FRESH_ACCOUNT_SESSION_EXTRA =
            "io.github.brealorg.subshell.auth.REDREADER_FRESH_ACCOUNT_SESSION"
        private const val REDDIT_COOKIE_URL = "https://www.reddit.com/"
        private const val MISSING_URI_RESULT_TOKEN = "missing_uri"
        internal const val INTERRUPTED_RESULT_TOKEN = "interrupted"

        private const val LOGIN_WINDOW_SEAL_EXTRA =
            "io.github.brealorg.subshell.auth.REDREADER_LOGIN_WINDOW_SEAL"
        private const val LOGIN_WINDOW_SEAL_PURPOSE = "redreader-login-window"

        fun createIntent(
            context: Context,
            authorizationUrl: String,
            freshAccountSession: Boolean = false,
        ): Intent =
            Intent(
                context,
                RedReaderCompatibilityLoginActivity::class.java,
            )
                .putExtra(
                    AUTHORIZATION_URL_EXTRA,
                    authorizationUrl,
                )
                .putExtra(
                    FRESH_ACCOUNT_SESSION_EXTRA,
                    freshAccountSession,
                )
                .putExtra(
                    LOGIN_WINDOW_SEAL_EXTRA,
                    loginWindowSeal(context, authorizationUrl, freshAccountSession),
                )

        /**
         * SECLEAD04_THE_LOGIN_WINDOW_OPENS_ONLY_SUBSHELLS_OWN_SIGN_IN_V1 (security audit run 1,
         * lead 4): the window is not exported, but the widget host can start it with Subshell's
         * identity (Glance's lazy-list template), and it loaded any https page as its first page
         * (SECAUDIT11's host list covers only later navigations), with no address bar, and the
         * fresh-session flag wiped every cookie first. It now opens only a launch Subshell sealed
         * (URL and flag) and only Reddit's authorization page.
         */
        private fun loginWindowSeal(context: Context, authorizationUrl: String, freshAccountSession: Boolean): String =
            NotificationLaunchKey.seal(
                context,
                LOGIN_WINDOW_SEAL_PURPOSE,
                authorizationUrl,
                freshAccountSession.toString(),
            )

        internal fun isLoginWindowLaunchSealed(
            context: Context,
            intent: Intent,
            authorizationUrl: String,
            freshAccountSession: Boolean,
        ): Boolean = NotificationLaunchKey.sealMatches(
            context,
            intent.getStringExtra(LOGIN_WINDOW_SEAL_EXTRA),
            LOGIN_WINDOW_SEAL_PURPOSE,
            authorizationUrl,
            freshAccountSession.toString(),
        )
    }
}

/** SECLEAD04_THE_LOGIN_WINDOW_OPENS_ONLY_SUBSHELLS_OWN_SIGN_IN_V1: Reddit's OAuth authorization page. */
internal fun isRedditAuthorizationPage(uri: Uri): Boolean =
    uri.scheme == "https" &&
        uri.host.equals("www.reddit.com", ignoreCase = true) &&
        uri.port == -1 &&
        uri.path in setOf("/api/v1/authorize", "/api/v1/authorize.compact")

private val DEFAULT_LOGIN_CALLBACK_URI: Uri =
    RedditOAuth.REDREADER_COMPATIBILITY_REDIRECT_URI.toUri()

// ISSUE240_LOGIN_WINDOW_MATCHES_THE_CONFIGURED_REDIRECT_V1: the callback is the
// redirect URI the authorization asked for (the reader may have changed it);
// the shipped RedReader one when the URL names none.
internal fun loginCallbackUriOf(authorizationUrl: String?): Uri =
    authorizationUrl
        ?.toUri()
        ?.getQueryParameter("redirect_uri")
        ?.toUri()
        ?.takeIf { uri -> !uri.scheme.isNullOrEmpty() && !uri.host.isNullOrEmpty() }
        ?: DEFAULT_LOGIN_CALLBACK_URI

// STEP3_LOGIN_NAVIGATION_DECISION_IS_A_FUNCTION_V1: what the login window does
// with a main-frame navigation, decided without the window (behaviour as
// before; Step3RedReaderLoginNavigationTest).
internal enum class LoginNavigation {
    CALLBACK,
    LEAVE_FRONT_PAGE,
    LOAD,
    BLOCK,
}

/**
 * Only the callback (the authorization's redirect scheme and host, RedReader's
 * by default) is the sign-in's answer; Reddit's front page ends or resumes the
 * login; HTTPS pages of Reddit and its sign-in providers load; anything else
 * is blocked.
 */
internal fun loginNavigationFor(
    uri: Uri,
    callbackUri: Uri = DEFAULT_LOGIN_CALLBACK_URI,
): LoginNavigation = when {
    uri.scheme.equals(callbackUri.scheme, ignoreCase = true) &&
        uri.host.equals(callbackUri.host, ignoreCase = true) -> LoginNavigation.CALLBACK
    isRedditFrontPage(uri) -> LoginNavigation.LEAVE_FRONT_PAGE
    uri.scheme == "https" && isLoginWindowHost(uri.host) -> LoginNavigation.LOAD
    else -> LoginNavigation.BLOCK
}

/**
 * SECAUDIT11_LOGIN_WINDOW_LOADS_ONLY_REDDIT_AND_ITS_PROVIDERS_V1 (security
 * audit #11, owner): the login window has no address bar, so a page off Reddit
 * could not be told apart from Reddit's own while the reader types a password.
 * Its main frame loads only Reddit and the providers Reddit's login offers:
 * Google (google.com, its country domains, where its sign-in sets cookies, and
 * accounts.youtube.com) and Apple.
 */
internal fun isLoginWindowHost(host: String?): Boolean {
    val name = host?.trimEnd('.')?.lowercase() ?: return false
    fun within(domain: String) = name == domain || name.endsWith(".$domain")
    // SECHARDEN02_ONLY_THE_SIGN_IN_HOSTS_LOAD_V1 (security audit run 1, h06): every Google and
    // Apple subdomain let in pages people write (sites.google.com, Google Forms, Apple's
    // discussions); only the hosts their sign-ins use load now.
    return within("reddit.com") ||
        name in APPLE_SIGN_IN_HOSTS ||
        name == "accounts.youtube.com" ||
        GOOGLE_SIGN_IN_HOST.matches(name)
}

/** The main-frame start the window stops: anything [loginNavigationFor] would not load. */
internal fun loginPageStartIsBlocked(uri: Uri): Boolean =
    !(uri.scheme == "https" && isLoginWindowHost(uri.host)) &&
        uri.scheme != "about" &&
        !isRedReaderCallbackScheme(uri)

private fun isRedReaderCallbackScheme(uri: Uri): Boolean = uri.scheme == "redreader"

/** Results after which the attempt's web login is not kept (an interrupted one may still finish). */
internal fun loginWindowResultDropsWebLogin(resultToken: String): Boolean =
    resultToken != "accepted" && resultToken != RedReaderCompatibilityLoginActivity.INTERRUPTED_RESULT_TOKEN

private val APPLE_SIGN_IN_HOSTS = setOf("appleid.apple.com", "account.apple.com", "idmsa.apple.com")

// accounts.google.com and its country hosts (accounts.google.no, accounts.google.co.uk, ...),
// where Google's sign-in sets its cookies, and google.<country>/www.google.<country> (kept from
// SECAUDIT11); no other Google subdomain.
private val GOOGLE_SIGN_IN_HOST =
    Regex("""^(accounts\.|www\.)?google\.(com|[a-z]{2}|co\.[a-z]{2}|com\.[a-z]{2})$""")

private val REDDIT_FRONT_PAGE_HOSTS = setOf(
    "reddit.com",
    "www.reddit.com",
    "new.reddit.com",
    "old.reddit.com",
    "sh.reddit.com",
)

/**
 * Reddit's front page, the place its login page's close (X) leads to. A
 * login or authorization page never lives at the root, so reaching it means
 * the user left the login.
 */
internal fun isRedditFrontPage(uri: Uri): Boolean =
    uri.scheme == "https" &&
        uri.host?.lowercase() in REDDIT_FRONT_PAGE_HOSTS &&
        uri.path.let { path -> path.isNullOrEmpty() || path == "/" }

internal enum class LoginFrontPageAction {
    RESUME_AUTHORIZATION,
    CANCEL,
}

/**
 * Signed in (Reddit's `reddit_session` cookie, set only after a login; the
 * anonymous `token_v2` exists before it), the front page is a login that
 * lost its way back: reopen the authorization, once. Otherwise it is
 * Reddit's own close, and the login ends as cancelled.
 */
internal fun loginFrontPageAction(
    signedIn: Boolean,
    authorizationResumes: Int,
    hasAuthorizationUrl: Boolean,
): LoginFrontPageAction =
    if (signedIn && hasAuthorizationUrl && authorizationResumes < MAX_AUTHORIZATION_RESUMES) {
        LoginFrontPageAction.RESUME_AUTHORIZATION
    } else {
        LoginFrontPageAction.CANCEL
    }

private const val MAX_AUTHORIZATION_RESUMES = 1

/** Reads cookie names only; the values are session secrets. */
internal fun hasRedditSessionCookie(cookieHeader: String?): Boolean =
    cookieHeader.orEmpty()
        .split(';')
        .any { cookie -> cookie.substringBefore('=').trim() == "reddit_session" }

// ISSUE242_LOGIN_PAGE_FOLLOWS_THE_DARK_THEME_V1 (#242): on Android 13+ the page
// sees the dark theme (prefers-color-scheme) and is darkened if it has none of
// its own; Android 10-12 need force dark for the same.
private fun allowDarkPage(settings: WebSettings) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        settings.isAlgorithmicDarkeningAllowed = true
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        @Suppress("DEPRECATION")
        settings.forceDark = WebSettings.FORCE_DARK_AUTO
    }
}
