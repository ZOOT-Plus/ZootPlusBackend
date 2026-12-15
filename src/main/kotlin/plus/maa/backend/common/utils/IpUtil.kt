package plus.maa.backend.common.utils

import jakarta.servlet.http.HttpServletRequest
import java.net.InetAddress
import java.net.UnknownHostException

object IpUtil {
    fun getIpAddr(request: HttpServletRequest): String {
        var ip = request.getHeader("x-forwarded-for")
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = request.getHeader("Proxy-Client-IP")
        }
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = request.getHeader("WL-Proxy-Client-IP")
        }
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = request.remoteAddr
            if (ip == "127.0.0.1") {
                val inet: InetAddress?
                try {
                    inet = InetAddress.getLocalHost()
                    ip = inet.hostAddress
                } catch (ignored: UnknownHostException) {
                }
            }
        }
        if (ip != null && ip.length > 15) {
            if (ip.indexOf(",") > 0) {
                ip = ip.substringBefore(",")
            }
        }
        return ip
    }
}
