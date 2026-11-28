package it.timercucina

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var scroll: ScrollView
    private lateinit var root: LinearLayout
    private var screen = "list"
    private val handler = Handler(Looper.getMainLooper())
    private var countdown: TextView? = null
    private var curT = 0L
    private var curTitle = ""

    private val ticker = object : Runnable {
        override fun run() {
            updateCountdown()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        Notif.channel(this)
        Store.seed(this)
        scroll = ScrollView(this)
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(16), dp(16), dp(28))
        scroll.addView(root)
        setContentView(scroll)
        if (loadRun() != null) showRun() else showList()
    }

    override fun onResume() {
        super.onResume()
        if (screen == "run") tick()
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onBackPressed() {
        if (screen == "setup") showList() else super.onBackPressed()
    }

    // ---------- utilita' ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun tv(s: String, size: Float = 16f, bold: Boolean = false, color: Int = Color.parseColor("#222222")): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(null, Typeface.BOLD)
        t.setPadding(0, dp(4), 0, dp(4))
        return t
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.setOnClickListener { onClick() }
        return b
    }

    private fun card(bg: Int): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setBackgroundColor(bg)
        c.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(6), 0, dp(6))
        c.layoutParams = lp
        return c
    }

    private fun hm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.ITALY).format(Date(ms))

    private fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun dayLabel(ms: Long): String {
        val d = Calendar.getInstance()
        d.timeInMillis = ms
        val today = Calendar.getInstance()
        val tomorrow = Calendar.getInstance()
        tomorrow.add(Calendar.DAY_OF_YEAR, 1)
        if (sameDay(d, today)) return "oggi"
        if (sameDay(d, tomorrow)) return "domani"
        return SimpleDateFormat("dd/MM", Locale.ITALY).format(Date(ms))
    }

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.ITALY, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.ITALY, "%02d:%02d", m, sec)
    }

    private fun fmtQ(d: Double): String =
        if (d == Math.floor(d)) d.toLong().toString() else String.format(Locale.ITALY, "%.1f", d)

    private fun ingLine(o: JSONObject): String {
        val q = o.optDouble("qta", 0.0)
        val u = o.optString("unita", "")
        val n = o.optString("nome", "")
        val nota = o.optString("nota", "")
        val qs = if (q <= 0.0) "q.b." else fmtQ(q) + (if (u.isNotBlank()) " " + u else "")
        return qs + " " + n + (if (nota.isNotBlank()) " (" + nota + ")" else "")
    }

    private fun loadRun(): JSONObject? {
        val s = Store.prefs(this).getString("run", null) ?: return null
        return try {
            JSONObject(s)
        } catch (e: Exception) {
            null
        }
    }

    private fun saveRun(r: JSONObject?) {
        val e = Store.prefs(this).edit()
        if (r == null) e.remove("run") else e.putString("run", r.toString())
        e.apply()
    }

    private fun findRecipe(run: JSONObject): JSONObject? =
        Store.list(this).firstOrNull { it.optString("id") == run.optString("id") }

    // ---------- schermata 1: elenco ricette ----------

    private fun showList() {
        screen = "list"
        handler.removeCallbacks(ticker)
        root.removeAllViews()
        root.addView(tv("Timer cucina", 26f, true))
        root.addView(tv("Scegli una ricetta", 16f))
        for (r in Store.list(this)) {
            root.addView(button(r.optString("titolo", "Ricetta")) { showSetup(r) })
        }
        root.addView(tv(" ", 8f))
        root.addView(button("+ Importa ricetta (file .json)") { pick() })
        root.addView(button("Prova suono (tra 10 secondi)") {
            Alarms.set(this, 100, System.currentTimeMillis() + 10000, "Prova", "Il suono funziona")
            Toast.makeText(this, "Tra 10 secondi suona. Puoi anche chiudere l'app.", Toast.LENGTH_LONG).show()
        })
        scroll.scrollTo(0, 0)
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, 77)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 77 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val txt = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val r = JSONObject(txt)
            val fasi = r.getJSONArray("fasi")
            if (r.optString("titolo").isBlank() || fasi.length() == 0 || fasi.length() > 90) {
                throw Exception("formato non valido")
            }
            for (i in 0 until fasi.length()) {
                val f = fasi.getJSONObject(i)
                f.getString("titolo")
                f.getDouble("min_prima")
            }
            Store.saveNew(this, r)
            Toast.makeText(this, "Ricetta aggiunta", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Ricetta non valida: " + e.message, Toast.LENGTH_LONG).show()
        }
        showList()
    }

    // ---------- schermata 2: ora di servizio e ingredienti ----------

    private fun showSetup(rec: JSONObject) {
        screen = "setup"
        root.removeAllViews()
        root.addView(tv(rec.optString("titolo"), 22f, true))
        val por = rec.optInt("porzioni", 0)
        if (por > 0) root.addView(tv("Per " + por + " persone", 15f))
        root.addView(tv("A che ora vuoi servire in tavola?", 18f, true))
        val tp = TimePicker(this)
        tp.setIs24HourView(true)
        tp.hour = 19
        tp.minute = 0
        root.addView(tp)
        root.addView(tv("Ingredienti (spunta quelli pronti)", 18f, true))
        val ing = rec.optJSONArray("ingredienti") ?: JSONArray()
        for (i in 0 until ing.length()) {
            val cb = CheckBox(this)
            cb.text = ingLine(ing.getJSONObject(i))
            cb.textSize = 16f
            root.addView(cb)
        }
        root.addView(tv(" ", 8f))
        root.addView(button("PARTI") {
            val c = Calendar.getInstance()
            c.set(Calendar.HOUR_OF_DAY, tp.hour)
            c.set(Calendar.MINUTE, tp.minute)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
            if (c.timeInMillis <= System.currentTimeMillis() + 60000) c.add(Calendar.DAY_OF_YEAR, 1)
            startRun(rec, c.timeInMillis)
        })
        root.addView(button("Indietro") { showList() })
        scroll.scrollTo(0, 0)
    }

    private fun startRun(rec: JSONObject, serve: Long) {
        val fasi = rec.getJSONArray("fasi")
        val ts = JSONArray()
        val dn = JSONArray()
        val now = System.currentTimeMillis()
        var past = 0
        for (i in 0 until fasi.length()) {
            val f = fasi.getJSONObject(i)
            val t = serve - f.optLong("min_prima", 0L) * 60000L
            ts.put(t)
            dn.put(false)
            if (t > now) {
                Alarms.set(this, i + 1, t, f.optString("titolo"), f.optString("testo"))
            } else {
                past++
            }
        }
        val run = JSONObject()
        run.put("id", rec.optString("id"))
        run.put("serve", serve)
        run.put("t", ts)
        run.put("done", dn)
        saveRun(run)
        if (past > 0) {
            Toast.makeText(this, past.toString() + " fasi sono già passate: per quelle nessun suono", Toast.LENGTH_LONG).show()
        }
        showRun()
    }

    // ---------- schermata 3: preparazione in corso ----------

    private fun showRun() {
        val run = loadRun()
        val rec = if (run != null) findRecipe(run) else null
        if (run == null || rec == null) {
            saveRun(null)
            showList()
            return
        }
        screen = "run"
        root.removeAllViews()
        val fasi = rec.getJSONArray("fasi")
        val ts = run.getJSONArray("t")
        val dn = run.getJSONArray("done")
        root.addView(tv(rec.optString("titolo"), 22f, true))
        val serve = run.getLong("serve")
        root.addView(tv("Servizio: " + dayLabel(serve) + " ore " + hm(serve), 16f))
        val cd = tv("", 18f, true, Color.parseColor("#B00020"))
        countdown = cd
        root.addView(cd)

        var current = -1
        for (i in 0 until fasi.length()) {
            if (!dn.getBoolean(i)) {
                current = i
                break
            }
        }
        if (current >= 0) {
            curT = ts.getLong(current)
            curTitle = fasi.getJSONObject(current).optString("titolo")
        }

        for (i in 0 until fasi.length()) {
            val f = fasi.getJSONObject(i)
            val done = dn.getBoolean(i)
            val isCur = i == current
            val bg = if (isCur) Color.parseColor("#FFE9B0") else if (done) Color.parseColor("#E6E6E6") else Color.parseColor("#F4F4F4")
            val fg = if (done) Color.GRAY else Color.parseColor("#222222")
            val c = card(bg)
            val head = hm(ts.getLong(i)) + "  " + f.optString("titolo") + (if (done) "  ✔" else "")
            c.addView(tv(head, 18f, true, fg))
            c.addView(tv(f.optString("testo"), 15f, false, fg))
            if (isCur) c.addView(button("FATTO") { onFatto(i) })
            root.addView(c)
        }
        root.addView(button("Sono in ritardo: +5 minuti a tutto") { shift(5) })
        root.addView(button("Annulla e torna alle ricette") {
            AlertDialog.Builder(this)
                .setMessage("Annullare la preparazione in corso? I suoni programmati verranno cancellati.")
                .setPositiveButton("Sì") { _, _ -> cancelRun() }
                .setNegativeButton("No", null)
                .show()
        })
        scroll.scrollTo(0, 0)
        tick()
    }

    private fun tick() {
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun updateCountdown() {
        if (screen != "run") return
        val d = curT - System.currentTimeMillis()
        countdown?.text = if (d > 0) {
            "Prossima fase tra " + mmss(d) + ": " + curTitle
        } else {
            "ORA: " + curTitle + " (da " + ((-d) / 60000) + " min)"
        }
    }

    private fun onFatto(i: Int) {
        val run = loadRun() ?: return
        val dn = run.getJSONArray("done")
        dn.put(i, true)
        Alarms.cancel(this, i + 1)
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(i + 1)
        saveRun(run)
        var all = true
        for (k in 0 until dn.length()) {
            if (!dn.getBoolean(k)) all = false
        }
        if (all) {
            saveRun(null)
            Toast.makeText(this, "Finito! Buon appetito!", Toast.LENGTH_LONG).show()
            showList()
        } else {
            showRun()
        }
    }

    private fun shift(min: Int) {
        val run = loadRun() ?: return
        val rec = findRecipe(run) ?: return
        val fasi = rec.getJSONArray("fasi")
        val ts = run.getJSONArray("t")
        val dn = run.getJSONArray("done")
        val now = System.currentTimeMillis()
        for (i in 0 until ts.length()) {
            if (!dn.getBoolean(i)) {
                val nt = ts.getLong(i) + min * 60000L
                ts.put(i, nt)
                Alarms.cancel(this, i + 1)
                if (nt > now) {
                    val f = fasi.getJSONObject(i)
                    Alarms.set(this, i + 1, nt, f.optString("titolo"), f.optString("testo"))
                }
            }
        }
        run.put("serve", run.getLong("serve") + min * 60000L)
        saveRun(run)
        showRun()
    }

    private fun cancelRun() {
        val run = loadRun()
        if (run != null) {
            val n = run.getJSONArray("t").length()
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            for (i in 1..n) {
                Alarms.cancel(this, i)
                nm.cancel(i)
            }
        }
        saveRun(null)
        showList()
    }
}
