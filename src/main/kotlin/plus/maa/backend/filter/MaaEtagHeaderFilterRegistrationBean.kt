package plus.maa.backend.filter

import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.web.filter.ShallowEtagHeaderFilter
import java.io.InputStream

@Component
class MaaEtagHeaderFilterRegistrationBean : FilterRegistrationBean<Filter>(MaaEtagHeaderFilter()) {
    init {
        urlPatterns = ETAG_URI
    }

    private class MaaEtagHeaderFilter : ShallowEtagHeaderFilter() {
        override fun initFilterBean() {
            // Etag 必须使用弱校验才能与自动压缩兼容
            isWriteWeakETag = true
        }

        override fun isEligibleForEtag(
            request: HttpServletRequest,
            response: HttpServletResponse,
            responseStatusCode: Int,
            inputStream: InputStream,
        ): Boolean {
            if (super.isEligibleForEtag(request, response, responseStatusCode, inputStream)) {
                val cacheControl = response.getHeader(HttpHeaders.CACHE_CONTROL)
                if (cacheControl == null) {
                    response.setHeader(HttpHeaders.CACHE_CONTROL, CACHE_HEAD)
                }
                return true
            }

            return false
        }

        companion object {
            private const val CACHE_HEAD = "private, no-cache, max-age=0, must-revalidate"
        }
    }

    companion object {
        private val ETAG_URI =
            setOf(
                "/arknights/level",
                "/copilot/query",
            )
    }
}
