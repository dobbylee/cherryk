package io.github.dobbylee.cherryk.platform.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpSession
import org.slf4j.LoggerFactory
import org.springframework.web.util.WebUtils

/**
 * Hides the servlet session. Spring MVC and Spring Security ask for it on almost every
 * request, which would read, prolong, and depend on the Spring Session row of a browser
 * that signed in before the token sign-in. Remove together with Spring Session.
 */
class SessionlessRequest(
    request: HttpServletRequest,
) : HttpServletRequestWrapper(request) {
    override fun getSession(): HttpSession = throw noSessions()

    override fun getSession(create: Boolean): HttpSession? = if (create) throw noSessions() else null

    override fun getRequestedSessionId(): String? = null

    override fun isRequestedSessionIdValid() = false

    override fun changeSessionId(): String = throw noSessions()

    internal fun endHiddenSession() {
        (request as HttpServletRequest).getSession(false)?.invalidate()
    }

    private fun noSessions() = IllegalStateException("Servlet sessions are not used.")
}

/**
 * Ends the session a browser may still have from before the token sign-in. Nothing
 * accepts such a session any more, so a failure is only logged: the sign-in or sign-out
 * that calls this is already stored and must be answered.
 */
fun HttpServletRequest.endServletSession() {
    try {
        WebUtils.getNativeRequest(this, SessionlessRequest::class.java)?.endHiddenSession()
    } catch (exception: RuntimeException) {
        logger.warn("An old session could not be ended ({}).", exception.javaClass.simpleName)
    }
}

private val logger = LoggerFactory.getLogger(SessionlessRequest::class.java)
