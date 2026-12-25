package io.github.dobbylee.cherryk.support

import java.net.CookieManager
import java.net.HttpCookie
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals

/** Applies cookie paths and expiry like a browser but stops at every redirect. */
class TestBrowser(
    private val port: Int,
) {
    private val cookies = CookieManager()
    private val http = HttpClient.newBuilder().cookieHandler(cookies).build()
    val receivedCookies = mutableSetOf<String>()

    fun cookie(name: String): String? = stored(name)?.value

    /** Replaces or, with null, removes a cookie the server set for [path]. */
    fun setCookie(
        name: String,
        value: String?,
        path: String,
    ) {
        stored(name)?.let { cookies.cookieStore.remove(null, it) }
        if (value != null) {
            val cookie = HttpCookie(name, value)
            cookie.version = 0
            // CookieManager stores localhost this way, and only an equal cookie is replaced or cleared.
            cookie.domain = "localhost.local"
            cookie.path = path
            cookies.cookieStore.add(uri(path), cookie)
        }
    }

    fun startLogin(): URI = visit(uri("/api/auth/login/google"))

    fun finishLogin(authorization: URI): String = follow(visit(authorization))

    fun follow(callback: URI): String = visit(callback).let { "${it.path}?${it.query.orEmpty()}" }

    /** Follows one redirect and returns where it leads. */
    fun visit(uri: URI): URI {
        val response = send("GET", uri)
        assertEquals(302, response.statusCode(), uri.path)
        return uri.resolve(response.headers().firstValue("Location").get())
    }

    fun get(path: String): HttpResponse<String> = send("GET", uri(path))

    /** Repeats the CSRF cookie in a header, as the web client does. */
    fun post(path: String): HttpResponse<String> = send("POST", uri(path))

    fun uri(path: String) = URI("http://localhost:$port$path")

    private fun send(
        method: String,
        uri: URI,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody())
        cookie("XSRF-TOKEN")?.takeIf { method != "GET" }?.let { request.header("X-XSRF-TOKEN", it) }
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        receivedCookies += response.headers().allValues("Set-Cookie").map { it.substringBefore('=') }
        return response
    }

    private fun stored(name: String): HttpCookie? = cookies.cookieStore.cookies.singleOrNull { it.name == name }
}
