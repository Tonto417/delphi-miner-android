package com.delphi.miner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MinerForegroundService : Service() {
    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var loopJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        startForeground(101, buildStatusNotification("Delphi Miner active — polling markets..."))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DelphiMiner::WakeLock").apply {
                acquire(12 * 60 * 60 * 1000L)
            }
        }

        MinerStore.setRunning(true)
        if (loopJob == null) {
            loopJob = scope.launch {
                while (isActive) {
                    val cfg = MinerStore.loadConfig(applicationContext)
                    try {
                        runSingleCycle(cfg)
                    } catch (e: Exception) {
                        MinerStore.addLog("Cycle error: ${e.message}")
                    }
                    delay(cfg.pollIntervalSec * 1000L)
                }
            }
        }
        return START_STICKY
    }

    private fun runSingleCycle(cfg: MinerConfig) {
        if (cfg.apiKey.isBlank()) {
            MinerStore.addLog("Missing API key — add it in Settings tab.")
            return
        }

        val limits = DelphiApiClient.fetchLimits(cfg)
        val quotaText = if (limits != null) "${limits.submitsLeftThisHour}/${limits.submitsPerHour}" else "?/5"
        val markets = DelphiApiClient.fetchOpenMarkets()
        val newDrops = MinerStore.registerKnownMarkets(applicationContext, markets.map { it.marketId })
        MinerStore.updateCycleSummary(quotaText, markets, applicationContext)

        if (newDrops.isNotEmpty()) {
            val msg = "T+0 NEW DROPS: ${newDrops.size} market(s)!"
            MinerStore.addLog(msg)
            postAlertNotification("New Delphi Market Drop", msg)
        }

        if (limits != null && limits.submitsLeftThisHour <= 0) {
            MinerStore.addLog("Quota exhausted ($quotaText). Waiting for reset.")
            return
        }

        val dropSet = newDrops.toSet()
        val prioritized = markets.filter { dropSet.contains(it.marketId) } +
            markets.filter { !dropSet.contains(it.marketId) && MinerStore.getLockedDirection(applicationContext, it.marketId) == null }

        var submitted = 0
        for (m in prioritized.take(12)) {
            if (submitted >= 2) break
            val isDrop = dropSet.contains(m.marketId)
            val entry = DelphiApiClient.fetchEntryState(cfg, m.marketId)
            if (entry != null) {
                if (!entry.canSubmit || entry.remainingOnMarket <= 0) continue
                if (entry.strikesInWindow >= 7) {
                    MinerStore.addLog("SAFETY STOP: 24h strikes = ${entry.strikesInWindow}")
                    return
                }
                if (!isDrop && entry.potRemainingUsdce < 15.0) continue
            }

            val finding = MinerEngine.checkTelemetry(m) ?: MinerEngine.checkFreshVerifiedNews(m, 3) ?: continue
            if (MinerStore.getSubmittedUrls(applicationContext, m.marketId).contains(finding.primaryUrl)) continue
            if (!DelphiApiClient.isUrlReachable(finding.primaryUrl)) continue

            val (ok, info) = DelphiApiClient.submitEvidence(cfg, finding)
            if (ok) {
                submitted++
                MinerStore.setLockedDirection(applicationContext, m.marketId, finding.direction)
                MinerStore.recordSubmittedUrl(applicationContext, m.marketId, finding.primaryUrl)
                val logLine = "SUBMITTED ${m.marketId.take(10)}... (${finding.direction}): $info"
                MinerStore.addLog(logLine)
                postAlertNotification("Delphi Evidence Submitted", logLine)
            } else {
                MinerStore.addLog("Submit failed ${m.marketId.take(10)}...: $info")
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("delphi_miner_status", "Delphi Miner Service", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel("delphi_miner_alerts", "Delphi Miner Alerts", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun buildStatusNotification(text: String): Notification {
        return NotificationCompat.Builder(this, "delphi_miner_status")
            .setContentTitle("Delphi Miner")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }

    private fun postAlertNotification(title: String, body: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n = NotificationCompat.Builder(this, "delphi_miner_alerts")
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 10000).toInt(), n)
    }

    override fun onDestroy() {
        MinerStore.setRunning(false)
        loopJob?.cancel()
        serviceJob.cancel()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
