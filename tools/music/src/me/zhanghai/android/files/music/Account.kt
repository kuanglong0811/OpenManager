/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import java.security.MessageDigest

/**
 * The session of YouTube Music of the person, who signs in on the page of Google (see
 * [SignInView]): what is kept is its cookie, never the password, and it only goes to YouTube.
 */
internal class Account(private val memory: YouTube.Memory) {
    val isIn: Boolean get() = memory.get(COOKIE) != null

    /** YouTube no longer knows the session: it has to be started again. */
    @Volatile
    var isExpired = false

    var name: String?
        get() = memory.get(NAME)
        set(value) = memory.set(NAME, value)

    var visitor: String?
        get() = memory.get(VISITOR)
        set(value) = memory.set(VISITOR, value)

    /** The channel chosen, if it is not the one of the account itself. */
    val channel: String? get() = memory.get(CHANNEL)

    /** What is heard is told to the account, which recommends by it. */
    var isReporting: Boolean
        get() = memory.get(REPORTING) != "false"
        set(value) = memory.set(REPORTING, value.toString())

    fun start(cookie: String, visitor: String?, session: String?) {
        memory.set(COOKIE, cookie)
        memory.set(VISITOR, visitor)
        memory.set(CHANNEL, channelOf(session))
        isExpired = false
    }

    fun end() {
        for (key in listOf(COOKIE, VISITOR, CHANNEL, NAME)) memory.set(key, null)
        isExpired = false
    }

    fun headers(origin: String): Map<String, String> {
        val cookie = memory.get(COOKIE) ?: return emptyMap()
        val headers = mutableMapOf("Cookie" to cookie, "X-Origin" to origin, "X-Goog-AuthUser" to "0")
        secretOf(cookie)?.let { headers["Authorization"] = authorization(it, origin, System.currentTimeMillis() / 1000) }
        return headers
    }

    companion object {
        private const val COOKIE = "accountCookie"
        private const val VISITOR = "accountVisitor"
        private const val CHANNEL = "accountChannel"
        private const val NAME = "accountName"
        private const val REPORTING = "accountReporting"

        /** The cookie that proves the session, or null if there is none: nobody has signed in yet. */
        fun secretOf(cookie: String): String? {
            val all = cookie.split(';').associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
            return listOf("SAPISID", "__Secure-3PAPISID").firstNotNullOfOrNull { all[it]?.ifEmpty { null } }
        }

        fun authorization(secret: String, origin: String, seconds: Long): String {
            val hash = MessageDigest.getInstance("SHA-1").digest("$seconds $secret $origin".toByteArray())
            return "SAPISIDHASH ${seconds}_" + hash.joinToString("") { "%02x".format(it) }
        }

        /** "channel||account" for one that is not the account's own; "account||" otherwise. */
        fun channelOf(session: String?): String? {
            val parts = session?.split("||") ?: return null
            return parts[0].takeIf { parts.size > 1 && parts[1].isNotBlank() && it.isNotBlank() }
        }
    }
}
