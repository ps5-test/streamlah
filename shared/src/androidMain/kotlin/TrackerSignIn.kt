package com.moviesstreaming

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * The service's own page for signing in to a tracker (TMDB, AniList, MyAnimeList). Its page is shown in a full-screen
 * dialog; the callback address is caught before it loads so the token or code goes back to the tracker.
 */
internal suspend fun trackerSignIn(activity: WeakReference<Activity>?, name: String, url: String, back: String): String? = withContext(Dispatchers.Main) {
    val a = activity?.get() ?: return@withContext null
    if (a.isFinishing || a.isDestroyed) return@withContext null
    val done = CompletableDeferred<String?>()
    val d = a.resources.displayMetrics.density
    val said = TextView(a).apply {
        text = tr("Sign in to {1}. Back leaves.", name)
        setTextColor(0xFFF5F1E8.toInt())
        textSize = 14f
        setPadding((22 * d).toInt(), (18 * d).toInt(), (22 * d).toInt(), (14 * d).toInt())
    }
    val page = runCatching {
        WebView(a).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            settings.setSupportMultipleWindows(false)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult) = true.also { r.cancel() }
                override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult) = true.also { r.cancel() }
                override fun onJsPrompt(v: WebView?, u: String?, m: String?, def: String?, r: JsPromptResult) = true.also { r.cancel() }
                override fun onPermissionRequest(r: PermissionRequest) = r.deny()
            }
        }
    }.getOrNull() ?: return@withContext null
    fun theirs(u: String) = u == back || u.startsWith("$back/") || u.startsWith("$back?") || u.startsWith("$back#")
    fun got(u: String?) { if (u != null && theirs(u) && !done.isCompleted) done.complete(u) }
    page.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            val u = r.url.toString()
            if (theirs(u)) { got(u); return true }
            return r.url.scheme !in setOf("http", "https")
        }
        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(v: WebView, u: String): Boolean {
            if (theirs(u)) { got(u); return true }
            return android.net.Uri.parse(u).scheme !in setOf("http", "https")
        }
        override fun onPageStarted(v: WebView, u: String, icon: Bitmap?) { if (theirs(u)) { v.stopLoading(); got(u) } }
        override fun doUpdateVisitedHistory(v: WebView, u: String, reload: Boolean) { got(u) }
        override fun onPageFinished(v: WebView, u: String) { got(v.url ?: u) }
        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
            if (r.isForMainFrame && !theirs(r.url.toString())) said.text = tr("This sign-in page didn't load. Check the connection and try again. Back leaves.")
        }
        override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { done.complete(null); return true }
    }
    // So that the person chooses the account rather than reusing an old cookie.
    runCatching {
        val jar = CookieManager.getInstance()
        jar.getCookie(url)?.split(';')?.forEach { c ->
            val n = c.substringBefore('=').trim()
            if (n.isNotEmpty()) jar.setCookie(url, "$n=; Max-Age=0; Path=/")
        }
    }
    var dialog: Dialog? = null
    try {
        dialog = object : Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (event.action == KeyEvent.ACTION_UP) dismiss(); return true }
                return super.dispatchKeyEvent(event)
            }
        }
        dialog.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF17191E.toInt())
            addView(said)
            addView(FrameLayout(a).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { done.complete(null) }
        dialog.show()
        page.loadUrl(url)
        return@withContext done.await()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { dialog?.dismiss() }
        runCatching { page.stopLoading(); page.destroy() }
    }
}
