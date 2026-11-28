package it.timercucina

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.util.Locale

object Store {
    private val BUNDLED = listOf("ossobuco-risotto.json", "prova-rapida.json")

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "ricette")
        d.mkdirs()
        return d
    }

    // Le ricette incluse nell'app vengono aggiornate a ogni avvio.
    // Le ricette importate dall'utente non vengono mai toccate.
    fun seed(ctx: Context) {
        for (name in BUNDLED) {
            try {
                val txt = ctx.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
                File(dir(ctx), name).writeText(txt, Charsets.UTF_8)
            } catch (e: Exception) {
            }
        }
    }

    fun list(ctx: Context): List<JSONObject> {
        val files = (dir(ctx).listFiles() ?: emptyArray()).filter { it.extension == "json" }.sortedBy { it.name }
        val out = ArrayList<JSONObject>()
        for (f in files) {
            try {
                out.add(JSONObject(f.readText(Charsets.UTF_8)))
            } catch (e: Exception) {
            }
        }
        return out
    }

    fun saveNew(ctx: Context, r: JSONObject) {
        var id = r.optString("id", "")
        if (id.isBlank()) id = r.optString("titolo", "ricetta")
        id = id.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (id.isBlank()) id = "ricetta"
        if (File(dir(ctx), "$id.json").exists()) id = id + "-" + (System.currentTimeMillis() / 1000)
        r.put("id", id)
        File(dir(ctx), "$id.json").writeText(r.toString(2), Charsets.UTF_8)
    }

    fun prefs(ctx: Context) = ctx.getSharedPreferences("timer", Context.MODE_PRIVATE)
}

object Notif {
    const val CH = "timer_cucina_v1"

    fun channel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CH) != null) return
        val ch = NotificationChannel(CH, "Fasi di cucina", NotificationManager.IMPORTANCE_HIGH)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val attr = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        ch.setSound(uri, attr)
        ch.enableVibration(true)
        ch.vibrationPattern = longArrayOf(0, 500, 300, 500, 300, 500)
        nm.createNotificationChannel(ch)
    }
}

object Alarms {
    private fun pi(ctx: Context, code: Int, title: String, text: String): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
        i.putExtra("code", code)
        i.putExtra("title", title)
        i.putExtra("text", text)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun set(ctx: Context, code: Int, whenMs: Long, title: String, text: String) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(ctx, code, title, text)
        try {
            val show = PendingIntent.getActivity(ctx, 9999, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(whenMs, show), p)
        } catch (e: Exception) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, p)
                Toast.makeText(ctx, "Sveglia non esatta: puo' ritardare di qualche minuto", Toast.LENGTH_LONG).show()
            } catch (e2: Exception) {
                Toast.makeText(ctx, "Impossibile programmare il suono", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun cancel(ctx: Context, code: Int) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val p = pi(ctx, code, "", "")
            am.cancel(p)
            p.cancel()
        } catch (e: Exception) {
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        try {
            Notif.channel(ctx)
            val code = intent.getIntExtra("code", 0)
            val title = intent.getStringExtra("title") ?: "Timer cucina"
            val text = intent.getStringExtra("text") ?: ""
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(ctx, Notif.CH)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_ALARM)
                .build()
            n.flags = n.flags or Notification.FLAG_INSISTENT
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(code, n)
        } catch (e: Exception) {
        }
    }
}
