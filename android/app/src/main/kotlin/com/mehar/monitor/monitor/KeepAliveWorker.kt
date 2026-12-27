package com.mehar.monitor.monitor

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mehar.monitor.app
import com.mehar.monitor.data.Role
import java.util.concurrent.TimeUnit

/** Android/OEM battery managers sometimes kill the service. This restarts it so the monitored phone stays online. */
class KeepAliveWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        if (app.store.role.value == Role.DEVICE && app.store.monitoringOn) MonitorService.start(applicationContext, visible = false)
        return Result.success()
    }
    companion object {
        private const val NAME = "keepalive"
        fun start(c: Context) { try { WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<KeepAliveWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()) } catch (e: Throwable) { android.util.Log.e("KeepAliveWorker", "start failed", e) } }
        fun stop(c: Context) { try { WorkManager.getInstance(c).cancelUniqueWork(NAME) } catch (e: Throwable) { android.util.Log.e("KeepAliveWorker", "stop failed", e) } }
    }
}
