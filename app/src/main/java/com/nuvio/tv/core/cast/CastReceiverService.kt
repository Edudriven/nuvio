package com.nuvio.tv.core.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nuvio.tv.MainActivity
import com.nuvio.tv.R
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.domain.model.AuthState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class CastReceiverService : Service() {

    @Inject lateinit var authManager: AuthManager
    @Inject lateinit var castCoordinator: TvCastCoordinator

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: CastReceiverServer? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var authObserverJob: Job? = null
    private var lastAdvertisedHash: String? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
        startServerIfNeeded()
        observeAccountForNsd()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        startServerIfNeeded()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        authObserverJob?.cancel()
        unregisterNsd()
        runCatching { server?.stop() }
        server = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "TV Cast Receiver",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Nuvio TV Cast")
            .setContentText("Ready to receive playback on Wi-Fi")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startServerIfNeeded() {
        if (server?.isAlive == true) return
        val newServer = CastReceiverServer(
            port = 0,
            coordinator = castCoordinator,
            onBringToFront = ::bringMainActivityToFront,
        )
        runCatching {
            newServer.start()
            server = newServer
            Log.d(TAG, "CastReceiverServer listening on port ${newServer.listeningPort}")
        }.onFailure { error ->
            Log.e(TAG, "Failed to start CastReceiverServer", error)
        }
    }

    private fun observeAccountForNsd() {
        authObserverJob?.cancel()
        authObserverJob = serviceScope.launch {
            authManager.authState.collectLatest { state ->
                if (state is AuthState.FullAccount) {
                    val accountHash = castCoordinator.currentAccountHash()
                    if (accountHash != null && accountHash != lastAdvertisedHash) {
                        registerNsd(accountHash)
                    }
                } else {
                    unregisterNsd()
                }
            }
        }
    }

    private fun registerNsd(accountHash: String) {
        val port = server?.listeningPort ?: return
        if (port <= 0) return

        unregisterNsd()
        val manager = (getSystemService(Context.NSD_SERVICE) as? NsdManager)?.also {
            nsdManager = it
        } ?: return

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "${castCoordinator.deviceName}-${accountHash.take(4)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("account", accountHash)
            setAttribute("name", castCoordinator.deviceName)
            setAttribute("v", "1")
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                lastAdvertisedHash = accountHash
                Log.d(TAG, "NSD registered: ${info.serviceName} on port $port")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.d(TAG, "NSD unregistered: ${info.serviceName}")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD unregistration failed: $errorCode")
            }
        }

        registrationListener = listener
        runCatching {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { error ->
            Log.e(TAG, "Failed to register NSD service", error)
        }
    }

    private fun unregisterNsd() {
        lastAdvertisedHash = null
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching {
            nsdManager?.unregisterService(listener)
        }
    }

    private fun bringMainActivityToFront() {
        if (castCoordinator.isMainActivityResumed) {
            Log.d(TAG, "MainActivity already resumed; skipping startActivity")
            return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
            putExtra(EXTRA_CAST_LAUNCH, true)
        }
        runCatching {
            startActivity(intent)
        }.onFailure { error ->
            Log.e(TAG, "Failed to bring MainActivity to front for cast", error)
        }
    }

    companion object {
        private const val TAG = "CastReceiverService"
        private const val CHANNEL_ID = "nuvio_tv_cast_receiver"
        private const val NOTIFICATION_ID = 4207
        const val SERVICE_TYPE = "_nuvio-cast._tcp."
        const val EXTRA_CAST_LAUNCH = "castLaunch"

        fun start(context: Context) {
            val intent = Intent(context, CastReceiverService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { error ->
                Log.w(TAG, "Unable to start CastReceiverService: ${error.message}")
            }
        }
    }
}
