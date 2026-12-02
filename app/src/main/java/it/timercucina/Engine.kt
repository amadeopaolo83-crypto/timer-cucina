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
 * Stato della preparazione (preferenza "run"):
 *   { "v": 2, "lines": [ linea0, linea1, ... ] }
 * Ogni linea e' una ricetta in preparazione:
 *   id, f (fattore persone), from (primo passo), serve, start (inizio previsto),
 *   t0[i]  = istante in cui hai premuto FATTO sul passo i (0 = non ancora)
 *   dn[i]  = passo chiuso a mano (passi senza timer, o passi saltati prima di partire)
 *   ext[i] = minuti extra aggiunti al timer del passo i
 * Un passo con timer e' finito quando t0 + durata e' passato: lo stato si ricava
 * dagli orari, quindi funziona anche con l'app chiusa.
 * Codici di allarme/notifica: linea*1000 + (1 prep, 2 inizio, 200+i avviso, 300+i fine).
 */
object Engine {
    const val ACTION_FATTO = "it.timercucina.FATTO"
    const val ACTION_STOP = "it.timercucina.STOP"
    private val qRe = Regex("\\{([0-9]+(?:[.,][0-9]+)?)\\s*([A-Za-z]*)\\}")

    // ---------- formattazione e scala quantita' ----------

    fun fmtQ(d: Double): String {
        if (d >= 10.0) return Math.round(d).toString()
        val r = Math.round(d * 100.0) / 100.0
        if (r == Math.floor(r)) return r.toLong().toString()
        return String.format(Locale.ITALY, "%.2f", r).trimEnd('0')
    }

    fun fmtField(d: Double): String = fmtQ(d).replace(',', '.')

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

    fun line(run: JSONObject, li: Int): JSONObject = run.getJSONArray("lines").getJSONObject(li)

    fun recipe(ctx: Context, line: JSONObject): JSONObject? =
        Store.list(ctx).firstOrNull { it.optString("id") == line.optString("id") }

    fun nome(rec: JSONObject): String {
        val n = rec.optString("nome_breve", "")
        return if (n.isNotBlank()) n else rec.optString("titolo", "Ricetta")
    }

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

    fun prepCode(li: Int) = li * 1000 + 1
    fun startCode(li: Int) = li * 1000 + 2
    fun warnCode(li: Int, i: Int) = li * 1000 + 200 + i
    fun endCode(li: Int, i: Int) = li * 1000 + 300 + i

    // ---------- modello a passaggio automatico ----------
    // linea: c = passo corrente, s = istante di inizio del passo corrente (0 = non ancora partita),
    // pa = istante della pausa (0 = non in pausa), ext[i] = minuti extra del passo i.
    // I passi con durata 0 sono "manuali": restano finche' non premi avanti.

    fun durMs(line: JSONObject, d: DoubleArray, i: Int): Long =
        ((d[i] + line.getJSONArray("ext").optDouble(i, 0.0)) * 60000.0).toLong()

    // porta lo stato al passo giusto per l'ora attuale (i passi scorrono da soli)
    fun sync(line: JSONObject, d: DoubleArray, now: Long) {
        if (line.optLong("pa", 0L) > 0L) return
        var s = line.optLong("s", 0L)
        if (s == 0L) return
        var c = line.optInt("c", 0)
        while (c < d.size) {
            val dm = durMs(line, d, c)
            if (dm <= 0L || now < s + dm) break
            s += dm
            c++
        }
        line.put("c", c)
        line.put("s", s)
    }

    // passo corrente (-1 = linea finita)
    fun current(line: JSONObject, d: DoubleArray, now: Long): Int {
        sync(line, d, now)
        val c = line.optInt("c", 0)
        return if (c >= d.size) -1 else c
    }

    fun started(line: JSONObject): Boolean = line.optLong("s", 0L) > 0L
    fun paused(line: JSONObject): Boolean = line.optLong("pa", 0L) > 0L

    // inizio e fine previsti dei passi da quello corrente in poi
    fun plan(line: JSONObject, d: DoubleArray, now: Long): Pair<LongArray, LongArray> {
        val n = d.size
        val starts = LongArray(n)
        val ends = LongArray(n)
        val c = line.optInt("c", 0)
        val s = line.optLong("s", 0L)
        val pa = line.optLong("pa", 0L)
        var cursor = when {
            s == 0L -> Math.max(now, line.optLong("start", now))
            pa > 0L -> s + (now - pa)
            else -> s
        }
        for (i in c until n) {
            starts[i] = cursor
            ends[i] = cursor + durMs(line, d, i)
            cursor = ends[i]
        }
        return Pair(starts, ends)
    }

