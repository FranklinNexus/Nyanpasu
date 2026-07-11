package com.kuroshimira.nyanpasu.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 当前网络路由：用于镜像顺序、超时与 Pixiv 解析策略。 */
enum class NetworkRoute {
    OFFLINE,
    /** 有 INTERNET 但未 VALIDATED：登录页、受限路由或弱网常见，不宜过早放弃。 */
    RESTRICTED,
    METERED,
    VPN,
    NORMAL,
}

object NetworkEnvironment {

    private const val LOLICON = "https://api.lolicon.app/setu/v2"
    private const val YETAL = "https://api.yetal.ml/setu/v2"

    fun classify(context: Context): NetworkRoute {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return NetworkRoute.OFFLINE
        val caps = cm.getNetworkCapabilities(network) ?: return NetworkRoute.OFFLINE
        val transportKey =
            listOf(
                NetworkCapabilities.TRANSPORT_VPN,
                NetworkCapabilities.TRANSPORT_WIFI,
                NetworkCapabilities.TRANSPORT_CELLULAR,
                NetworkCapabilities.TRANSPORT_ETHERNET,
            ).filter(caps::hasTransport).joinToString(",")
        val proxyKey = cm.defaultProxy?.let { "${it.host}:${it.port}" }.orEmpty()
        EndpointHealthTracker.switchSession(
            "$network|transport=$transportKey|validated=" +
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) +
                "|proxy=$proxyKey",
        )
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return NetworkRoute.OFFLINE
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            return NetworkRoute.VPN
        }
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            return if (cm.isActiveNetworkMetered) NetworkRoute.METERED else NetworkRoute.NORMAL
        }
        return NetworkRoute.RESTRICTED
    }

    /** 不按 VPN 国家猜路由；冷启动从官方源开始，随后由实测健康度重排。 */
    fun loliconMirrorOrder(route: NetworkRoute): List<String> =
        EndpointHealthTracker.rank(
            when (route) {
                NetworkRoute.RESTRICTED,
                NetworkRoute.VPN,
                NetworkRoute.METERED,
                NetworkRoute.NORMAL,
                NetworkRoute.OFFLINE
                -> listOf(LOLICON, YETAL)
            },
        )

    /** 仅未验证网络以镜像为冷启动先验；VPN 不等同于某个国家或固定分流规则。 */
    fun preferPixivMirrorFirst(route: NetworkRoute): Boolean =
        route == NetworkRoute.RESTRICTED

    fun logLabel(route: NetworkRoute): String = route.name.lowercase()
}
