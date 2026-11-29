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

    fun endMs(line: JSONObject, d: DoubleArray, i: Int): Long {
        val t0 = line.getJSONArray("t0").getLong(i)
        val ext = line.getJSONArray("ext").optDouble(i, 0.0)
        return t0 + ((d[i] + ext) * 60000.0).toLong()
    }

    fun finished(line: JSONObject, d: DoubleArray, i: Int, now: Long): Boolean {
        if (line.getJSONArray("dn").getBoolean(i)) return true
        val t0 = line.getJSONArray("t0").getLong(i)
        return t0 > 0L && now >= endMs(line, d, i)
    }

    // primo passo non ancora finito (-1 = linea finita)
    fun current(line: JSONObject, d: DoubleArray, now: Long): Int {
        for (i in d.indices) {
            if (!finished(line, d, i, now)) return i
        }
        return -1
    }

    // inizio e fine previsti di ogni passo non finito
    fun plan(line: JSONObject, d: DoubleArray, now: Long, cur: Int): Pair<LongArray, LongArray> {
        val n = d.size
        val starts = LongArray(n)
        val ends = LongArray(n)
        val t0 = line.getJSONArray("t0")
        val ext = line.getJSONArray("ext")
        var cursor = now
        val from = line.optInt("from", 0)
        if (cur == from && t0.getLong(from) == 0L) cursor = Math.max(now, line.optLong("start", now))
        for (i in 0 until n) {
            if (finished(line, d, i, now)) continue
            val running = t0.getLong(i) > 0L
            val s = if (running) t0.getLong(i) else cursor
            val e = if (running) endMs(line, d, i) else s + ((d[i] + ext.optDouble(i, 0.0)) * 60000.0).toLong()
            starts[i] = s
            ends[i] = e
            cursor = e
        }
        return Pair(starts, ends)
    }

    // il passo successivo si mostra con la descrizione poco prima della fine del timer
    fun previewVisible(line: JSONObject, rec: JSONObject, d: DoubleArray, cur: Int, now: Long): Boolean {
        if (cur < 0 || cur + 1 >= d.size) return false
        if (line.getJSONArray("t0").getLong(cur) == 0L) return false
        val w = warnSec(rec, cur, d[cur])
        val sec = if (w > 0) w else 15
        return endMs(line, d, cur) - now <= sec * 1000L
    }

    // ---------- azioni ----------

    private fun nm(ctx: Context): NotificationManager =
        ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun clearPending(ctx: Context, li: Int, cur: Int, first: Int) {
        val n = nm(ctx)
        if (cur == first) {
            Alarms.cancel(ctx, prepCode(li))
            Alarms.cancel(ctx, startCode(li))
            n.cancel(prepCode(li))
            n.cancel(startCode(li))
        } else {
            n.cancel(endCode(li, cur - 1))
            n.cancel(warnCode(li, cur - 1))
        }
    }

    fun cancelAll(ctx: Context, run: JSONObject) {
        if (!run.has("lines")) return
        val n = nm(ctx)
        val lines = run.getJSONArray("lines")
        for (li in 0 until lines.length()) {
            val count = lines.getJSONObject(li).getJSONArray("t0").length()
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
    }

    // avviso "prepara la linea" e suoneria di inizio del primo passo
    fun scheduleStart(ctx: Context, rec: JSONObject, line: JSONObject, li: Int) {
        val f = line.optDouble("f", 1.0)
        val start = line.getLong("start")
        val now = System.currentTimeMillis()
        val first = rec.getJSONArray("fasi").getJSONObject(line.optInt("from", 0))
        val nome = Engine.nome(rec)
        val prep = prepMin(rec)
        val pt = start - (prep * 60000.0).toLong()
        if (prep > 0.0 && pt > now) {
            val txt = "Prepara la linea. Ingredienti: " + ingLines(rec, f).joinToString(", ")
            Alarms.set(ctx, prepCode(li), pt, "[" + nome + "] Tra " + fmtQ(prep) + " minuti si parte", txt, "prep", false, li)
        }
        if (start > now) {
            val txt = scaleText(first.optString("testo"), f) + " Premi FATTO quando inizi."
            Alarms.set(ctx, startCode(li), start, "[" + nome + "] Si parte: " + first.optString("titolo"), txt, "ring", true, li)
        }
    }

    // avviso (bip) e suoneria di fine per il passo i, appena premuto FATTO
    fun scheduleStep(ctx: Context, rec: JSONObject, line: JSONObject, li: Int, i: Int) {
        val d = durs(rec)
        val fasi = rec.getJSONArray("fasi")
        val f = line.optDouble("f", 1.0)
        val nome = Engine.nome(rec)
        val now = System.currentTimeMillis()
        val end = endMs(line, d, i)
        val w = warnSec(rec, i, d[i])
        val nx: JSONObject? = if (i + 1 < fasi.length()) fasi.getJSONObject(i + 1) else null
        if (w > 0 && end - w * 1000L > now) {
            val quando = if (w >= 60) "Tra " + (w / 60) + " min" else "Tra " + w + " secondi"
            val title = if (nx != null) "[" + nome + "] " + quando + ": " + nx.optString("titolo") else "[" + nome + "] " + quando + ": finito"
            val text = if (nx != null) scaleText(nx.optString("testo"), f) else "Quasi fatto."
            Alarms.set(ctx, warnCode(li, i), end - w * 1000L, title, text, "warn", false, li)
        }
        if (end > now) {
            val title = if (nx != null) "[" + nome + "] Ora: " + nx.optString("titolo") else "[" + nome + "] Finito! Buon appetito"
            val text = if (nx != null) scaleText(nx.optString("testo"), f) + " Premi FATTO quando inizi." else ""
            Alarms.set(ctx, endCode(li, i), end, title, text, "ring", nx != null, li)
        }
    }

    // FATTO: il passo corrente della linea e' iniziato, parte il suo timer
    fun fatto(ctx: Context, li: Int): Boolean {
        val run = loadRun(ctx) ?: return false
        if (!run.has("lines") || li < 0 || li >= run.getJSONArray("lines").length()) return false
        val line = line(run, li)
        val rec = recipe(ctx, line) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(line, d, now)
        if (cur < 0) return false
        val t0 = line.getJSONArray("t0")
        val dn = line.getJSONArray("dn")
        if (t0.getLong(cur) > 0L) return false
        clearPending(ctx, li, cur, line.optInt("from", 0))
        if (d[cur] <= 0.0) {
            dn.put(cur, true)
            saveRun(ctx, run)
        } else {
            t0.put(cur, now)
            saveRun(ctx, run)
            scheduleStep(ctx, rec, line, li, cur)
        }
        return true
    }

    // salta il timer in corso
    fun skip(ctx: Context, li: Int): Boolean {
        val run = loadRun(ctx) ?: return false
        if (!run.has("lines") || li < 0 || li >= run.getJSONArray("lines").length()) return false
        val line = line(run, li)
        val rec = recipe(ctx, line) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(line, d, now)
        if (cur < 0) return false
        val t0 = line.getJSONArray("t0")
        if (t0.getLong(cur) == 0L) return false
        Alarms.cancel(ctx, warnCode(li, cur))
        Alarms.cancel(ctx, endCode(li, cur))
        nm(ctx).cancel(warnCode(li, cur))
        nm(ctx).cancel(endCode(li, cur))
        val tot = ((d[cur] + line.getJSONArray("ext").optDouble(cur, 0.0)) * 60000.0).toLong()
        t0.put(cur, now - tot - 1000L)
        saveRun(ctx, run)
        return true
    }

    // piu' tempo: +min al timer in corso, oppure rimanda l'inizio se non e' ancora partito
    fun extend(ctx: Context, li: Int, min: Double): Boolean {
        val run = loadRun(ctx) ?: return false
        if (!run.has("lines") || li < 0 || li >= run.getJSONArray("lines").length()) return false
        val line = line(run, li)
        val rec = recipe(ctx, line) ?: return false
        val d = durs(rec)
        val now = System.currentTimeMillis()
        val cur = current(line, d, now)
        if (cur < 0) return false
        val t0 = line.getJSONArray("t0")
        if (t0.getLong(cur) > 0L) {
            val ext = line.getJSONArray("ext")
            ext.put(cur, ext.optDouble(cur, 0.0) + min)
            Alarms.cancel(ctx, warnCode(li, cur))
            Alarms.cancel(ctx, endCode(li, cur))
            saveRun(ctx, run)
            scheduleStep(ctx, rec, line, li, cur)
            return true
        }
        if (cur == line.optInt("from", 0) && now < line.getLong("start")) {
            line.put("start", line.getLong("start") + (min * 60000.0).toLong())
            Alarms.cancel(ctx, prepCode(li))
            Alarms.cancel(ctx, startCode(li))
            saveRun(ctx, run)
            scheduleStart(ctx, rec, line, li)
            return true
        }
        return false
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
                Engine.fatto(ctx, intent.getIntExtra("li", 0))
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
