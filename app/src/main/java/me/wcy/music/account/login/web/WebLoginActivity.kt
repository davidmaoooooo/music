package me.wcy.music.account.login.web

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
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

    @Inject
    lateinit var userService: UserService

    private val cookieWatch = object : Runnable {
        override fun run() {
            if (finishedLogin || isFinishing || isDestroyed) return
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
                        toast(res.msg.orEmpty().ifEmpty { "登录校验失败，请返回重试" })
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
        binding = ActivityWebLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.titleLayout.setTitleText("网页登录")

        val webView = binding.webView
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // 使用设备默认（移动）UA，官方才会给出移动端授权页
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
                view?.evaluateJavascript(
                    "(function(){var css='#g_player,.g-player,#g_footer,.m-footer,.f-faq{display:none!important;}';" +
                        "var s=document.createElement('style');s.textContent=css;document.head&&document.head.appendChild(s);})();",
                    null
                )
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.progress = newProgress
            }
        }
        webView.loadUrl("https://music.163.com/login")
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(cookieWatch)
        handler.postDelayed(cookieWatch, COOKIE_POLL_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(cookieWatch)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        binding.webView.apply {
            stopLoading()
            webViewClient = WebViewClient()
            loadUrl("about:blank")
            destroy()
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
    }
}
