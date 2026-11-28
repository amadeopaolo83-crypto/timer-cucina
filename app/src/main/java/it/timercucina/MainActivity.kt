package it.timercucina

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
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
    private var servLabel: TextView? = null
    private var recCache: JSONObject? = null
    private var dCache: DoubleArray? = null
    private var lastSig = ""
    private var showIng = false

    private val ticker = object : Runnable {
        override fun run() {
            onTick()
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
        val r = Engine.loadRun(this)
        if (r != null && !r.has("t0")) Engine.saveRun(this, null)
        if (Engine.loadRun(this) != null) showRun() else showList()
    }

    override fun onResume() {
        super.onResume()
        if (screen == "run") {
            lastSig = ""
            tick()
        }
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
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(10), 0, dp(10))
        b.layoutParams = lp
        return b
    }

    private fun card(bg: Int): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setBackgroundColor(bg)
        c.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(8), 0, dp(8))
        c.layoutParams = lp
        return c
    }

    private fun numField(initial: String): EditText {
        val et = EditText(this)
        et.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        et.setText(initial)
        et.setSelectAllOnFocus(true)
        et.textSize = 18f
        et.gravity = Gravity.CENTER
        et.layoutParams = LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT)
        return et
    }

    private fun labelView(s: String): TextView {
        val t = tv(s, 16f)
        t.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        return t
    }

    private fun rowOf(vararg v: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        for (x in v) r.addView(x)
        return r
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

    private fun mmss(ms0: Long): String {
        val ms = Math.max(0L, ms0)
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.ITALY, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.ITALY, "%02d:%02d", m, sec)
    }

    private fun fmtDur(d: Double): String =
        if (d < 1.0) Math.round(d * 60.0).toString() + " s" else Engine.fmtQ(d) + " min"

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
        root.addView(button("Prova suoneria (tra 10 secondi)") {
            Alarms.set(this, 9, System.currentTimeMillis() + 10000, "Prova", "La suoneria funziona", "ring", false)
            Toast.makeText(this, "Tra 10 secondi suona. Puoi anche chiudere l'app.", Toast.LENGTH_LONG).show()
        })
        root.addView(button("Prova bip di avviso (tra 5 secondi)") {
            Alarms.set(this, 8, System.currentTimeMillis() + 5000, "Prova bip", "Il bip funziona", "warn", false)
            Toast.makeText(this, "Tra 5 secondi fa bip bip.", Toast.LENGTH_LONG).show()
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
                if (!f.has("durata_min") && !f.has("min_prima")) throw Exception("manca la durata")
            }
            Store.saveNew(this, r)
            Toast.makeText(this, "Ricetta aggiunta", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Ricetta non valida: " + e.message, Toast.LENGTH_LONG).show()
        }
        showList()
    }

    // ---------- schermata 2: ora, persone e ingredienti ----------

    private fun showSetup(rec: JSONObject) {
        screen = "setup"
        root.removeAllViews()
        val rapida = rec.optBoolean("rapida", false)
        root.addView(tv(rec.optString("titolo"), 22f, true))

        val basePor = rec.optInt("porzioni", 0)
        val ing = rec.optJSONArray("ingredienti") ?: JSONArray()
        var factor = 1.0
        var busy = false
        val fields = ArrayList<EditText?>()
        val bases = ArrayList<Double>()
        var porField: EditText? = null

        fun refresh(except: EditText?) {
            busy = true
            val pf = porField
            if (pf != null && pf !== except) pf.setText(Engine.fmtQ(basePor * factor))
            for (i in 0 until fields.size) {
                val f = fields[i]
                if (f != null && f !== except) f.setText(Engine.fmtQ(bases[i] * factor))
            }
            busy = false
        }

        fun watch(et: EditText, base: Double) {
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (busy) return
                    val v = s.toString().replace(',', '.').toDoubleOrNull()
                    if (v != null && v > 0.0 && base > 0.0) {
                        factor = v / base
                        refresh(et)
                    }
                }
            })
        }

        val d = Engine.durs(rec)
        val totMin = d.sum()

        val fasiAll = rec.getJSONArray("fasi")
        val names = ArrayList<String>()
        for (i in 0 until fasiAll.length()) {
            names.add((i + 1).toString() + ". " + fasiAll.getJSONObject(i).optString("titolo") + " (" + fmtDur(d[i]) + ")")
        }
        val spin = Spinner(this)
        spin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
        root.addView(tv("Da quale passo parti? (i passi prima si considerano già fatti)", 18f, true))
        root.addView(spin)

        var tp: TimePicker? = null
        if (!rapida) {
            root.addView(tv("A che ora vuoi servire in tavola?", 18f, true))
            val p = TimePicker(this)
            p.setIs24HourView(true)
            p.hour = 19
            p.minute = 0
            root.addView(p)
            tp = p
            root.addView(tv("Durata totale circa " + fmtDur(totMin) + ". L'avviso per preparare la linea arriva " + Engine.fmtQ(Engine.prepMin(rec)) + " minuti prima dell'inizio.", 14f, false, Color.GRAY))
        }

        if (basePor > 0) {
            root.addView(tv("Quante persone? (cambiando il numero, gli ingredienti si adattano)", 18f, true))
            val et = numField(Engine.fmtQ(basePor.toDouble()))
            porField = et
            watch(et, basePor.toDouble())
            root.addView(rowOf(et, labelView("  persone")))
        }

        root.addView(tv("Ingredienti: puoi cambiare una quantità e il resto si adatta. Spunta quelli pronti.", 18f, true))
        for (i in 0 until ing.length()) {
            val o = ing.getJSONObject(i)
            val q = o.optDouble("qta", 0.0)
            val u = o.optString("unita", "")
            val nota = o.optString("nota", "")
            val nome = o.optString("nome", "")
            val cb = CheckBox(this)
            if (q > 0.0) {
                val label = (if (u.isNotBlank()) u + " " else "") + nome + (if (nota.isNotBlank()) " (" + nota + ")" else "")
                val et = numField(Engine.fmtQ(q))
                fields.add(et)
                bases.add(q)
                watch(et, q)
                root.addView(rowOf(cb, et, labelView(" " + label)))
            } else {
                fields.add(null)
                bases.add(0.0)
                root.addView(rowOf(cb, labelView("q.b. " + nome)))
            }
        }

        root.addView(tv(" ", 8f))
        if (!rapida) {
            root.addView(button("PARTI (servizio all'ora scelta)") {
                val picker = tp
                val c = Calendar.getInstance()
                if (picker != null) {
                    c.set(Calendar.HOUR_OF_DAY, picker.hour)
                    c.set(Calendar.MINUTE, picker.minute)
                }
                c.set(Calendar.SECOND, 0)
                c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis <= System.currentTimeMillis() + 60000) c.add(Calendar.DAY_OF_YEAR, 1)
                startRun(rec, c.timeInMillis, factor, spin.selectedItemPosition)
            })
        }
        root.addView(button("PARTI ORA da questo passo") {
            val from = spin.selectedItemPosition
            var rest = 0.0
            for (i in from until d.size) rest += d[i]
            startRun(rec, System.currentTimeMillis() + (rest * 60000.0).toLong(), factor, from)
        })
        root.addView(button("Indietro") { showList() })
        scroll.scrollTo(0, 0)
    }

    private fun startRun(rec: JSONObject, serve: Long, factor: Double, from: Int) {
        val d = Engine.durs(rec)
        val n = d.size
        var rest = 0.0
        for (i in from until n) rest += d[i]
        val start = serve - (rest * 60000.0).toLong()
        val t0 = JSONArray()
        val dn = JSONArray()
        val ext = JSONArray()
        for (i in 0 until n) {
            t0.put(0L)
            dn.put(i < from)
            ext.put(0.0)
        }
        val run = JSONObject()
        run.put("id", rec.optString("id"))
        run.put("from", from)
        run.put("f", factor)
        run.put("serve", serve)
        run.put("start", start)
        run.put("t0", t0)
        run.put("dn", dn)
        run.put("ext", ext)
        Engine.saveRun(this, run)
        Engine.scheduleStart(this, rec, run)
        if (start < System.currentTimeMillis() - 60000L) {
            Toast.makeText(this, "L'inizio previsto è già passato: puoi partire quando vuoi.", Toast.LENGTH_LONG).show()
        }
        showRun()
    }

    // ---------- schermata 3: preparazione in corso ----------

    private fun sigOf(run: JSONObject, rec: JSONObject, d: DoubleArray, cur: Int, now: Long): String =
        cur.toString() + "|" + run.getJSONArray("t0") + "|" + run.getJSONArray("ext") + "|" +
            run.getJSONArray("dn") + "|" + run.optLong("start", 0L) + "|" +
            Engine.previewVisible(run, rec, d, cur, now) + "|" + showIng

    private fun countdownText(run: JSONObject, d: DoubleArray, cur: Int, now: Long, fasi: JSONArray): String {
        val t0 = run.getJSONArray("t0").getLong(cur)
        val title = fasi.getJSONObject(cur).optString("titolo")
        if (t0 > 0L) return "Timer " + mmss(Engine.endMs(run, d, cur) - now) + ": " + title
        val start = run.getLong("start")
        if (cur == run.optInt("from", 0) && now < start) return "Si parte tra " + mmss(start - now) + ": prepara la linea"
        return "ORA: " + title + ". Premi FATTO quando inizi."
    }

    private fun showRun() {
        val run = Engine.loadRun(this)
        val rec = if (run != null) Engine.recipe(this, run) else null
        if (run == null || rec == null || !run.has("t0")) {
            Engine.saveRun(this, null)
            showList()
            return
        }
        val d = Engine.durs(rec)
        val now = System.currentTimeMillis()
        val cur = Engine.current(run, d, now)
        if (cur < 0) {
            finishRun(rec)
            return
        }
        recCache = rec
        dCache = d
        lastSig = sigOf(run, rec, d, cur, now)
        screen = "run"
        root.removeAllViews()

        val factor = run.optDouble("f", 1.0)
        val fasi = rec.getJSONArray("fasi")
        val n = fasi.length()
        val t0 = run.getJSONArray("t0")
        val plan = Engine.plan(run, d, now, cur)
        val starts = plan.first
        val ends = plan.second

        root.addView(tv(rec.optString("titolo"), 22f, true))
        val por = rec.optInt("porzioni", 0)
        if (por > 0) root.addView(tv("Per " + Engine.fmtQ(por * factor) + " persone", 16f))
        val sl = tv("Servizio previsto: " + dayLabel(ends[n - 1]) + " ore " + hm(ends[n - 1]), 16f)
        servLabel = sl
        root.addView(sl)
        val cd = tv(countdownText(run, d, cur, now, fasi), 18f, true, Color.parseColor("#B00020"))
        countdown = cd
        root.addView(cd)

        root.addView(button(if (showIng) "Nascondi ingredienti" else "Mostra ingredienti") {
            showIng = !showIng
            showRun()
        })
        if (showIng) {
            val c = card(Color.parseColor("#F4F4F4"))
            for (line in Engine.ingLines(rec, factor)) c.addView(tv(line, 15f))
            root.addView(c)
        }

        val preview = Engine.previewVisible(run, rec, d, cur, now)
        for (i in 0 until n) {
            val f = fasi.getJSONObject(i)
            val titolo = f.optString("titolo")
            if (Engine.finished(run, d, i, now)) {
                root.addView(tv("✔  " + titolo, 16f, false, Color.GRAY))
                continue
            }
            val running = t0.getLong(i) > 0L
            if (i == cur) {
                val c = card(Color.parseColor("#FFE9B0"))
                val head = hm(starts[i]) + "  " + titolo + (if (running) "  (in corso)" else "")
                c.addView(tv(head, 18f, true))
                c.addView(tv(Engine.scaleText(f.optString("testo"), factor), 15f))
                if (!running) {
                    c.addView(button("FATTO: ho iniziato") {
                        if (Engine.fatto(this)) showRun()
                    })
                    if (i == run.optInt("from", 0) && now < run.getLong("start")) {
                        c.addView(button("Rimanda l'inizio di 5 minuti") {
                            Engine.extend(this, 5.0)
                            showRun()
                        })
                    }
                } else {
                    c.addView(button("+5 minuti al timer") {
                        Engine.extend(this, 5.0)
                        showRun()
                    })
                    c.addView(button("Avanti (salta il timer)") {
                        AlertDialog.Builder(this)
                            .setMessage("Saltare il timer e passare al prossimo passo?")
                            .setPositiveButton("Sì") { _, _ ->
                                Engine.skip(this)
                                showRun()
                            }
                            .setNegativeButton("No", null)
                            .show()
                    })
                }
                root.addView(c)
            } else if (preview && i == cur + 1) {
                val c = card(Color.parseColor("#DCE9FF"))
                c.addView(tv("Prossimo: " + hm(starts[i]) + "  " + titolo, 18f, true))
                c.addView(tv(Engine.scaleText(f.optString("testo"), factor), 15f))
                root.addView(c)
            } else {
                root.addView(tv("    " + hm(starts[i]) + "  " + titolo + "  (" + fmtDur(d[i]) + ")", 15f, false, Color.parseColor("#666666")))
            }
        }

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

    private fun onTick() {
        if (screen != "run") return
        val run = Engine.loadRun(this)
        val rec = recCache
        val d = dCache
        if (run == null || rec == null || d == null || !run.has("t0")) {
            showRun()
            return
        }
        val now = System.currentTimeMillis()
        val cur = Engine.current(run, d, now)
        if (cur < 0) {
            showRun()
            return
        }
        if (sigOf(run, rec, d, cur, now) != lastSig) {
            showRun()
            return
        }
        val fasi = rec.getJSONArray("fasi")
        countdown?.text = countdownText(run, d, cur, now, fasi)
        val plan = Engine.plan(run, d, now, cur)
        val last = plan.second[fasi.length() - 1]
        servLabel?.text = "Servizio previsto: " + dayLabel(last) + " ore " + hm(last)
    }

    private fun finishRun(rec: JSONObject) {
        Engine.cancelAll(this, rec.getJSONArray("fasi").length())
        Engine.saveRun(this, null)
        Toast.makeText(this, "Finito! Buon appetito!", Toast.LENGTH_LONG).show()
        showList()
    }

    private fun cancelRun() {
        val run = Engine.loadRun(this)
        val rec = if (run != null) Engine.recipe(this, run) else null
        val n = if (rec != null) rec.getJSONArray("fasi").length() else 90
        Engine.cancelAll(this, n)
        Engine.saveRun(this, null)
        showList()
    }
}
