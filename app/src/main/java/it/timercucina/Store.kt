package it.timercucina

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import org.json.JSONObject
import java.io.File
import java.util.Locale

object Store {
    private val BUNDLED = listOf("ossobuco-risotto.json")

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "ricette")
        d.mkdirs()
        return d
    }

    // Le ricette incluse nell'app vengono aggiornate a ogni avvio.
    // Le ricette importate dall'utente non vengono mai toccate.
    fun seed(ctx: Context) {
        try {
            File(dir(ctx), "prova-rapida.json").delete()
        } catch (e: Exception) {
        }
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

    fun isBundled(id: String): Boolean = BUNDLED.contains("$id.json")

    fun save(ctx: Context, r: JSONObject) {
        File(dir(ctx), r.getString("id") + ".json").writeText(r.toString(2), Charsets.UTF_8)
    }

    fun delete(ctx: Context, id: String) {
        try {
            File(dir(ctx), "$id.json").delete()
        } catch (e: Exception) {
        }
    }

    fun prefs(ctx: Context) = ctx.getSharedPreferences("timer", Context.MODE_PRIVATE)
}

object Notif {
    const val CH = "timer_cucina_v1"
    const val CH_WARN = "timer_cucina_avviso_v1"

    fun channel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CH) == null) {
            val ch = NotificationChannel(CH, "Fasi di cucina (suoneria)", NotificationManager.IMPORTANCE_HIGH)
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
        if (nm.getNotificationChannel(CH_WARN) == null) {
            val ch = NotificationChannel(CH_WARN, "Avvisi prima della fine (bip)", NotificationManager.IMPORTANCE_HIGH)
            ch.setSound(null, null)
            ch.enableVibration(true)
            ch.vibrationPattern = longArrayOf(0, 200, 100, 200)
            nm.createNotificationChannel(ch)
        }
    }
}
