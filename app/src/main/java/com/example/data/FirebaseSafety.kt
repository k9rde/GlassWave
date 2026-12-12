package com.example.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.google.firebase.FirebaseApp

object FirebaseSafety {

    fun ensureFirebaseInitialized(context: Context): Boolean {
        val appCtx = context.applicationContext
        return try {
            if (FirebaseApp.getApps(appCtx).isNotEmpty()) {
                true
            } else {
                FirebaseApp.initializeApp(appCtx) != null
            }
        } catch (e: Exception) {
            Log.w("FirebaseSafety", "Firebase not configured; falling back to local mode: ${e.message}")
            false
        }
    }

    fun getWebClientId(context: Context): String? {
        val resId = context.resources.getIdentifier(
            "default_web_client_id",
            "string",
            context.packageName
        )
        if (resId == 0) return null
        return runCatching { context.getString(resId) }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    fun getFirestoreDatabaseId(context: Context): String? {
        val resId = context.resources.getIdentifier(
            "firestore_database_id",
            "string",
            context.packageName
        )
        if (resId == 0) return null
        return runCatching { context.getString(resId) }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }
}

tailrec fun Context.findActivity(): Activity? {
    return when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
