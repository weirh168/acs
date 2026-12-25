package com.wangzan101.mika.about

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** 自动下载复用更新任务；进程存活时离开前台仍继续，回来再看结果。 */
internal class AutomaticUpdates(context: Context, private val updater: ApkUpdater) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val prefs = context.getSharedPreferences("automatic-updates", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled = _enabled.asStateFlow()
    private val _ready = MutableStateFlow<ReleaseInfo?>(null)
    val ready = _ready.asStateFlow()
    private var dismissedUrl: String? = null
    /** 自动下载当前绑定的网络与对应的安装包 URL:网络换了(比如 Wi-Fi 掉到流量)要作废旧连接重下。 */
    private var startedNetwork: Network? = null
    private var startedUrl: String? = null

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
        _enabled.value = enabled
        if (!enabled) _ready.value = null
    }

    fun dismiss(release: ReleaseInfo) {
        dismissedUrl = release.apkUrl
        if (_ready.value?.apkUrl == dismissedUrl) _ready.value = null
    }

    suspend fun watch(updates: StateFlow<UpdateState>) {
        combine(enabled, updates, internetNetworks()) { on, state, internet ->
            state.update?.takeIf { on && it.apkUrl != null } to internet
        }.distinctUntilChanged().collectLatest { (release, internet) ->
            if (_ready.value?.apkUrl != release?.apkUrl) _ready.value = null
            if (release == null || release.apkUrl == dismissedUrl) return@collectLatest
            try {
                if (internet != null) {
                    // 同一份下载但网络换了(例如 Wi-Fi 断开切到蜂窝):上一份绑在旧网络上的连接会一直读不到数据,
                    // 取消后在新网络上重下;不能只调 download()——它还处在 Downloading 时会直接跳过。
                    if (startedUrl == release.apkUrl && startedNetwork != null && startedNetwork !== internet) {
                        withContext(Dispatchers.IO) { updater.cancel() }
                    }
                    startedNetwork = internet
                    startedUrl = release.apkUrl
                    withContext(Dispatchers.IO) { updater.download(release, internet) }
                }
                while (true) {
                    when (withContext(Dispatchers.IO) { updater.state(release).phase }) {
                        DownloadPhase.Ready -> {
                            if (enabled.value && release.apkUrl != dismissedUrl) _ready.value = release
                            break
                        }
                        DownloadPhase.Downloading, DownloadPhase.Paused -> delay(1000)
                        DownloadPhase.Idle, DownloadPhase.Failed -> break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MikaAutoUpdate", "Could not download update ${release.version}", e)
            }
        }
    }

    private fun internetNetworks() = callbackFlow<Network?> {
        fun caps(network: Network): NetworkCapabilities? = connectivity.getNetworkCapabilities(network)
        // 默认网络优先(没有 VPN 时就是 Wi-Fi 或蜂窝);开着 VPN 时默认网络本身不带 NOT_VPN,
        // 这里退到任意一张带 INTERNET 且不是 VPN 的网络(底层蜂窝/Wi-Fi),不然纯流量+VPN 永远下载不了。
        fun best(): Network? =
            connectivity.activeNetwork?.takeIf { caps(it)?.isPhysicalInternet() == true }
                ?: connectivity.allNetworks.firstOrNull { caps(it)?.isPhysicalInternet() == true }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(best())
            }

            override fun onAvailable(network: Network) {
                trySend(best())
            }

            override fun onLost(network: Network) {
                trySend(best())
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching { connectivity.registerNetworkCallback(request, callback) }.isSuccess
        if (!registered) runCatching { connectivity.registerDefaultNetworkCallback(callback) }
        trySend(best())
        awaitClose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }.distinctUntilChanged()

    private fun NetworkCapabilities.isPhysicalInternet(): Boolean =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
}
