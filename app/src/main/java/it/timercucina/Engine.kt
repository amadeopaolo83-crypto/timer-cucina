package it.timercucina

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/*
 * Stato della preparazione (salvato in "run"):
 *  id, f (fattore persone), serve, start (inizio previsto del primo passo),
 *  t0[i]  = istante in cui hai premuto FATTO sul passo i (0 = non ancora)
 *  dn[i]  = passo chiuso a mano (per i passi senza timer)
 *  ext[i] = minuti extra aggiunti al timer del passo i
 * Un passo con timer e' finito quando t0 + durata e' passato: lo stato si ricava
 * dagli orari, quindi funziona anche con l'app chiusa.
 */
object Engine {
    const val ACTION_FATTO = "it.timercucina.FATTO"
    private val qRe = Regex("\\{([0-9]+(?:[.,][0-9]+)?)\\s*([A-Za-z]*)\\}")

    // ---------- formattazione e scala quantita' ----------

    fun fmtQ(d: Double): String {
        if (d >= 10.0) return Math.round(d).toString()
        val r = Math.round(d * 100.0) / 100.0
        if (r == Math.floor(r)) return r.toLong().toString()
        return String.format(Locale.ITALY, "%.2f", r).trimEnd('0')
    }

    fun scaleText(t: String, factor: Double): String =
        qRe.replace(t) { m ->
            val v = m.groupValues[1].replace(',', '.').toDouble() * factor
            val u = m.groupValues[2]
            fmtQ(v) + (if (u.isNotEmpty()) " " + u else "")
        }

    fun ingLines(rec: JSONObject, factor: Double): List<String> {
        val out = ArrayList<String>()
        val ing = rec.optJSONArray("ingredienti") ?: return out
        for (i in 0 until ing.length()) {
            val o = ing.getJSONObject(i)
            val q = o.optDouble("qta", 0.0)
            val u = o.optString("unita", "")
            val n = o.optString("nome", "")
            if (q > 0.0) {
                out.add(fmtQ(q * factor) + (if (u.isNotBlank()) " " + u else "") + " " + n)
            } else {
                out.add("q.b. " + n)
            }
        }
        return out
    }

    // ---------- stato ----------

    fun loadRun(ctx: Context): JSONObject? {
        val s = Store.prefs(ctx).getString("run", null) ?: return null
        return try {
            JSONObject(s)
        } catch (e: Exception) {
            null
        }
    }

    fun saveRun(ctx: Context, r: JSONObject?) {
        val e = Store.prefs(ctx).edit()
        if (r == null) e.remove("run") else e.putString("run", r.toString())
        e.apply()
    }

    fun recipe(ctx: Context, run: JSONObject): JSONObject? =
        Store.list(ctx).firstOrNull { it.optString("id") == run.optString("id") }

    // durata in minuti di ogni passo (timer che parte con FATTO)
    fun durs(rec: JSONObject): DoubleArray {
        val f = rec.getJSONArray("fasi")
        val n = f.length()
        val out = DoubleArray(n)
        for (i in 0 until n) {
            val o = f.getJSONObject(i)
            if (o.has("durata_min")) {
                out[i] = Math.max(0.0, o.optDouble("durata_min", 0.0))
            } else if (o.has("min_prima")) {
                val a = o.optDouble("min_prima", 0.0)
                val b = if (i + 1 < n) f.getJSONObject(i + 1).optDouble("min_prima", 0.0) else 0.0
                out[i] = Math.max(0.0, a - b)
            }
        }
        return out
    }

    // secondi di preavviso prima della fine del timer (0 = nessun avviso)
    fun warnSec(rec: JSONObject, i: Int, dMin: Double): Int {
        val o = rec.getJSONArray("fasi").getJSONObject(i)
        if (o.has("avviso_sec")) return o.optInt("avviso_sec", 0)
        if (dMin >= 10.0) return 60
        if (dMin >= 1.0) return 30
        return 0
    }

    fun prepMin(rec: JSONObject): Double = rec.optDouble("preparazione_min", 30.0)

    fun warnCode(i: Int) = 200 + i
    fun endCode(i: Int) = 300 + i

    fun endMs(run: JSONObject, d: DoubleArray, i: Int): Long {
        val t0 = run.getJSONArray("t0").getLong(i)
        val ext = run.getJSONArray("ext").optDouble(i, 0.0)
        return t0 + ((d[i] + ext) * 60000.0).toLong()
    }

    fun finished(run: JSONObject, d: DoubleArray, i: Int, now: Long): Boolean {
        if (run.getJSONArray("dn").getBoolean(i)) return true
        val t0 = run.getJSONArray("t0").getLong(i)
        return t0 > 0L && now >= endMs(run, d, i)
    }

    // primo passo non ancora finito (-1 = tutto finito)
    fun current(run: JSONObject, d: DoubleArray, now: Long): Int {
        for (i in d.indices) {
            if (!finished(run, d, i, now)) return i
        }
        return -1
    }

