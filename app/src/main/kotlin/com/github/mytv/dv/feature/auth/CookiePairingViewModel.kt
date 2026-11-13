package com.github.mytv.dv.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.mytv.dv.auth.SessionCookie
import com.github.mytv.dv.auth.pairing.CookiePairingServer
import com.github.mytv.dv.auth.pairing.PairingAddress
import com.github.mytv.dv.auth.pairing.PairingExpiredException
import com.github.mytv.dv.auth.pairing.PairingUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

class CookiePairingUiState(
    val isVisible: Boolean = false,
    val isStarting: Boolean = false,
    val address: PairingAddress? = null,
    val error: String? = null,
) {
    override fun toString() = "CookiePairingUiState([REDACTED])"
}

/** Lifetime follows the foreground pairing dialog, never the application process. */
class CookiePairingViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(CookiePairingUiState())
    val state = mutableState.asStateFlow()
    private var pairingJob: Job? = null

    fun start(onCookie: (SessionCookie) -> Unit) {
        val previous = pairingJob
        previous?.cancel()
        mutableState.value = CookiePairingUiState(isVisible = true, isStarting = true)
        pairingJob = viewModelScope.launch {
            previous?.join()
            var server: CookiePairingServer? = null
            try {
                val host = withContext(Dispatchers.IO) { findLocalAddress() }
                    ?: throw PairingUnavailableException()
                server = CookiePairingServer(host)
                val address = server.start()
                mutableState.value = CookiePairingUiState(isVisible = true, address = address)
                val cookie = server.awaitCookie()
                mutableState.value = CookiePairingUiState()
                onCookie(cookie)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: PairingExpiredException) {
                mutableState.value = CookiePairingUiState(isVisible = true, error = "配对已过期，请重新生成二维码")
            } catch (_: Exception) {
                mutableState.value = CookiePairingUiState(isVisible = true, error = "无法启动配对，请确认电视已连接局域网")
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { server?.close() }
            }
        }
    }

    fun close() {
        pairingJob?.cancel()
        mutableState.value = CookiePairingUiState()
    }

    private fun findLocalAddress(): String? {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        val candidates = interfaces.mapNotNull { networkInterface ->
            runCatching {
                NetworkInterfaceCandidate(
                    name = networkInterface.name.orEmpty(),
                    isUp = networkInterface.isUp,
                    isLoopback = networkInterface.isLoopback,
                    isPointToPoint = networkInterface.isPointToPoint,
                    isVirtual = networkInterface.isVirtual,
                    ipv4Addresses = networkInterface.inetAddresses.toList().filterIsInstance<Inet4Address>(),
                )
            }.getOrNull()
        }
        return selectLocalLanAddress(candidates)
    }

    internal data class NetworkInterfaceCandidate(
        val name: String,
        val isUp: Boolean,
        val isLoopback: Boolean,
        val isPointToPoint: Boolean,
        val isVirtual: Boolean,
        val ipv4Addresses: List<Inet4Address>,
    )

    internal companion object {
        private val TUNNEL_NAME_PREFIXES = listOf(
            "tun",
            "tap",
            "ppp",
            "utun",
            "vpn",
            "wg",
            "clat",
            "dummy",
        )

        private val PREFERRED_LAN_PREFIXES = listOf(
            "wlan",
            "eth",
            "en",
        )

        private val SECONDARY_LAN_PREFIXES = listOf(
            "ap",
            "br",
            "rndis",
            "usb",
        )

        internal fun selectLocalLanAddress(candidates: List<NetworkInterfaceCandidate>): String? = candidates
            .asSequence()
            .filter { candidate ->
                val lowerName = candidate.name.lowercase()
                candidate.isUp &&
                    !candidate.isLoopback &&
                    !candidate.isPointToPoint &&
                    !candidate.isVirtual &&
                    TUNNEL_NAME_PREFIXES.none { prefix -> lowerName.startsWith(prefix) }
            }
            .sortedBy { candidate ->
                val lowerName = candidate.name.lowercase()
                when {
                    PREFERRED_LAN_PREFIXES.any { lowerName.startsWith(it) } -> 0
                    SECONDARY_LAN_PREFIXES.any { lowerName.startsWith(it) } -> 1
                    else -> 2
                }
            }
            .flatMap { it.ipv4Addresses.asSequence() }
            .firstOrNull { address ->
                address.isSiteLocalAddress &&
                    !address.isLoopbackAddress &&
                    !address.isLinkLocalAddress &&
                    !address.isMulticastAddress
            }
            ?.hostAddress
    }
}
