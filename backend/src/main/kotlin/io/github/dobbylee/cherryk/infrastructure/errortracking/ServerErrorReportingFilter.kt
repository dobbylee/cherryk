package io.github.dobbylee.cherryk.infrastructure.errortracking

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.apache.coyote.BadRequestException
import org.apache.tomcat.util.http.InvalidParameterException
import org.springframework.http.HttpStatus
import org.springframework.web.context.request.async.AsyncRequestNotUsableException
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.DispatcherServlet
import org.springframework.web.servlet.HandlerMapping

/**
 * Hands over the exception behind a 5xx response once per request. Exception handlers turn
 * most failures into responses, so unhandled exceptions alone would miss them;
 * Spring MVC exposes the original exception it resolved as a request attribute.
 */
class ServerErrorReportingFilter(
    private val errorTracking: SentryErrorTracking,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        try {
            filterChain.doFilter(request, response)
        } catch (exception: Throwable) {
            report(request, HttpStatus.INTERNAL_SERVER_ERROR.value(), exception)
            throw exception
        }
        if (response.status >= HttpStatus.INTERNAL_SERVER_ERROR.value()) {
            val resolved = request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE) as? Throwable ?: return
            report(request, response.status, resolved)
        }
    }

    private fun report(
        request: HttpServletRequest,
        status: Int,
        exception: Throwable,
    ) {
        if (exception.causeChain().any(::isCausedByClient)) {
            return
        }
        errorTracking.report(
            exception,
            FailedRequest(
                method = request.method,
                pathTemplate = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) as? String,
                status = status,
            ),
        )
    }

    /**
     * Matches Tomcat types only. Spring's DisconnectedClientHelper also matches
     * "connection reset" messages, which would hide failures of our own providers.
     */
    private fun isCausedByClient(exception: Throwable): Boolean =
        // ClientAbortException, for a client that disconnected, extends BadRequestException.
        exception is BadRequestException ||
            exception is AsyncRequestNotUsableException ||
            (exception is InvalidParameterException && exception.errorCode < HttpStatus.INTERNAL_SERVER_ERROR.value())
}
