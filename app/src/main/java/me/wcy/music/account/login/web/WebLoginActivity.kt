package me.wcy.music.account.login.web

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import me.wcy.music.account.service.UserService
import me.wcy.music.common.BaseMusicActivity
import me.wcy.music.databinding.ActivityWebLoginBinding
import top.wangchenyan.common.ext.toast
import javax.inject.Inject

/**
 * 官方网页登录兜底。
 *
 * 原生扫码 / 短信登录触发 -462 / 8821 风控时，用系统 WebView 打开官方登录页，
 * 用户完成登录后从 CookieManager 读取 MUSIC_U 保存。仅登录时按需启动。
 */
@AndroidEntryPoint
class WebLoginActivity : BaseMusicActivity() {
    private lateinit var binding: ActivityWebLoginBinding
    private val handler = Handler(Looper.getMainLooper())
    private var finishedLogin = false
    private var loginAttempts = 0
    private var webViewReady = false

    @Inject
    lateinit var userService: UserService

    private val cookieWatch: Runnable = object : Runnable {
        override fun run() {
            if (finishedLogin || isFinishing || isDestroyed) return
            if (!webViewReady) {
                handler.postDelayed(this, COOKIE_POLL_INTERVAL_MS)
                return
            }
            val cookie = readCookie()
            if (extractCookie(cookie, "MUSIC_U").isNotEmpty()) {
                finishedLogin = true
                handler.removeCallbacks(this)
                lifecycleScope.launch {
                    val res = userService.login(cookie)
                    if (res.isSuccessWithData()) {
                        setResult(RESULT_OK)
                        finish()
                    } else {
                        loginAttempts++
                        if (loginAttempts < MAX_LOGIN_ATTEMPTS) {
                            finishedLogin = false
                            toast("登录校验失败，正在重试…")
                            handler.postDelayed(cookieWatch, LOGIN_RETRY_DELAY_MS)
                        } else {
                            toast(res.msg.orEmpty().ifEmpty { "登录校验失败，请返回重试" })
                        }
                    }
                }
            } else {
                handler.postDelayed(this, COOKIE_POLL_INTERVAL_MS)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityWebLoginBinding.inflate(layoutInflater)
            setContentView(binding.root)
            binding.titleLayout.setTitleText("网页登录")
            setupWebView()
        } catch (t: Throwable) {
            webViewReady = false
            toast("无法启动 WebView：${t.message ?: t.javaClass.simpleName}")
            openExternalLogin()
            finish()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webView
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // 与已实测可用的移动端 WebView UA 保持一致，避免服务端返回异常页面
            userAgentString = MOBILE_UA
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
            removeAllCookies(null)
            flush()
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                binding.progressBar.isVisible = true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.progressBar.isVisible = false
                webViewReady = true
                view?.evaluateJavascript(
                    "(function(){var css='#g_player,.g-player,#g_footer,.m-footer,.f-faq{display:none!important;}';" +
                        "var s=document.createElement('style');s.textContent=css;document.head&&document.head.appendChild(s);})();",
                    null
                )
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    binding.progressBar.isVisible = false
                    toast("网页加载失败：${error?.description ?: "网络错误"}")
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.progress = newProgress
            }
        }
        webView.loadUrl("https://music.163.com/login")
    }

    private fun openExternalLogin() {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.163.com/login")))
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        handler.removeCallbacks(cookieWatch)
        handler.postDelayed(cookieWatch, COOKIE_POLL_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(cookieWatch)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::binding.isInitialized) {
            binding.webView.apply {
                stopLoading()
                webViewClient = WebViewClient()
                loadUrl("about:blank")
                destroy()
            }
        }
        super.onDestroy()
    }

    private fun readCookie(): String {
        val manager = CookieManager.getInstance()
        val primary = manager.getCookie("https://music.163.com").orEmpty()
        if (extractCookie(primary, "MUSIC_U").isNotEmpty()) return primary
        val mobile = manager.getCookie("https://y.music.163.com").orEmpty()
        if (extractCookie(mobile, "MUSIC_U").isNotEmpty()) return mobile
        return primary.ifEmpty { mobile }
    }

    private fun extractCookie(cookie: String, name: String): String {
        cookie.split(';').forEach { part ->
            val item = part.trim()
            if (item.startsWith("$name=")) {
                return item.substring(name.length + 1)
            }
        }
        return ""
    }

    companion object {
        private const val COOKIE_POLL_INTERVAL_MS = 800L
        private const val LOGIN_RETRY_DELAY_MS = 1200L
        private const val MAX_LOGIN_ATTEMPTS = 3
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7 Build/AP2A.240905.003; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/124.0.6367.82 Mobile Safari/537.36"
    }
}
