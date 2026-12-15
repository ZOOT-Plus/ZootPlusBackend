package plus.maa.backend.filter

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.filter.ShallowEtagHeaderFilter
import org.springframework.web.util.ContentCachingResponseWrapper
import java.io.IOException
import java.io.InputStream

/** 先缓冲 JSON 响应以确定 Content-Length，让容器按 min-response-size 判断是否压缩。 */
@Component
@ConditionalOnProperty(name = ["server.compression.enabled"], havingValue = "true")
class ContentLengthRepairFilter : ShallowEtagHeaderFilter() {
    @Throws(ServletException::class, IOException::class)
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        if (response is ContentCachingResponseWrapper) {
            filterChain.doFilter(request, response)
        } else {
            super.doFilterInternal(request, response, filterChain)
        }
    }

    override fun isEligibleForEtag(
        request: HttpServletRequest,
        response: HttpServletResponse,
        responseStatusCode: Int,
        inputStream: InputStream,
    ) = false
}
