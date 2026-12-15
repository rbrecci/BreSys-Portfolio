package com.saker.bresys.core.weather

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Uma assinatura por processo, mantida pelo DataModule. */
class WeatherConnectivity(context: Context) {
  private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
  private val connected = MutableStateFlow(false)
  val online: StateFlow<Boolean> = connected.asStateFlow()
  private var currentNetwork: Network? = null

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      currentNetwork = network
      connected.value = false
    }

    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
      if (network == currentNetwork) connected.value = capabilities.hasInternet()
    }

    override fun onLost(network: Network) {
      if (network == currentNetwork) {
        currentNetwork = null
        connected.value = false
      }
    }
  }

  init {
    try {
      currentNetwork = manager?.activeNetwork
      connected.value = currentNetwork?.let { manager?.getNetworkCapabilities(it)?.hasInternet() } == true
      manager?.registerDefaultNetworkCallback(callback)
    } catch (_: SecurityException) {
      currentNetwork = null
      connected.value = false
    }
  }

  private fun NetworkCapabilities.hasInternet(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
      hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