    // ---------- azioni ----------

    private fun nm(ctx: Context): NotificationManager =
        ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun cancelLine(ctx: Context, li: Int, count: Int) {
        val n = nm(ctx)
        Alarms.cancel(ctx, prepCode(li))
        Alarms.cancel(ctx, startCode(li))
        n.cancel(prepCode(li))
        n.cancel(startCode(li))
        for (i in 0 until count) {
            Alarms.cancel(ctx, warnCode(li, i))
            Alarms.cancel(ctx, endCode(li, i))
            n.cancel(warnCode(li, i))
            n.cancel(endCode(li, i))
        }
    }

    fun cancelAll(ctx: Context, run: JSONObject) {
        if (!run.has("lines")) return
        val lines = run.getJSONArray("lines")
        for (li in 0 until lines.length()) {
            cancelLine(ctx, li, lines.getJSONObject(li).getJSONArray("ext").length())
        }
    }

    // avviso "prepara la linea" e suoneria di inizio (prima del PLAY)
    fun scheduleStart(ctx: Context, rec: JSONObject, line: JSONObject, li: Int) {
        val f = line.optDouble("f", 1.0)
        val start = line.getLong("start")
        val now = System.currentTimeMillis()
        val first = rec.getJSONArray("fasi").getJSONObject(line.optInt("c", 0))
        val nome = Engine.nome(rec)
        val prep = prepMin(rec)
        val pt = start - (prep * 60000.0).toLong()
        if (prep > 0.0 && pt > now) {
            val txt = "Prepara la linea. Ingredienti: " + ingLines(rec, f).joinToString(", ")
            Alarms.set(ctx, prepCode(li), pt, "[" + nome + "] Tra " + fmtQ(prep) + " minuti si parte", txt, "prep", false, li)
        }
        if (start > now) {
            val txt = scaleText(first.optString("testo"), f) + " Premi PLAY quando inizi."
            Alarms.set(ctx, startCode(li), start, "[" + nome + "] Si parte: " + first.optString("titolo"), txt, "ring", true, li)
        }
    }

    // riprogramma tutti gli avvisi della linea a partire dallo stato attuale
    fun reschedule(ctx: Context, rec: JSONObject, line: JSONObject, li: Int) {
        val d = durs(rec)
        val n = d.size
        cancelLine(ctx, li, n)
        if (paused(line)) return
        val now = System.currentTimeMillis()
        if (!started(line)) {
            scheduleStart(ctx, rec, line, li)
            return
        }
        val fasi = rec.getJSONArray("fasi")
        val f = line.optDouble("f", 1.0)
        val nome = Engine.nome(rec)
        var t = line.getLong("s")
        for (j in line.optInt("c", 0) until n) {
            val dm = durMs(line, d, j)
            if (dm <= 0L) break
            val end = t + dm
            val w = warnSec(rec, j, dm / 60000.0)
            val nx: JSONObject? = if (j + 1 < n) fasi.getJSONObject(j + 1) else null
            if (w > 0 && end - w * 1000L > now) {
                val quando = if (w >= 60) "Tra " + (w / 60) + " min" else "Tra " + w + " secondi"
                val title = if (nx != null) "[" + nome + "] " + quando + ": " + nx.optString("titolo") else "[" + nome + "] " + quando + ": finito"
                val text = if (nx != null) scaleText(nx.optString("testo"), f) else "Quasi fatto."
                Alarms.set(ctx, warnCode(li, j), end - w * 1000L, title, text, "warn", false, li)
            }
            if (end > now) {
                val title = if (nx != null) "[" + nome + "] Ora: " + nx.optString("titolo") else "[" + nome + "] Finito! Buon appetito"
                val text = if (nx != null) scaleText(nx.optString("testo"), f) else ""
                Alarms.set(ctx, endCode(li, j), end, title, text, "ring", false, li)
            }
            t = end
        }
    }

    private class Ctx(val run: JSONObject, val line: JSONObject, val rec: JSONObject, val d: DoubleArray)

    private fun open(ctx: Context, li: Int, now: Long): Ctx? {
        val run = loadRun(ctx) ?: return null
        if (!run.has("lines") || li < 0 || li >= run.getJSONArray("lines").length()) return null
        val line = line(run, li)
        val rec = recipe(ctx, line) ?: return null
        val d = durs(rec)
        sync(line, d, now)
        return Ctx(run, line, rec, d)
    }

