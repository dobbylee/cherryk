package io.github.dobbylee.cherryk.support

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.core.AuthorizationGrantType
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback stand-in for Google that enforces what a login depends on: client
 * authentication, single-use codes, the exact redirect URI, and the PKCE challenge.
 */
class FakeOidcProvider(
    private val issuer: String,
) : AutoCloseable {
    private val signingKey = RSAKeyGenerator(2048).keyID("fake").generate()
    private val pendingLogins = ConcurrentHashMap<String, Map<String, String>>()
    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/authorize", ::authorize)
            createContext("/token", ::token)
            createContext("/jwks") { it.respond(200, JWKSet(signingKey.toPublicJWK()).toString()) }
            createContext("/userinfo") { it.respond(200, json(profile())) }
            start()
        }
    private val origin = "http://127.0.0.1:${server.address.port}"

    val tokenRequests = AtomicInteger()
    val issuedSecrets: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    var subject = ""

    @Volatile
    var email = ""

    /** Claims that differ between the signed ID token and the unsigned user info response. */
    @Volatile
    var idTokenOnly: Map<String, Any?> = emptyMap()

    fun registration(registrationId: String): ClientRegistration =
        ClientRegistration
            .withRegistrationId(registrationId)
            .clientId(CLIENT_ID)
            .clientSecret(CLIENT_SECRET)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/api/auth/callback/{registrationId}")
            .scope("openid", "profile", "email")
            .authorizationUri("$origin/authorize")
            .tokenUri("$origin/token")
            .jwkSetUri("$origin/jwks")
            .userInfoUri("$origin/userinfo")
            .userNameAttributeName("sub")
            .build()

    override fun close() = server.stop(0)

    /** Starts over as a new learner. */
    fun reset() {
        subject = "google-${UUID.randomUUID()}"
        email = "$subject@example.com"
        idTokenOnly = emptyMap()
        tokenRequests.set(0)
        issuedSecrets.clear()
    }

    private fun authorize(exchange: HttpExchange) {
        val login = form(exchange.requestURI.rawQuery)
        if (login["code_challenge_method"] != "S256" || login["client_id"] != CLIENT_ID || login["response_type"] != "code") {
            return exchange.respond(400, json(mapOf("error" to "invalid_request")))
        }
        val code = secret("code")
        pendingLogins[code] = login
        exchange.responseHeaders.add("Location", "${login["redirect_uri"]}?code=$code&state=${login["state"]}")
        exchange.respond(302, "")
    }

    private fun token(exchange: HttpExchange) {
        tokenRequests.incrementAndGet()
        val request = form(exchange.requestBody.readAllBytes().decodeToString())
        val credentials = Base64.getEncoder().encodeToString("$CLIENT_ID:$CLIENT_SECRET".toByteArray())
        val login = pendingLogins.remove(request["code"])
        if (
            exchange.requestHeaders.getFirst("Authorization") != "Basic $credentials" ||
            login == null ||
            request["redirect_uri"] != login["redirect_uri"] ||
            request["code_verifier"]?.let(::sha256) != login["code_challenge"]
        ) {
            return exchange.respond(400, json(mapOf("error" to "invalid_grant")))
        }
        exchange.respond(
            200,
            json(
                mapOf(
                    "access_token" to secret("access"),
                    "refresh_token" to secret("refresh"),
                    "id_token" to idToken(login["nonce"]),
                    "token_type" to "Bearer",
                    "expires_in" to 3600,
                    "scope" to "openid profile email",
                ),
            ),
        )
    }

    private fun idToken(nonce: String?): String {
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
        (profile() + idTokenOnly).forEach(claims::claim)
        claims
            .issuer(issuer)
            .audience(CLIENT_ID)
            .claim("nonce", nonce)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(3600)))
        return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.keyID).build(), claims.build())
            .apply { sign(RSASSASigner(signingKey)) }
            .serialize()
            .also(issuedSecrets::add)
    }

    private fun profile() =
        mapOf("sub" to subject, "email" to email, "email_verified" to true, "name" to "Fake provider learner")

    private fun secret(kind: String) = "$kind-${UUID.randomUUID()}".also(issuedSecrets::add)

    private fun json(value: Map<String, Any>) = jacksonObjectMapper().writeValueAsString(value)

    private fun HttpExchange.respond(
        status: Int,
        body: String,
    ) = use {
        responseHeaders.add("Content-Type", "application/json")
        val bytes = body.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.write(bytes)
    }

    private companion object {
        const val CLIENT_ID = "fake-client"
        const val CLIENT_SECRET = "fake-client-secret"
    }
}

fun sha256(value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

/** Decodes a query string or form body whose names do not repeat. */
fun form(encoded: String): Map<String, String> =
    encoded.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to
            URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
    }
