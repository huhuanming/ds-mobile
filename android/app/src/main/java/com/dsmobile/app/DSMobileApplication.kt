package com.dsmobile.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.dsmobile.app.store.ApkUpdater
import com.dsmobile.app.store.AppViewModel
import com.dsmobile.app.store.RelayNoticeDelivery
import kotlinx.coroutines.sync.Mutex

class DSMobileApplication : Application() {
    private val sessionStore = ViewModelStore()
    private val session = lazy {
        ViewModelProvider(
            sessionStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(this),
        )[AppViewModel::class]
    }

    internal val apkUpdater by lazy { ApkUpdater(this) }
    val viewModel: AppViewModel get() = session.value
    val hasRelayClient: Boolean get() = session.isInitialized() && session.value.hasRelayClient
    internal val relayNotices by lazy { RelayNoticeDelivery(this) }
    val relayAccess = Mutex()
}
