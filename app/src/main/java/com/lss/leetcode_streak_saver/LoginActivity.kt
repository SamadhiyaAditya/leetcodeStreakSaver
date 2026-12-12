package com.lss.leetcode_streak_saver

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class LoginActivity : AppCompatActivity() {
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this).apply { fitsSystemWindows = true }
        setContentView(web)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) = check(url ?: "")
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) = check(url ?: "")
        }
        // Start clean so an old, dead session can't fool the login check
        cm.removeAllCookies { web.loadUrl("https://leetcode.com/accounts/login/") }
    }

    private fun check(url: String) {
        if (done) return
        val c = CookieManager.getInstance().getCookie("https://leetcode.com") ?: ""
        if (c.contains("LEETCODE_SESSION=") && !url.contains("/accounts/")) {
            done = true
            CookieManager.getInstance().flush()
            Toast.makeText(this, "Logged in ✓", Toast.LENGTH_SHORT).show()
            StreakService.start(this, Mode.CHECK)
            finish()
        }
    }
}
