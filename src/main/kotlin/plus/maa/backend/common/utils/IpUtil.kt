package plus.maa.backend.common.utils

import java.net.InetAddress
import java.net.UnknownHostException

object IpUtil {
    fun getIpAddr(remoteAddr: String, header: (String) -> String?): String {
        var ip = header("x-forwarded-for")
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = header("Proxy-Client-IP")
        }
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = header("WL-Proxy-Client-IP")
        }
        if (ip.isNullOrEmpty() || "unknown".equals(ip, ignoreCase = true)) {
            ip = remoteAddr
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