    // inizio e fine previsti di ogni passo non finito
    fun plan(run: JSONObject, d: DoubleArray, now: Long, cur: Int): Pair<LongArray, LongArray> {
        val n = d.size
        val starts = LongArray(n)
        val ends = LongArray(n)
        val t0 = run.getJSONArray("t0")
        val ext = run.getJSONArray("ext")
        var cursor = now
        val from = run.optInt("from", 0)
        if (cur == from && t0.getLong(from) == 0L) cursor = Math.max(now, run.optLong("start", now))
        for (i in 0 until n) {
            if (finished(run, d, i, now)) continue
            val running = t0.getLong(i) > 0L
            val s = if (running) t0.getLong(i) else cursor
            val e = if (running) endMs(run, d, i) else s + ((d[i] + ext.optDouble(i, 0.0)) * 60000.0).toLong()
            starts[i] = s
            ends[i] = e
            cursor = e
        }
        return Pair(starts, ends)
    }

    // il passo successivo si mostra con la descrizione poco prima della fine del timer
    fun previewVisible(run: JSONObject, rec: JSONObject, d: DoubleArray, cur: Int, now: Long): Boolean {
        if (cur < 0 || cur + 1 >= d.size) return false
        if (run.getJSONArray("t0").getLong(cur) == 0L) return false
        val w = warnSec(rec, cur, d[cur])
        val sec = if (w > 0) w else 15
        return endMs(run, d, cur) - now <= sec * 1000L
    }

    // ---------- azioni ----------

    private fun nm(ctx: Context): NotificationManager =
        ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun clearPending(ctx: Context, cur: Int, first: Int) {
        val n = nm(ctx)
        if (cur == first) {
            Alarms.cancel(ctx, 1)
            Alarms.cancel(ctx, 2)
            n.cancel(1)
            n.cancel(2)
        } else {
            n.cancel(endCode(cur - 1))
            n.cancel(warnCode(cur - 1))
        }
    }

    fun cancelAll(ctx: Context, count: Int) {
        val n = nm(ctx)
        Alarms.cancel(ctx, 1)
        Alarms.cancel(ctx, 2)
        n.cancel(1)
        n.cancel(2)
        for (i in 0 until count) {
            Alarms.cancel(ctx, warnCode(i))
            Alarms.cancel(ctx, endCode(i))
            n.cancel(warnCode(i))
            n.cancel(endCode(i))
        }
    }

    // avviso "prepara la linea" e suoneria di inizio del primo passo
    fun scheduleStart(ctx: Context, rec: JSONObject, run: JSONObject) {
        val f = run.optDouble("f", 1.0)
        val start = run.getLong("start")
        val now = System.currentTimeMillis()
        val first = rec.getJSONArray("fasi").getJSONObject(run.optInt("from", 0))
        val prep = prepMin(rec)
        val pt = start - (prep * 60000.0).toLong()
        if (prep > 0.0 && pt > now) {
            val txt = "Prepara la linea. Ingredienti: " + ingLines(rec, f).joinToString(", ")
            Alarms.set(ctx, 1, pt, "Tra " + fmtQ(prep) + " minuti si parte", txt, "prep", false)
        }
        if (start > now) {
            val txt = scaleText(first.optString("testo"), f) + " Premi FATTO quando inizi."
            Alarms.set(ctx, 2, start, "Si parte: " + first.optString("titolo"), txt, "ring", true)
        }
    }

    // avviso (bip) e suoneria di fine per il passo i, appena premuto FATTO
    fun scheduleStep(ctx: Context, rec: JSONObject, run: JSONObject, i: Int) {
        val d = durs(rec)
        val fasi = rec.getJSONArray("fasi")
        val f = run.optDouble("f", 1.0)
        val now = System.currentTimeMillis()
        val end = endMs(run, d, i)
        val w = warnSec(rec, i, d[i])
        val nx: JSONObject? = if (i + 1 < fasi.length()) fasi.getJSONObject(i + 1) else null
        if (w > 0 && end - w * 1000L > now) {
            val quando = if (w >= 60) "Tra " + (w / 60) + " min" else "Tra " + w + " secondi"
            val title = if (nx != null) quando + ": " + nx.optString("titolo") else quando + ": finito"
            val text = if (nx != null) scaleText(nx.optString("testo"), f) else "Quasi fatto."
            Alarms.set(ctx, warnCode(i), end - w * 1000L, title, text, "warn", false)
        }
        if (end > now) {
            val title = if (nx != null) "Ora: " + nx.optString("titolo") else "Finito! Buon appetito"
            val text = if (nx != null) scaleText(nx.optString("testo"), f) + " Premi FATTO quando inizi." else ""
            Alarms.set(ctx, endCode(i), end, title, text, "ring", nx != null)
        }
    }

