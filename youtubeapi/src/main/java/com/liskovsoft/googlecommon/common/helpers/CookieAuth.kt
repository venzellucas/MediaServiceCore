package com.liskovsoft.googlecommon.common.helpers

import com.liskovsoft.sharedutils.okhttp.AccountRouteTag
import okhttp3.HttpUrl
import okhttp3.Request
import java.security.MessageDigest

/**
 * UltimateTube(cookie-auth): the debug-only MEASUREMENT build of contract revision 10 §6b.
 *
 * The app enables it only in a debug build with `debug.arc.cookie_auth=1`, handing over a
 * [CookieSource] that reads the WebView CookieManager. Nothing here stores, logs or copies the
 * session: the cookie string is read per request, used for one header pair and dropped.
 *
 * - [hasSession]: the engine (VideoInfoService.hasAuthentication) and the app (isSigned) see
 *   themselves signed in while a SAPISID cookie is present.
 * - [decorate]: adds `Cookie` + `Authorization: SAPISIDHASH` only to ACCOUNT ROUTES - InnerTube on
 *   www/m/music.youtube.com, never the PO-token `att/get` or `visitor_id`, and a `/player` only
 *   with the [AccountRouteTag] VideoInfoService sets when the planner route carries the account.
 *   The skip-auth decision (authSkipList) is the caller's.
 *
 * Disabled (every release build, and debug without the property) every method is a no-op.
 */
object CookieAuth {
    const val WWW_ORIGIN = "https://www.youtube.com"
    const val MUSIC_ORIGIN = "https://music.youtube.com"
    private val ACCOUNT_HOSTS = setOf("www.youtube.com", "m.youtube.com", "music.youtube.com")
    private const val PLAYER_PATH = "/youtubei/v1/player"

    /** The WebView session's `Cookie` header for an origin, or null (none, or WebView unavailable). */
    fun interface CookieSource {
        fun cookies(origin: String): String?
    }

    @Volatile
    private var source: CookieSource? = null

    /** Seam for tests: seconds since the epoch. */
    @JvmStatic
    @Volatile
    internal var clock: () -> Long = { System.currentTimeMillis() / 1000 }

    @JvmStatic
    fun enable(source: CookieSource) {
        this.source = source
    }

    @JvmStatic
    fun disable() {
        source = null
    }

    @JvmStatic
    fun isEnabled(): Boolean = source != null

    /** Enabled and the YouTube session cookie is there. A WebView failure reads as no session now. */
    @JvmStatic
    fun hasSession(): Boolean = sapisid(cookiesFor(WWW_ORIGIN)) != null

    /** §6b: does this URL's route carry the account (given the /player tag)? */
    @JvmStatic
    fun isAccountRoute(url: HttpUrl, accountTagged: Boolean): Boolean {
        val path = url.encodedPath
        if (!url.isHttps || url.host !in ACCOUNT_HOSTS || !path.startsWith("/youtubei/v1/")
            || path.endsWith("/att/get") || path.endsWith("/visitor_id")) {
            return false
        }
        return path != PLAYER_PATH || accountTagged
    }

    /**
     * The request with the session added when it is an account route and the session is there;
     * otherwise the same request. A request that already carries an Authorization (the
     * device-code account, which must be removed before measuring) is left alone.
     */
    @JvmStatic
    fun decorate(request: Request): Request {
        val builder = request.newBuilder()
        return if (addSession(request, builder)) builder.build() else request
    }

    /** As [decorate], writing into [builder] (the API interceptor's); true when it added the session. */
    @JvmStatic
    fun addSession(request: Request, builder: Request.Builder): Boolean {
        if (source == null || request.header("Authorization") != null) return false
        if (!isAccountRoute(request.url, request.tag(AccountRouteTag::class.java) != null)) return false
        val origin = originFor(request)
        val cookies = cookiesFor(origin) ?: return false
        val sapisid = sapisid(cookies) ?: return false
        val existing = request.header("Cookie")
        builder.header("Cookie", if (existing.isNullOrEmpty()) cookies else "$existing; $cookies")
        builder.header("Authorization", sapisidHash(sapisid, origin, clock()))
        if (request.header("Origin") == null && request.header("X-Origin") == null) {
            builder.header("X-Origin", origin)
        }
        if (request.header("X-Goog-AuthUser") == null) {
            builder.header("X-Goog-AuthUser", "0")
        }
        return true
    }

    /** The hash's origin: the request's own YouTube Origin, else music or www by host. */
    internal fun originFor(request: Request): String {
        val declared = request.header("Origin") ?: request.header("X-Origin")
        if (declared != null && declared in setOf(WWW_ORIGIN, MUSIC_ORIGIN, "https://m.youtube.com")) {
            return declared
        }
        return if (request.url.host == "music.youtube.com") MUSIC_ORIGIN else WWW_ORIGIN
    }

    internal fun sapisidHash(sapisid: String, origin: String, epochSeconds: Long): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest("$epochSeconds $sapisid $origin".toByteArray(Charsets.UTF_8))
        return "SAPISIDHASH ${epochSeconds}_" + digest.joinToString("") { "%02x".format(it) }
    }

    internal fun sapisid(cookies: String?): String? {
        if (cookies.isNullOrEmpty()) return null
        var secure: String? = null
        for (part in cookies.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (value.isEmpty()) continue
            if (name == "SAPISID") return value
            if (name == "__Secure-3PAPISID") secure = value
        }
        return secure
    }

    private fun cookiesFor(origin: String): String? {
        val current = source ?: return null
        return try {
            current.cookies(origin)
        } catch (_: Throwable) {
            null // §6a: WebView unavailable means "session unavailable now", not signed out
        }
    }
}
