package io.moviedb.standalone

import android.graphics.Bitmap
import android.net.Uri
import android.webkit.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val PORTAL = "moviedb-portal.app.workbuddy.host"
private const val WECHAT = "open.weixin.qq.com"
private const val RELAY = "https://www.workbuddy.cn/v2/as/genie-baas/oauth/authorize"
private const val RETURN_URL = "https://cloud.yu2yu2.dpdns.org/android/return"
private const val SDK = "https://cdn.jsdelivr.net/npm/@tencent-ai/workbuddy-cloud-sdk@dev/lib/index.global.js"

@Composable
internal fun tabletLogin(): Boolean = LocalConfiguration.current.run {
    smallestScreenWidthDp >= 600 && screenWidthDp >= 600
}

private enum class LoginStage(val label: String) {
    Loading("正在获取二维码…"), Scan("请使用微信扫码"), Confirm("正在登录…"),
    Manual("请在上方完成登录"), Resume("正在登录…"), Done("登录成功"),
    Expired("二维码已过期"), Failed("网络异常，请重试")
}

@Composable
internal fun WechatLoginCard(actions: Actions, compact: Boolean, onPair: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var phone by remember { mutableStateOf(false) }
    key(attempt) {
        var stage by remember { mutableStateOf(LoginStage.Loading) }
        var login by remember { mutableStateOf<Uri?>(null) }
        var error by remember { mutableStateOf("") }
        val busy = stage == LoginStage.Resume || stage == LoginStage.Done
        val alpha by animateFloatAsState(if (stage == LoginStage.Done) 0f else 1f, tween(200))
        LaunchedEffect(Unit) {
            try {
                val data = actions.api.request("/cloud/login/start", json("callback" to "moviedb://cloud-auth"))
                val uri = Uri.parse(data.text("login_url"))
                require(uri.scheme == "https" && uri.encodedAuthority == PORTAL && uri.path == "/" &&
                    uri.getQueryParameter("cb") == "moviedb://cloud-auth" &&
                    uri.getQueryParameter("pair_state").orEmpty().matches(Regex("[a-f0-9]{64}")))
                login = uri
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                stage = LoginStage.Failed
            }
        }
        LaunchedEffect(stage) {
            when (stage) {
                LoginStage.Loading -> { delay(20000); stage = LoginStage.Failed }
                LoginStage.Scan -> { delay(180000); stage = LoginStage.Expired }
                LoginStage.Confirm -> { delay(8000); stage = LoginStage.Manual }
                LoginStage.Resume -> {
                    try {
                        repeat(5) {
                            if (it > 0) delay(1000)
                            if (actions.api.request("/cloud/login/resume", JSONObject()).optBoolean("completed") ||
                                actions.api.request("/cloud/status").optBoolean("signed_in")) {
                                stage = LoginStage.Done
                                return@LaunchedEffect
                            }
                        }
                        error = "授权尚未完成，请重试"
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ServiceError) error = e.message.orEmpty()
                    }
                    stage = LoginStage.Failed
                }
                LoginStage.Done -> { delay(200); actions.refresh() }
                else -> Unit
            }
        }
        Column(Modifier.fillMaxWidth().alpha(alpha), horizontalAlignment = Alignment.CenterHorizontally) {
            val failed = stage == LoginStage.Failed || stage == LoginStage.Expired
            val tone = MaterialTheme.colorScheme.surfaceContainer
            Box(Modifier.width(if (compact) 280.dp else 320.dp).height(if (compact) 300.dp else 340.dp)
                .clip(RoundedCornerShape(20.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                val callback = login
                if (callback != null && !failed && !busy) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.useWideViewPort = true
                            isVerticalScrollBarEnabled = false
                            isHorizontalScrollBarEnabled = false
                            setInitialScale((resources.displayMetrics.density * (if (compact) 59 else 67)).toInt())
                            webViewClient = LoginClient(callback, phone) { stage = it }
                            val qr = Uri.parse(RELAY).buildUpon().appendQueryParameter("provider", "wechat")
                                .appendQueryParameter("callback_url", callback.toString()).build()
                            loadUrl(if (phone) callback.toString() else qr.toString())
                        }
                    }, onRelease = {
                        it.webViewClient = WebViewClient()
                        it.stopLoading()
                        it.destroy()
                    })
                }
                if (stage != LoginStage.Scan && stage != LoginStage.Manual) {
                    Box(Modifier.fillMaxSize().background(tone), contentAlignment = Alignment.Center) {
                        if (failed) Button({ attempt++ }) {
                            Text(if (stage == LoginStage.Expired) "刷新二维码" else "重试")
                        } else if (!phone && stage == LoginStage.Loading) {
                            Placeholder(Modifier.size(if (compact) 176.dp else 204.dp).loadingPlaceholder())
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
                Text(error.ifBlank { if (phone && stage == LoginStage.Loading) "正在加载…" else stage.label },
                    color = MaterialTheme.colorScheme.onSurface.copy(.7f), fontSize = 14.sp)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                TextButton({ phone = !phone; attempt++ }, Modifier.weight(1f).height(48.dp), enabled = !busy) {
                    Text(if (phone) "微信扫码登录" else "手机号登录")
                }
                TextButton(onPair, Modifier.weight(1f).height(48.dp), enabled = !busy) { Text("配对码登录") }
            }
        }
    }
}