    // PLAY: parte la linea, oppure riprende dalla pausa
    fun play(ctx: Context, li: Int): Boolean {
        val now = System.currentTimeMillis()
        val o = open(ctx, li, now) ?: return false
        val line = o.line
        if (line.optInt("c", 0) >= o.d.size) return false
        if (paused(line)) {
            line.put("s", line.getLong("s") + (now - line.getLong("pa")))
            line.put("pa", 0L)
        } else if (!started(line)) {
            line.put("s", now)
        } else {
            return false
        }
        saveRun(ctx, o.run)
        reschedule(ctx, o.rec, line, li)
        return true
    }

    fun pause(ctx: Context, li: Int): Boolean {
        val now = System.currentTimeMillis()
        val o = open(ctx, li, now) ?: return false
        val line = o.line
        if (!started(line) || paused(line) || line.optInt("c", 0) >= o.d.size) return false
        line.put("pa", now)
        saveRun(ctx, o.run)
        cancelLine(ctx, li, o.d.size)
        return true
    }

    // passo successivo (salta il resto del timer)
    fun next(ctx: Context, li: Int): Boolean {
        val now = System.currentTimeMillis()
        val o = open(ctx, li, now) ?: return false
        val line = o.line
        val c = line.optInt("c", 0)
        if (c >= o.d.size) return false
        line.put("c", c + 1)
        if (started(line)) {
            line.put("s", now)
            if (paused(line)) line.put("pa", now)
        }
        saveRun(ctx, o.run)
        reschedule(ctx, o.rec, line, li)
        return true
    }

    // passo precedente (riparte da capo)
    fun prev(ctx: Context, li: Int): Boolean {
        val now = System.currentTimeMillis()
        val o = open(ctx, li, now) ?: return false
        val line = o.line
        val c = line.optInt("c", 0)
        if (c <= 0 || c >= o.d.size) return false
        line.put("c", c - 1)
        if (started(line)) {
            line.put("s", now)
            if (paused(line)) line.put("pa", now)
        }
        saveRun(ctx, o.run)
        reschedule(ctx, o.rec, line, li)
        return true
    }

    // piu' tempo: +min al passo in corso, oppure rimanda l'inizio se non e' ancora partito
    fun extend(ctx: Context, li: Int, min: Double): Boolean {
        val now = System.currentTimeMillis()
        val o = open(ctx, li, now) ?: return false
        val line = o.line
        val c = line.optInt("c", 0)
        if (c >= o.d.size) return false
        if (started(line)) {
            val ext = line.getJSONArray("ext")
            ext.put(c, ext.optDouble(c, 0.0) + min)
        } else {
            if (now >= line.getLong("start")) return false
            line.put("start", line.getLong("start") + (min * 60000.0).toLong())
        }
        saveRun(ctx, o.run)
        reschedule(ctx, o.rec, line, li)
        return true
    }
}

object Alarms {
    private fun pi(ctx: Context, code: Int, title: String, text: String, kind: String, act: Boolean, li: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
        i.putExtra("code", code)
        i.putExtra("title", title)
        i.putExtra("text", text)
        i.putExtra("kind", kind)
        i.putExtra("act", act)
        i.putExtra("li", li)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun set(ctx: Context, code: Int, whenMs: Long, title: String, text: String, kind: String, act: Boolean, li: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(ctx, code, title, text, kind, act, li)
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
            val p = pi(ctx, code, "", "", "ring", false, 0)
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
                Engine.play(ctx, intent.getIntExtra("li", 0))
                val n = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                n.cancel(intent.getIntExtra("code", 0))
            } catch (e: Exception) {
            }
            return
        }
        if (intent.action == Engine.ACTION_STOP) {
            try {
                val n = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                n.cancel(intent.getIntExtra("code", 0))
            } catch (e: Exception) {
            }
            return
        }
        try {
            Notif.channel(ctx)
            val code = intent.getIntExtra("code", 0)
            val li = intent.getIntExtra("li", 0)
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
                fi.putExtra("li", li)
                val fp = PendingIntent.getBroadcast(ctx, 20000 + code, fi, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                b.addAction(android.R.drawable.ic_media_play, "PLAY", fp)
            }
            if (kind == "ring") {
                val si = Intent(ctx, AlarmReceiver::class.java)
                si.action = Engine.ACTION_STOP
                si.putExtra("code", code)
                val sp = PendingIntent.getBroadcast(ctx, 30000 + code, si, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                b.addAction(android.R.drawable.ic_lock_silent_mode, "STOP SUONO", sp)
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
