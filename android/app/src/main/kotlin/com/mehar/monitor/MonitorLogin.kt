package com.mehar.monitor

import android.content.Context
import android.os.Build
import com.mehar.monitor.data.FirebaseBody
import com.mehar.monitor.data.Role
import com.mehar.monitor.data.attempt

/** Runs in the :mon process. Exchanges a Firebase ID token for a monitoring session, once. */
object MonitorLogin {
    @Volatile private var busy = false
    suspend fun ensure(ctx: Context, idToken: String?): Role {
        val app = ctx.app
        if (app.store.role.value != Role.NONE && app.store.access != null) {
            if (app.store.role.value == Role.PARENT) app.repo.open()
            return app.store.role.value
        }
        if (idToken.isNullOrBlank() || busy) return app.store.role.value
        busy = true
        try {
            val r = attempt { app.net.api.firebaseLogin(FirebaseBody(idToken, "${Build.MANUFACTURER} ${Build.MODEL}".take(80), "Android ${Build.VERSION.RELEASE}", app.store.installId)) }.getOrNull() ?: return Role.NONE
            if (r.role == "parent") { app.store.signIn(Role.PARENT, r.access, r.refresh, r.user?.name ?: "Parent", r.user?.email ?: ""); app.repo.open() }
            else app.store.signIn(Role.DEVICE, r.access, r.refresh, r.parentName ?: "", "")
            return app.store.role.value
        } finally { busy = false }
    }
}