private class LoginClient(callback: Uri, private val phone: Boolean, val update: (LoginStage) -> Unit) : WebViewClient() {
    private val state = requireNotNull(callback.getQueryParameter("pair_state"))
    private var scanned = false
    private var returned = false

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.url.toString() != SDK) return null
        return WebResourceResponse("application/javascript", "UTF-8", view.context.assets.open("workbuddy/index.global.js"))
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        if (request.isForMainFrame && uri.toString() == RETURN_URL) {
            returned = true
            update(LoginStage.Resume)
            return true
        }
        if (uri.scheme == "https" && uri.encodedAuthority in setOf(PORTAL, "www.workbuddy.cn", WECHAT)) return false
        if (request.isForMainFrame) update(LoginStage.Failed)
        return true
    }

    private fun matches(uri: Uri) = uri.scheme == "https" && uri.encodedAuthority == PORTAL && uri.path == "/" &&
        uri.getQueryParameter("pair_state") == state && uri.getQueryParameter("cb") == "moviedb://cloud-auth"

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        val uri = Uri.parse(url)
        if (matches(uri) && !phone && uri.getQueryParameter("provider") == "wechat" &&
            !uri.getQueryParameter("code").isNullOrBlank()) {
            scanned = true
            update(LoginStage.Confirm)
        }
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (returned) return
        val uri = Uri.parse(url)
        if (uri.encodedAuthority == WECHAT) {
            update(LoginStage.Scan)
        } else if (matches(uri) && matches(Uri.parse(view.url.orEmpty()))) {
            // 仅在本次微信回调中向可信门户发出确认。旧门户或超时仍可手动操作。
            val script = """
                (() => {
                    if (location.origin !== "https://$PORTAL" || new URLSearchParams(location.search).get("pair_state") !== "$state") return false;
                    document.documentElement.classList.add("embedded-login");
                    if ($phone && !document.querySelector("#bind-login")?.hidden) document.querySelector("#btn-phone")?.click();
                    if (!$scanned || typeof window.moviedbConfirm !== "function") return false;
                    window.moviedbConfirm("$state");
                    return true;
                })()
            """.trimIndent()
            view.evaluateJavascript(script) { if (!returned && it != "true") update(LoginStage.Manual) }
        } else if (uri.encodedAuthority == PORTAL) update(LoginStage.Failed)
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) update(LoginStage.Failed)
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (request.isForMainFrame) update(LoginStage.Failed)
    }
}
