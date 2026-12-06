package com.mango.messenger.ui.conversation

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mango.core.datastore.MediaNetwork
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun rememberMediaNetwork(): MediaNetwork {
    val context=LocalContext.current.applicationContext
    val changes=remember(context) { callbackFlow {
        val cm=context.getSystemService(ConnectivityManager::class.java)
        fun emitCurrent() {
            val caps=cm.getNetworkCapabilities(cm.activeNetwork)
            trySend(MediaNetwork(
                connected=caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true,
                wifi=caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true,
                metered=cm.isActiveNetworkMetered,
                roaming=if(android.os.Build.VERSION.SDK_INT>=28) caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)!=true
                    else cm.activeNetworkInfo?.isRoaming ?: true,
            ))
        }
        val callback=object:ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network:Network)=emitCurrent()
            override fun onCapabilitiesChanged(network:Network,caps:NetworkCapabilities)=emitCurrent()
            override fun onLost(network:Network)=emitCurrent()
        }
        cm.registerDefaultNetworkCallback(callback)
        emitCurrent()
        awaitClose {cm.unregisterNetworkCallback(callback)}
    }.distinctUntilChanged() }
    val state=changes.collectAsStateWithLifecycle(initialValue=MediaNetwork()).value
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Observe STOPPED as well: lifecycle-aware collection would retain STARTED
    // while suspended and leave a previously permitted download running.
    val stage by lifecycle.currentStateFlow.collectAsState()
    return if(stage.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) state else MediaNetwork()
}