    // FATTO: il passo corrente e' iniziato, parte il suo timer
    fun fatto(ctx: Context): Boolean {
        val run = loadRun(ctx) ?: return false
        val rec = recipe(ctx, run) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(run, d, now)
        if (cur < 0) return false
        val t0 = run.getJSONArray("t0")
        val dn = run.getJSONArray("dn")
        if (t0.getLong(cur) > 0L) return false
        clearPending(ctx, cur, run.optInt("from", 0))
        if (d[cur] <= 0.0) {
            dn.put(cur, true)
            saveRun(ctx, run)
        } else {
            t0.put(cur, now)
            saveRun(ctx, run)
            scheduleStep(ctx, rec, run, cur)
        }
        return true
    }

    // salta il timer in corso
    fun skip(ctx: Context): Boolean {
        val run = loadRun(ctx) ?: return false
        val rec = recipe(ctx, run) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(run, d, now)
        if (cur < 0) return false
        val t0 = run.getJSONArray("t0")
        if (t0.getLong(cur) == 0L) return false
        Alarms.cancel(ctx, warnCode(cur))
        Alarms.cancel(ctx, endCode(cur))
        val tot = ((d[cur] + run.getJSONArray("ext").optDouble(cur, 0.0)) * 60000.0).toLong()
        t0.put(cur, now - tot - 1000L)
        saveRun(ctx, run)
        return true
    }

    // piu' tempo: +min al timer in corso, oppure rimanda l'inizio se non e' ancora partito
    fun extend(ctx: Context, min: Double): Boolean {
        val run = loadRun(ctx) ?: return false
        val rec = recipe(ctx, run) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(run, d, now)
        if (cur < 0) return false
        val t0 = run.getJSONArray("t0")
        if (t0.getLong(cur) > 0L) {
            val ext = run.getJSONArray("ext")
            ext.put(cur, ext.optDouble(cur, 0.0) + min)
            Alarms.cancel(ctx, warnCode(cur))
            Alarms.cancel(ctx, endCode(cur))
            saveRun(ctx, run)
            scheduleStep(ctx, rec, run, cur)
            return true
        }
        if (cur == run.optInt("from", 0)) {
            run.put("start", run.getLong("start") + (min * 60000.0).toLong())
            Alarms.cancel(ctx, 1)
            Alarms.cancel(ctx, 2)
            saveRun(ctx, run)
            scheduleStart(ctx, rec, run)
            return true
        }
        return false
    }
}

object Alarms {
    private fun pi(ctx: Context, code: Int, title: String, text: String, kind: String, act: Boolean): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
        i.putExtra("code", code)
        i.putExtra("title", title)
        i.putExtra("text", text)
        i.putExtra("kind", kind)
        i.putExtra("act", act)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun set(ctx: Context, code: Int, whenMs: Long, title: String, text: String, kind: String, act: Boolean) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(ctx, code, title, text, kind, act)
        try {
            val show = PendingIntent.getActivity(ctx, 9999, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(whenMs, show), p)
        } catch (e: Exception) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, p)
                Toast.makeText(ctx, "Sveglia non esatta: può ritardare di qualche minuto", Toast.LENGTH_LONG).show()
            } catch (e2: Exception) {
                Toast.makeText(ctx, "Impossibile programmare il suono", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun cancel(ctx: Context, code: Int) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val p = pi(ctx, code, "", "", "ring", false)
            am.cancel(p)
            p.cancel()
        } catch (e: Exception) {
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Engine.ACTION_FATTO) {
            try {
                Engine.fatto(ctx)
                val n = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                n.cancel(intent.getIntExtra("code", 0))
            } catch (e: Exception) {
            }
            return
        }
        try {
            Notif.channel(ctx)
            val code = intent.getIntExtra("code", 0)
            val kind = intent.getStringExtra("kind") ?: "ring"
            val act = intent.getBooleanExtra("act", false)
            val title = intent.getStringExtra("title") ?: "Timer cucina"
            val text = intent.getStringExtra("text") ?: ""
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val chan = if (kind == "warn") Notif.CH_WARN else Notif.CH
            val b = Notification.Builder(ctx, chan)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
            if (kind == "warn") {
                b.setCategory(Notification.CATEGORY_REMINDER)
                b.setTimeoutAfter(60000L)
            } else {
                b.setCategory(Notification.CATEGORY_ALARM)
            }
            if (act) {
                val fi = Intent(ctx, AlarmReceiver::class.java)
                fi.action = Engine.ACTION_FATTO
                fi.putExtra("code", code)
                val fp = PendingIntent.getBroadcast(ctx, 7000 + code, fi, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                b.addAction(android.R.drawable.ic_media_play, "FATTO", fp)
            }
            val n = b.build()
            if (kind == "ring") n.flags = n.flags or Notification.FLAG_INSISTENT
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(code, n)

            if (kind == "warn") {
                val pr = goAsync()
                try {
                    val tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 700)
                    Handler(Looper.getMainLooper()).postDelayed({
                        try {
                            tg.release()
                        } catch (e: Exception) {
                        }
                        pr.finish()
                    }, 1000L)
                } catch (e: Exception) {
                    pr.finish()
                }
            }
        } catch (e: Exception) {
        }
    }
}
