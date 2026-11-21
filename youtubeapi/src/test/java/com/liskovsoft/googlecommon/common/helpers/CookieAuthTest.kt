package com.liskovsoft.googlecommon.common.helpers

import android.app.Application
import com.liskovsoft.sharedutils.okhttp.AccountRouteTag
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * UltimateTube(cookie-auth): the debug-only measurement build of contract revision 10 §6b.
 * Which requests get the WebView session, and that nothing logs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CookieAuthTest {
    private val sapisid = "sEcReTsApIsId123AbC"
    private val cookies = "YSC=y1; SID=sidSecret987; SAPISID=$sapisid; LOGIN_INFO=loginSecret555"
    private val sources = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() {
        CookieAuth.disable()
        CookieAuth.clock = { System.currentTimeMillis() / 1000 }
        RetrofitOkHttpHelper.authHeaders.clear()
    }

    private fun enable(value: String? = cookies) {
        CookieAuth.enable { origin -> sources += origin; value }
        CookieAuth.clock = { 1_759_000_000L }
    }

    @Test
    fun disabledIsInertEverywhere() {
        assertFalse(CookieAuth.isEnabled())
        assertFalse(CookieAuth.hasSession())
        val browse = request("https://www.youtube.com/youtubei/v1/browse")
        assertSame(browse, CookieAuth.decorate(browse))
    }

    @Test
    fun sessionNeedsTheSapisidCookie() {
        enable("YSC=y1; VISITOR_INFO1_LIVE=v")
        assertFalse(CookieAuth.hasSession())
        enable("__Secure-3PAPISID=$sapisid")
        assertTrue(CookieAuth.hasSession())
        enable()
        assertTrue(CookieAuth.hasSession())
    }

    @Test
    fun unavailableWebViewReadsAsNoSessionNow() {
        CookieAuth.enable { throw IllegalStateException("WebView updating") }
        assertFalse(CookieAuth.hasSession())
        val browse = request("https://www.youtube.com/youtubei/v1/browse")
        assertSame(browse, CookieAuth.decorate(browse))
    }

    @Test
    fun browseGetsCookieAndAWwwOriginHash() {
        enable()
        val out = CookieAuth.decorate(request("https://www.youtube.com/youtubei/v1/browse"))
        assertEquals(cookies, out.header("Cookie"))
        assertEquals("SAPISIDHASH 1759000000_" + sha1("1759000000 $sapisid https://www.youtube.com"),
            out.header("Authorization"))
        assertEquals("https://www.youtube.com", out.header("X-Origin"))
        assertEquals("0", out.header("X-Goog-AuthUser"))
        assertEquals(listOf("https://www.youtube.com"), sources.distinct())
    }

    @Test
    fun musicRoutesHashWithTheMusicOrigin() {
        enable()
        val out = CookieAuth.decorate(Request.Builder().url("https://music.youtube.com/youtubei/v1/browse")
            .header("Origin", "https://music.youtube.com").post("{}".toRequestBody()).build())
        assertEquals("SAPISIDHASH 1759000000_" + sha1("1759000000 $sapisid https://music.youtube.com"),
            out.header("Authorization"))
        assertNull(out.header("X-Origin")) // it declared its Origin
        assertTrue(sources.contains("https://music.youtube.com"))
    }

    @Test
    fun playerOnlyWithTheAccountRouteTag() {
        enable()
        val anonymous = request("https://www.youtube.com/youtubei/v1/player")
        assertSame(anonymous, CookieAuth.decorate(anonymous))
        val account = anonymous.newBuilder().tag(AccountRouteTag::class.java, AccountRouteTag.INSTANCE).build()
        assertEquals(cookies, CookieAuth.decorate(account).header("Cookie"))
    }

    @Test
    fun neverPoTokenVisitorDriveOtherHostsOrAnExistingAuthorization() {
        enable()
        for (url in listOf(
            "https://www.youtube.com/youtubei/v1/att/get?prettyPrint=false",
            "https://www.youtube.com/youtubei/v1/visitor_id",
            "https://www.googleapis.com/drive/v3/files",
            "https://www.googleapis.com/upload/drive/v3/files",
            "https://youtubei.googleapis.com/youtubei/v1/reel/reel_item_watch",
            "https://www.youtube.com/api/stats/watchtime",
            "https://clients1.google.com/complete/search",
            "https://www.youtube.com/watch?v=abc",
        )) {
            val r = request(url)
            assertSame(url, r, CookieAuth.decorate(r))
        }
        val oauth = request("https://www.youtube.com/youtubei/v1/browse").newBuilder()
            .header("Authorization", "Bearer device-code").build()
        assertSame(oauth, CookieAuth.decorate(oauth))
    }

    /**
     * The API interceptor itself: the session goes on account routes only, honours the skip-auth
     * list and the /player mark, and no log line of the call carries a cookie or hash value.
     */
    @Test
    fun apiInterceptorAddsTheSessionOnlyWhereAuthHeadersWouldApply_andLogsNoValue() {
        enable()
        ShadowLog.clear()
        val seen = CopyOnWriteArrayList<Request>()
        val client = RetrofitOkHttpHelper.client.newBuilder()
            .addInterceptor(Interceptor { chain -> seen += chain.request(); ok(chain.request()) })
            .build()

        // A browse on the account branch.
        client.newCall(request("https://www.youtube.com/youtubei/v1/browse")).execute().close()
        // The same browse on the skip-auth list (an anonymous route).
        val skipped = request("https://www.youtube.com/youtubei/v1/browse")
        RetrofitOkHttpHelper.addAuthSkip(skipped)
        client.newCall(skipped).execute().close()
        // /player: unmarked (anonymous lane), then marked by VideoInfoService (account lane).
        client.newCall(request("https://www.youtube.com/youtubei/v1/player")).execute().close()
        val marked = request("https://www.youtube.com/youtubei/v1/player")
        RetrofitOkHttpHelper.markAccountRoute(marked)
        client.newCall(marked).execute().close()
        // The visitor_id call (on the youtubei branch) never.
        client.newCall(request("https://www.youtube.com/youtubei/v1/visitor_id")).execute().close()

        assertEquals(5, seen.size)
        assertTrue(seen[0].header("Authorization")!!.startsWith("SAPISIDHASH "))
        assertEquals(cookies, seen[0].header("Cookie"))
        assertNull(seen[1].header("Cookie"))
        assertNull(seen[1].header("Authorization"))
        assertNull(seen[2].header("Cookie"))
        assertNull(seen[2].tag(AccountRouteTag::class.java))
        assertEquals(cookies, seen[3].header("Cookie"))
        assertSame(AccountRouteTag.INSTANCE, seen[3].tag(AccountRouteTag::class.java))
        assertNull(seen[4].header("Cookie"))

        val logs = ShadowLog.getLogs().joinToString("\n") { it.msg ?: "" }
        for (secret in listOf(sapisid, "sidSecret987", "loginSecret555", "SAPISIDHASH", "SAPISID=")) {
            assertFalse("log carries $secret", logs.contains(secret))
        }
        assertTrue("the call was logged at all", logs.contains("api-http"))
    }

    @Test
    fun deviceCodeAccountPresentKeepsTheCookieOut() {
        enable()
        RetrofitOkHttpHelper.authHeaders["Authorization"] = "Bearer device-code"
        val seen = CopyOnWriteArrayList<Request>()
        val client = RetrofitOkHttpHelper.client.newBuilder()
            .addInterceptor(Interceptor { chain -> seen += chain.request(); ok(chain.request()) })
            .build()
        client.newCall(request("https://www.youtube.com/youtubei/v1/browse")).execute().close()
        assertEquals("Bearer device-code", seen[0].header("Authorization"))
        assertNull(seen[0].header("Cookie"))
    }

    private fun request(url: String): Request = Request.Builder().url(url)
        .header("X-Goog-Visitor-Id", "visitor-fixture")
        .post("{\"context\":{}}".toRequestBody("application/json".toMediaType()))
        .build()

    private fun ok(request: Request): Response = Response.Builder().request(request).protocol(Protocol.HTTP_2)
        .code(200).message("OK").body("{}".toResponseBody("application/json".toMediaType())).build()

    private fun sha1(text: String): String = MessageDigest.getInstance("SHA-1")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
