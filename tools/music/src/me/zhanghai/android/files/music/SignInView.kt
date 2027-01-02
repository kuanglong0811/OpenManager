/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * The page where Google asks who the person is. [onSession] is told the cookie of YouTube Music
 * once there is one, and nothing of it stays in the pages that the app shows.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
internal class SignInView(activity: Activity, private val onSession: (String) -> Unit) : WebView(activity) {
    private val cookies = CookieManager.getInstance()
    private var isDone = false

    init {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        // Google does not let anybody in from what says that it is part of an app.
        settings.userAgentString = settings.userAgentString.replace("; wv", "")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                check()
                // Not to another app: the session has to be of here.
                return isDone || request.url.scheme != "https"
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = check()

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = check()

            override fun onPageFinished(view: WebView, url: String) {
                check()
                val host = Uri.parse(url).host.orEmpty()
                // It ended somewhere else: the cookie is of YouTube Music.
                if (!isDone && (host == "myaccount.google.com" || host == "www.youtube.com" || host == "m.youtube.com")) loadUrl(MUSIC)
            }
        }
        cookies.removeAllCookies {
            if (isDone) return@removeAllCookies
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(this, true)
            loadUrl(START)
        }
    }

    private fun check() {
        if (isDone) return
        val cookie = cookies.getCookie(MUSIC) ?: return
        if (Account.secretOf(cookie) == null) return
        isDone = true
        stopLoading()
        onSession(cookie)
    }

    fun close() {
        isDone = true
        stopLoading()
        cookies.removeAllCookies(null)
        cookies.flush()
        destroy()
    }

    companion object {
        private const val MUSIC = "https://music.youtube.com/"
        private const val START = "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"
    }
}
