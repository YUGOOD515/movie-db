package io.moviedb.standalone

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

// Only the isolated test APK contains this activity. No JS bridge or external intents.
class WechatLoginActivity : ComponentActivity() {
    private val portal = "moviedb-portal.app.workbuddy.host"
    private val relay = "https://www.workbuddy.cn/v2/as/genie-baas/oauth/authorize"
    private val hosts = setOf(portal, "www.workbuddy.cn", "open.weixin.qq.com")
    private var failure by mutableStateOf("")
    private var loading by mutableStateOf(true)
    private var browser: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = Uri.parse(intent.getStringExtra("login_url").orEmpty())
        if (callback.scheme != "https" || callback.encodedAuthority != portal || callback.path != "/" ||
            callback.getQueryParameter("cb") != "moviedb://cloud-auth") {
            finish()
            return
        }
        // Match the WorkBuddy SDK's WeChat entry and preserve the full portal callback.
        val qr = Uri.parse(relay).buildUpon().appendQueryParameter("provider", "wechat")
            .appendQueryParameter("callback_url", callback.toString()).build().toString()
        setContent {
            MovieTheme(light = false) {
                Box(Modifier.fillMaxSize().background(Color(0xff101114)).safeDrawingPadding(),
                    contentAlignment = Alignment.Center) {
                    Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("登录 MovieDB 测试", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            TextButton({ finish() }) { Text("取消") }
                        }
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)),
                            contentAlignment = Alignment.Center) {
                            AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                                WebView(context).apply {
                                    browser = this
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        allowFileAccess = false
                                        allowContentAccess = false
                                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    }
                                    webViewClient = LoginClient()
                                    loadUrl(qr)
                                }
                            })
                            if (failure.isNotEmpty() || loading) {
                                Box(Modifier.fillMaxSize().background(Color(0xff212529)).padding(24.dp),
                                    contentAlignment = Alignment.Center) {
                                    if (failure.isEmpty()) CircularProgressIndicator() else Text(failure)
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({ load(qr) }) { Text("刷新二维码") }
                            TextButton({ load(callback.toString()) }) { Text("其他登录方式") }
                        }
                    }
                }
            }
        }
    }

    private fun load(url: String) {
        failure = ""
        loading = true
        browser?.loadUrl(url)
    }

    private inner class LoginClient : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            // The portal's CDN may be unreachable even when WeChat and WorkBuddy are online.
            if (request.url.toString() == "https://cdn.jsdelivr.net/npm/@tencent-ai/workbuddy-cloud-sdk@dev/lib/index.global.js") {
                return WebResourceResponse("application/javascript", "UTF-8", assets.open("workbuddy/index.global.js"))
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            if (request.isForMainFrame && uri.toString() == "https://cloud.yu2yu2.dpdns.org/android/return") {
                // MainActivity.onResume redeems the pending request using its private verifier.
                finish()
                return true
            }
            if (uri.scheme == "https" && uri.encodedAuthority in hosts) return false
            if (request.isForMainFrame) failure = "无法在应用内打开此链接，请使用其他登录方式。"
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            Log.i("MovieDBLogin", "Loaded ${Uri.parse(url).host}")
            loading = false
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            Log.w("MovieDBLogin", "Network ${error.errorCode} on ${request.url.host}")
            if (request.isForMainFrame) failure = "授权页面加载失败，请检查网络后重试。"
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            Log.w("MovieDBLogin", "HTTP ${response.statusCode} on ${request.url.host}")
            if (request.isForMainFrame) failure = "授权服务暂时不可用（${response.statusCode}），请稍后重试。"
        }
    }

    override fun onDestroy() {
        browser?.apply {
            stopLoading()
            (parent as? android.view.ViewGroup)?.removeView(this)
            destroy()
        }
        browser = null
        super.onDestroy()
    }
}
