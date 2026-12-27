package com.deepugupta.wispr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

object Clip {
    fun copy(ctx: Context, text: String): Boolean {
        val app = ctx.applicationContext
        val r = Runnable {
            try {
                val clip = ClipData.newPlainText("Wispr", text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                }
                app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            } catch (e: Exception) {
                // ignore
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) r.run() else Handler(Looper.getMainLooper()).post(r)
        return true
    }
}
