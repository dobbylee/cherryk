package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.platform.web.SessionlessRequest
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

class SessionlessRequestFilter : OncePerRequestFilter() {
    // The error page is a new pass through the filters with the original request.
    override fun shouldNotFilterErrorDispatch() = false

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) = filterChain.doFilter(SessionlessRequest(request), response)
}
