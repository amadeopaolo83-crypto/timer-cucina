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
import android.widget.RadioButton
import android.widget.RadioGroup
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

    private val countdowns = HashMap<Int, TextView>()
    private val servLabels = HashMap<Int, TextView>()
    private var recs: List<JSONObject> = emptyList()
    private var ds: List<DoubleArray> = emptyList()
    private var lastSig = ""
    private var showIng = false
    private val sel = LinkedHashSet<String>()
    private val colors = listOf("#FFE9B0", "#D9F2D0", "#E6DAF7", "#FAD9D5", "#D4EEF2")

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
        if (r != null) {
            val ok = r.has("lines") && r.getJSONArray("lines").length() > 0 && r.getJSONArray("lines").getJSONObject(0).has("c")
            if (!ok) {
                Engine.cancelAll(this, r)
                Engine.saveRun(this, null)
            }
        }
        if (Engine.loadRun(this) != null) showRun() else showList()
    }

    override fun onResume() {
        super.onResume()
        if (screen == "run") {
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager).cancelAll()
            lastSig = ""
            tick()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onBackPressed() {
        if (screen == "setup" || screen == "edit") showList() else super.onBackPressed()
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

    // ---------- schermata 1: scelta ricette ----------

    private fun showList() {
        screen = "list"
        handler.removeCallbacks(ticker)
        root.removeAllViews()
        root.addView(tv("Timer cucina", 26f, true))
        root.addView(tv("Scegli le ricette (anche più di una)", 16f))
        val all = Store.list(this)
        sel.retainAll(all.map { it.optString("id") }.toSet())
        for (r in all) {
            val id = r.optString("id")
            val cb = CheckBox(this)
            cb.text = r.optString("titolo", "Ricetta")
            cb.textSize = 18f
            cb.isChecked = sel.contains(id)
            cb.setPadding(dp(8), dp(12), dp(8), dp(12))
            cb.setOnCheckedChangeListener { _, on -> if (on) sel.add(id) else sel.remove(id) }
            cb.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val eb = Button(this)
            eb.text = "✎"
            eb.setOnClickListener { showEditor(r) }
            root.addView(rowOf(cb, eb))
        }
        root.addView(tv(" ", 8f))
        root.addView(button("Avanti") {
            val chosen = all.filter { sel.contains(it.optString("id")) }
            if (chosen.isEmpty()) {
                Toast.makeText(this, "Spunta almeno una ricetta", Toast.LENGTH_SHORT).show()
            } else {
                showSetup(chosen)
            }
        })
        root.addView(tv("Aggiungere ricette", 18f, true))
        root.addView(button("+ Scrivi una nuova ricetta a mano") { showEditor(null) })
        root.addView(button("1. Copia istruzioni per l'IA") { copyPrompt() })
        root.addView(button("2. Incolla ricetta dagli appunti") { pasteRecipe() })
        root.addView(button("+ Importa ricetta (file .json)") { pick() })
        scroll.scrollTo(0, 0)
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, 77)
    }

    private fun importText(txt0: String): Boolean {
        try {
            var txt = txt0.trim()
            val i0 = txt.indexOf('{')
            val i1 = txt.lastIndexOf('}')
            if (i0 < 0 || i1 <= i0) throw Exception("non trovo il JSON")
            txt = txt.substring(i0, i1 + 1)
            val r = JSONObject(txt)
            val fasi = r.getJSONArray("fasi")
            if (r.optString("titolo").isBlank() || fasi.length() == 0 || fasi.length() > 90) {
                throw Exception("formato non valido")
            }
            for (i in 0 until fasi.length()) {
                val f = fasi.getJSONObject(i)
                f.getString("titolo")
                if (!f.has("durata_min") && !f.has("min_prima")) throw Exception("manca la durata nel passo " + (i + 1))
            }
            Store.saveNew(this, r)
            Toast.makeText(this, "Ricetta aggiunta: " + r.optString("titolo"), Toast.LENGTH_SHORT).show()
            return true
        } catch (e: Exception) {
            Toast.makeText(this, "Ricetta non valida: " + e.message, Toast.LENGTH_LONG).show()
            return false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 77 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val txt = contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
            importText(txt)
        } catch (e: Exception) {
            Toast.makeText(this, "Impossibile leggere il file", Toast.LENGTH_LONG).show()
        }
        showList()
    }

    private fun copyPrompt() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("istruzioni", Prompt.TEXT))
        Toast.makeText(this, "Istruzioni copiate. Incollale in ChatGPT, Claude o Gemini e allega PDF o foto della ricetta.", Toast.LENGTH_LONG).show()
    }

    private fun pasteRecipe() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        if (t.isBlank()) {
            Toast.makeText(this, "Appunti vuoti: copia prima la risposta dell'IA", Toast.LENGTH_LONG).show()
            return
        }
        importText(t)
        showList()
    }

    // ---------- editor ricetta a mano ----------

    private fun field(hint: String, text: String, multi: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(text)
        e.textSize = 16f
        if (multi) {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            e.minLines = 2
        } else {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        e.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        return e
    }

    private fun smallButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 14f
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding(0, 0, 0, 0)
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(dp(46), dp(44))
        lp.setMargins(dp(3), 0, dp(3), 0)
        b.layoutParams = lp
        return b
    }

    private class RowIng(val box: LinearLayout, val nome: EditText, val qta: EditText, val unita: EditText, val nota: EditText, val orig: JSONObject?)
    private class RowStep(val box: LinearLayout, val titolo: EditText, val testo: EditText, val durata: EditText, val orig: JSONObject?)

    private fun num(e: EditText): Double = e.text.toString().trim().replace(',', '.').toDoubleOrNull() ?: 0.0

    private fun showEditor(rec: JSONObject?) {
        screen = "edit"
        handler.removeCallbacks(ticker)
        root.removeAllViews()
        root.addView(tv(if (rec == null) "Nuova ricetta" else "Modifica ricetta", 22f, true))

        val fTit = field("Titolo", rec?.optString("titolo") ?: "")
        val fBreve = field("Nome breve (es. Ossobuco)", rec?.optString("nome_breve") ?: "")
        val fPor = numField(if (rec != null) Engine.fmtField(rec.optDouble("porzioni", 4.0)) else "4")
        val fPrep = numField(if (rec != null) Engine.fmtField(Engine.prepMin(rec)) else "30")
        root.addView(fTit)
        root.addView(fBreve)
        root.addView(rowOf(fPor, labelView("  persone")))
        root.addView(tv("Minuti di avviso prima dell'inizio per preparare la linea", 13f, false, Color.GRAY))
        root.addView(fPrep)

        val ingBox = LinearLayout(this)
        ingBox.orientation = LinearLayout.VERTICAL
        val ings = ArrayList<RowIng>()
        val stepBox = LinearLayout(this)
        stepBox.orientation = LinearLayout.VERTICAL
        val steps = ArrayList<RowStep>()

        fun addIng(o: JSONObject?) {
            val box = LinearLayout(this)
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(0, dp(6), 0, dp(6))
            val nome = EditText(this)
            nome.hint = "Ingrediente"
            nome.setText(o?.optString("nome") ?: "")
            nome.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            nome.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val q = o?.optDouble("qta", 0.0) ?: 0.0
            val qta = numField(if (q > 0.0) Engine.fmtField(q) else "")
            qta.hint = "qtà"
            qta.layoutParams = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
            val unita = EditText(this)
            unita.hint = "unità"
            unita.setText(o?.optString("unita") ?: "")
            unita.inputType = InputType.TYPE_CLASS_TEXT
            unita.layoutParams = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
            val nota = field("nota (facoltativa)", o?.optString("nota") ?: "")
            nota.textSize = 14f
            val row = RowIng(box, nome, qta, unita, nota, o)
            val del = smallButton("✕") {
                ings.remove(row)
                ingBox.removeView(box)
            }
            box.addView(rowOf(nome, qta, unita, del))
            box.addView(nota)
            ings.add(row)
            ingBox.addView(box)
        }

        fun addStep(o: JSONObject?, dur: Double) {
            val box = card(Color.parseColor("#F4F4F4"))
            val titolo = field("Titolo del passo", o?.optString("titolo") ?: "")
            val testo = field("Cosa fare. Quantità che dipendono dalle persone tra graffe: {50 g}", o?.optString("testo") ?: "", true)
            val durata = numField(Engine.fmtField(dur))
            val row = RowStep(box, titolo, testo, durata, o)
            fun move(delta: Int) {
                val i = steps.indexOf(row)
                val j = i + delta
                if (i < 0 || j < 0 || j >= steps.size) return
                steps.removeAt(i)
                steps.add(j, row)
                stepBox.removeView(box)
                stepBox.addView(box, j)
            }
            box.addView(titolo)
            box.addView(testo)
            box.addView(tv("Durata in minuti (0 = passo manuale)", 13f, false, Color.GRAY))
            box.addView(rowOf(durata,
                smallButton("▲") { move(-1) }, smallButton("▼") { move(1) },
                smallButton("✕") {
                    steps.remove(row)
                    stepBox.removeView(box)
                }))
            steps.add(row)
            stepBox.addView(box)
        }

        root.addView(tv("Ingredienti", 18f, true))
        root.addView(ingBox)
        root.addView(button("+ Aggiungi ingrediente") { addIng(null) })
        root.addView(tv("Passi (si susseguono da soli, ognuno con la sua durata)", 18f, true))
        root.addView(stepBox)
        root.addView(button("+ Aggiungi passo") { addStep(null, 1.0) })

        if (rec != null) {
            val ia = rec.optJSONArray("ingredienti") ?: JSONArray()
            for (i in 0 until ia.length()) addIng(ia.getJSONObject(i))
            val fa = rec.getJSONArray("fasi")
            val d = Engine.durs(rec)
            for (i in 0 until fa.length()) addStep(fa.getJSONObject(i), d[i])
        } else {
            addIng(null)
            addStep(null, 1.0)
        }

        root.addView(button("SALVA RICETTA") {
            val titolo = fTit.text.toString().trim()
            val valid = steps.filter { it.titolo.text.toString().trim().isNotEmpty() }
            if (titolo.isEmpty()) {
                Toast.makeText(this, "Manca il titolo", Toast.LENGTH_SHORT).show()
            } else if (valid.isEmpty()) {
                Toast.makeText(this, "Serve almeno un passo con il titolo", Toast.LENGTH_SHORT).show()
            } else {
                val out = if (rec != null) JSONObject(rec.toString()) else JSONObject()
                out.put("titolo", titolo)
                val breve = fBreve.text.toString().trim()
                if (breve.isNotEmpty()) out.put("nome_breve", breve) else out.remove("nome_breve")
                out.put("porzioni", Math.max(1, Math.round(num(fPor)).toInt()))
                out.put("preparazione_min", num(fPrep))
                val ia = JSONArray()
                for (r in ings) {
                    val nome = r.nome.text.toString().trim()
                    if (nome.isEmpty()) continue
                    val o = if (r.orig != null) JSONObject(r.orig.toString()) else JSONObject()
                    o.put("nome", nome)
                    o.put("qta", num(r.qta))
                    o.put("unita", r.unita.text.toString().trim())
                    val nt = r.nota.text.toString().trim()
                    if (nt.isNotEmpty()) o.put("nota", nt) else o.remove("nota")
                    ia.put(o)
                }
                out.put("ingredienti", ia)
                val fa = JSONArray()
                for (r in valid) {
                    val o = if (r.orig != null) JSONObject(r.orig.toString()) else JSONObject()
                    o.put("titolo", r.titolo.text.toString().trim())
                    o.put("testo", r.testo.text.toString().trim())
                    o.put("durata_min", Math.max(0.0, num(r.durata)))
                    o.remove("min_prima")
                    fa.put(o)
                }
                out.put("fasi", fa)
                if (rec != null && !Store.isBundled(rec.optString("id"))) {
                    Store.save(this, out)
                } else {
                    out.remove("id")
                    Store.saveNew(this, out)
                }
                Toast.makeText(this, "Ricetta salvata", Toast.LENGTH_SHORT).show()
                showList()
            }
        })
        if (rec != null && !Store.isBundled(rec.optString("id"))) {
            root.addView(button("Elimina ricetta") {
                AlertDialog.Builder(this)
                    .setMessage("Eliminare definitivamente questa ricetta?")
                    .setPositiveButton("Sì") { _, _ ->
                        Store.delete(this, rec.optString("id"))
                        sel.remove(rec.optString("id"))
                        showList()
                    }
                    .setNegativeButton("No", null)
                    .show()
            })
        }
        root.addView(button("Annulla") { showList() })
        scroll.scrollTo(0, 0)
    }

    // ---------- schermata 2: orari, persone e ingredienti ----------

    private fun timePicker(): TimePicker {
        val p = TimePicker(this)
        p.setIs24HourView(true)
        p.hour = 19
        p.minute = 0
        return p
    }

    private fun serveOf(p: TimePicker): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, p.hour)
        c.set(Calendar.MINUTE, p.minute)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= System.currentTimeMillis() + 60000) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    inner class Block(val rec: JSONObject) {
        val box = LinearLayout(this@MainActivity)
        val ownBox = LinearLayout(this@MainActivity)
        val ownPicker: TimePicker
        val spin = Spinner(this@MainActivity)
        val d = Engine.durs(rec)
        var factor = 1.0
        private var busy = false
        private val fields = ArrayList<EditText?>()
        private val bases = ArrayList<Double>()
        private var porField: EditText? = null
        private val basePor = rec.optInt("porzioni", 0)

        private fun refresh(except: EditText?) {
            busy = true
            val pf = porField
            if (pf != null && pf !== except) pf.setText(Engine.fmtField(basePor * factor))
            for (i in 0 until fields.size) {
                val f = fields[i]
                if (f != null && f !== except) f.setText(Engine.fmtField(bases[i] * factor))
            }
            busy = false
        }

        private fun watch(et: EditText, base: Double) {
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

        init {
            box.orientation = LinearLayout.VERTICAL
            box.addView(tv(rec.optString("titolo"), 22f, true))
            val fasi = rec.getJSONArray("fasi")
            val names = ArrayList<String>()
            for (i in 0 until fasi.length()) {
                names.add((i + 1).toString() + ". " + fasi.getJSONObject(i).optString("titolo") + " (" + fmtDur(d[i]) + ")")
            }
            spin.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            box.addView(tv("Da quale passo parti? (i passi prima si considerano già fatti)", 16f, true))
            box.addView(spin)

            ownBox.orientation = LinearLayout.VERTICAL
            ownBox.addView(tv("A che ora in tavola: " + Engine.nome(rec), 16f, true))
            ownPicker = timePicker()
            ownBox.addView(ownPicker)
            ownBox.visibility = View.GONE
            box.addView(ownBox)
            box.addView(tv("Durata totale circa " + fmtDur(d.sum()) + ". Avviso 'prepara la linea' " + Engine.fmtQ(Engine.prepMin(rec)) + " min prima.", 13f, false, Color.GRAY))

            if (basePor > 0) {
                box.addView(tv("Quante persone?", 16f, true))
                val et = numField(Engine.fmtField(basePor.toDouble()))
                porField = et
                watch(et, basePor.toDouble())
                box.addView(rowOf(et, labelView("  persone")))
            }
            box.addView(tv("Ingredienti (cambia una quantità e il resto si adatta)", 16f, true))
            val ing = rec.optJSONArray("ingredienti") ?: JSONArray()
            for (i in 0 until ing.length()) {
                val o = ing.getJSONObject(i)
                val q = o.optDouble("qta", 0.0)
                val u = o.optString("unita", "")
                val nota = o.optString("nota", "")
                val nome = o.optString("nome", "")
                val cb = CheckBox(this@MainActivity)
                if (q > 0.0) {
                    val label = (if (u.isNotBlank()) u + " " else "") + nome + (if (nota.isNotBlank()) " (" + nota + ")" else "")
                    val et = numField(Engine.fmtField(q))
                    fields.add(et)
                    bases.add(q)
                    watch(et, q)
                    box.addView(rowOf(cb, et, labelView(" " + label)))
                } else {
                    fields.add(null)
                    bases.add(0.0)
                    box.addView(rowOf(cb, labelView("q.b. " + nome)))
                }
            }
        }

        fun rest(): Double {
            var r = 0.0
            for (i in spin.selectedItemPosition until d.size) r += d[i]
            return r
        }

        fun makeLine(serve: Long): JSONObject {
            val from = spin.selectedItemPosition
            val n = d.size
            val start = serve - (rest() * 60000.0).toLong()
            val ext = JSONArray()
            for (i in 0 until n) ext.put(0.0)
            val line = JSONObject()
            line.put("id", rec.optString("id"))
            line.put("from", from)
            line.put("f", factor)
            line.put("serve", serve)
            line.put("start", start)
            line.put("c", from)
            line.put("s", 0L)
            line.put("pa", 0L)
            line.put("ext", ext)
            return line
        }
    }

    private fun showSetup(list: List<JSONObject>) {
        screen = "setup"
        root.removeAllViews()
        val blocks = list.map { Block(it) }
        val multi = blocks.size > 1
        var separate = false

        val commonBox = LinearLayout(this)
        commonBox.orientation = LinearLayout.VERTICAL
        commonBox.addView(tv("A che ora vuoi servire in tavola?", 18f, true))
        val commonPicker = timePicker()
        commonBox.addView(commonPicker)

        if (multi) {
            root.addView(tv("Più ricette insieme", 22f, true))
            val rg = RadioGroup(this)
            val r1 = RadioButton(this)
            r1.id = 101
            r1.text = "Tutte insieme (un'ora di servizio per tutte)"
            val r2 = RadioButton(this)
            r2.id = 102
            r2.text = "Separate (un'ora per ogni ricetta)"
            rg.addView(r1)
            rg.addView(r2)
            rg.check(101)
            rg.setOnCheckedChangeListener { _, id ->
                separate = (id == 102)
                commonBox.visibility = if (separate) View.GONE else View.VISIBLE
                for (b in blocks) b.ownBox.visibility = if (separate) View.VISIBLE else View.GONE
            }
            root.addView(rg)
        }
        root.addView(commonBox)
        for (b in blocks) {
            val sep = View(this)
            sep.setBackgroundColor(Color.parseColor("#CCCCCC"))
            sep.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
            root.addView(sep)
            root.addView(b.box)
        }

        root.addView(tv(" ", 8f))
        root.addView(button("PARTI (servizio all'ora scelta)") {
            val common = serveOf(commonPicker)
            startAll(blocks) { b -> if (separate) serveOf(b.ownPicker) else common }
        })
        root.addView(button("PARTI ORA da questo passo") {
            val now = System.currentTimeMillis()
            startAll(blocks) { b -> now + (b.rest() * 60000.0).toLong() }
        })
        root.addView(button("Indietro") { showList() })
        scroll.scrollTo(0, 0)
    }

    private fun startAll(blocks: List<Block>, serveFor: (Block) -> Long) {
        val lines = JSONArray()
        for (b in blocks) lines.put(b.makeLine(serveFor(b)))
        val run = JSONObject()
        run.put("v", 2)
        run.put("lines", lines)
        Engine.saveRun(this, run)
        var late = false
        for (li in 0 until blocks.size) {
            val line = lines.getJSONObject(li)
            Engine.scheduleStart(this, blocks[li].rec, line, li)
            if (line.getLong("start") < System.currentTimeMillis() - 60000L) late = true
        }
        if (late) Toast.makeText(this, "L'inizio previsto di una ricetta è già passato: puoi partire quando vuoi.", Toast.LENGTH_LONG).show()
        showRun()
    }

    // ---------- schermata 3: preparazione in corso ----------

    private fun sigOf(run: JSONObject, now: Long): String {
        val sb = StringBuilder()
        val lines = run.getJSONArray("lines")
        for (li in 0 until lines.length()) {
            val line = lines.getJSONObject(li)
            val cur = Engine.current(line, ds[li], now)
            sb.append(cur).append('|').append(line.optLong("s", 0L)).append('|').append(line.optLong("pa", 0L)).append('|')
                .append(line.getJSONArray("ext")).append('|').append(line.optLong("start", 0L)).append('|')
                .append(now < line.optLong("start", 0L)).append(';')
        }
        sb.append(showIng)
        return sb.toString()
    }

    private fun countdownText(line: JSONObject, d: DoubleArray, cur: Int, now: Long): String {
        val s = line.optLong("s", 0L)
        val dm = Engine.durMs(line, d, cur)
        if (s == 0L) {
            val start = line.getLong("start")
            return if (now < start) "Si parte tra " + mmss(start - now) + ". Premi PLAY quando sei pronto"
            else "Premi PLAY per iniziare"
        }
        if (Engine.paused(line)) {
            val pa = line.getLong("pa")
            return if (dm <= 0L) "IN PAUSA" else "IN PAUSA: restano " + mmss(dm - (pa - s))
        }
        if (dm <= 0L) return "Passo manuale: premi ⏭ quando hai finito"
        return "Timer " + mmss(s + dm - now)
    }

    private fun loadAll(run: JSONObject): Boolean {
        val lines = run.getJSONArray("lines")
        val rl = ArrayList<JSONObject>()
        val dl = ArrayList<DoubleArray>()
        for (li in 0 until lines.length()) {
            val rec = Engine.recipe(this, lines.getJSONObject(li)) ?: return false
            rl.add(rec)
            dl.add(Engine.durs(rec))
        }
        recs = rl
        ds = dl
        return lines.length() > 0
    }

    private fun ctrlButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 15f
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(dp(4), dp(8), dp(4), dp(8))
        b.layoutParams = lp
        return b
    }

    private fun servText(end: Long, now: Long): String =
        "Servizio previsto: " + dayLabel(end) + " ore " + hm(end) + " (mancano " + mmss(end - now) + ")"

    private fun showRun() {
        val run = Engine.loadRun(this)
        if (run == null || !run.has("lines") || !loadAll(run)) {
            if (run != null) Engine.cancelAll(this, run)
            Engine.saveRun(this, null)
            showList()
            return
        }
        val lines = run.getJSONArray("lines")
        val nl = lines.length()
        val now = System.currentTimeMillis()
        val curs = IntArray(nl)
        var allDone = true
        for (li in 0 until nl) {
            curs[li] = Engine.current(lines.getJSONObject(li), ds[li], now)
            if (curs[li] >= 0) allDone = false
        }
        if (allDone) {
            finishRun(run)
            return
        }
        lastSig = sigOf(run, now)
        screen = "run"
        countdowns.clear()
        servLabels.clear()
        root.removeAllViews()
        root.addView(tv("Timer cucina", 24f, true))
        root.addView(button("Stop suono") {
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager).cancelAll()
        })

        val plans = ArrayList<Pair<LongArray, LongArray>?>()
        for (li in 0 until nl) {
            val line = lines.getJSONObject(li)
            val rec = recs[li]
            val factor = line.optDouble("f", 1.0)
            val n = ds[li].size
            val head = card(Color.parseColor(colors[li % colors.size]))
            val por = rec.optInt("porzioni", 0)
            head.addView(tv(rec.optString("titolo") + (if (por > 0) " – " + Engine.fmtQ(por * factor) + " persone" else ""), 17f, true))
            if (curs[li] >= 0) {
                val pl = Engine.plan(line, ds[li], now)
                plans.add(pl)
                val sl = tv(servText(pl.second[n - 1], now), 15f)
                servLabels[li] = sl
                head.addView(sl)
            } else {
                plans.add(null)
                head.addView(tv("Finita ✔", 15f))
            }
            root.addView(head)
        }

        root.addView(button(if (showIng) "Nascondi ingredienti" else "Mostra ingredienti") {
            showIng = !showIng
            showRun()
        })
        if (showIng) {
            for (li in 0 until nl) {
                val c = card(Color.parseColor("#F4F4F4"))
                c.addView(tv(Engine.nome(recs[li]), 16f, true))
                for (l in Engine.ingLines(recs[li], lines.getJSONObject(li).optDouble("f", 1.0))) c.addView(tv(l, 15f))
                root.addView(c)
            }
        }

        for (li in 0 until nl) {
            val cur = curs[li]
            if (cur < 0) continue
            val line = lines.getJSONObject(li)
            val rec = recs[li]
            val d = ds[li]
            val n = d.size
            val fasi = rec.getJSONArray("fasi")
            val factor = line.optDouble("f", 1.0)
            val f = fasi.getJSONObject(cur)
            val pl = plans[li]!!
            val started = Engine.started(line)
            val paused = Engine.paused(line)

            // passo in corso: verde
            val c = card(Color.parseColor("#D9F2D0"))
            c.addView(tv("Ora devi fare:  [" + Engine.nome(rec) + "]", 14f, true, Color.parseColor("#555555")))
            c.addView(tv(hm(pl.first[cur]) + "  " + f.optString("titolo"), 19f, true))
            val cd = tv(countdownText(line, d, cur, now), 18f, true, Color.parseColor("#B00020"))
            countdowns[li] = cd
            c.addView(cd)
            c.addView(tv(Engine.scaleText(f.optString("testo"), factor), 15f))
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.addView(ctrlButton("⏮") { if (Engine.prev(this, li)) showRun() })
            row.addView(ctrlButton(if (started && !paused) "⏸ Pausa" else "▶ Play") {
                if (started && !paused) Engine.pause(this, li) else Engine.play(this, li)
                showRun()
            })
            row.addView(ctrlButton("⏭") {
                if (started) {
                    AlertDialog.Builder(this)
                        .setMessage("Passare al prossimo passo di " + Engine.nome(rec) + "?")
                        .setPositiveButton("Sì") { _, _ ->
                            Engine.next(this, li)
                            showRun()
                        }
                        .setNegativeButton("No", null)
                        .show()
                } else {
                    Engine.next(this, li)
                    showRun()
                }
            })
            c.addView(row)
            if (!started && now < line.getLong("start")) {
                c.addView(button("Rimanda l'inizio di 5 minuti") {
                    Engine.extend(this, li, 5.0)
                    showRun()
                })
            } else if (started) {
                c.addView(button("+5 minuti al timer") {
                    Engine.extend(this, li, 5.0)
                    showRun()
                })
            }
            root.addView(c)

            // passo successivo: giallo, gia' aperto
            if (cur + 1 < n) {
                val nx = fasi.getJSONObject(cur + 1)
                val y = card(Color.parseColor("#FFE9B0"))
                y.addView(tv("Poi:  [" + Engine.nome(rec) + "]", 14f, true, Color.parseColor("#555555")))
                y.addView(tv(hm(pl.first[cur + 1]) + "  " + nx.optString("titolo") + "  (" + fmtDur(d[cur + 1]) + ")", 17f, true))
                y.addView(tv(Engine.scaleText(nx.optString("testo"), factor), 15f))
                root.addView(y)
            }
        }

        // altri passi di tutte le ricette, in ordine di orario
        class Item(val t: Long, val li: Int, val i: Int)
        val items = ArrayList<Item>()
        for (li in 0 until nl) {
            val cur = curs[li]
            if (cur < 0) continue
            for (i in cur + 2 until ds[li].size) items.add(Item(plans[li]!!.first[i], li, i))
        }
        items.sortBy { it.t }
        if (items.isNotEmpty()) {
            root.addView(tv("Prossimi", 18f, true))
            for (x in items) {
                val f = recs[x.li].getJSONArray("fasi").getJSONObject(x.i)
                root.addView(tv("    " + hm(x.t) + "  [" + Engine.nome(recs[x.li]) + "] " + f.optString("titolo") + "  (" + fmtDur(ds[x.li][x.i]) + ")", 15f, false, Color.parseColor("#666666")))
            }
        }

        // passi gia' fatti: solo il titolo
        var anyDone = false
        for (li in 0 until nl) {
            val line = lines.getJSONObject(li)
            val fasi = recs[li].getJSONArray("fasi")
            val c = line.optInt("c", 0)
            for (i in line.optInt("from", 0) until Math.min(c, fasi.length())) {
                if (!anyDone) {
                    root.addView(tv("Già fatti", 18f, true))
                    anyDone = true
                }
                root.addView(tv("✔  [" + Engine.nome(recs[li]) + "] " + fasi.getJSONObject(i).optString("titolo"), 15f, false, Color.GRAY))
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
        if (run == null || !run.has("lines") || run.getJSONArray("lines").length() != recs.size) {
            showRun()
            return
        }
        val now = System.currentTimeMillis()
        val lines = run.getJSONArray("lines")
        var allDone = true
        for (li in 0 until lines.length()) {
            if (Engine.current(lines.getJSONObject(li), ds[li], now) >= 0) allDone = false
        }
        if (allDone || sigOf(run, now) != lastSig) {
            showRun()
            return
        }
        for (li in 0 until lines.length()) {
            val line = lines.getJSONObject(li)
            val cur = Engine.current(line, ds[li], now)
            if (cur < 0) continue
            countdowns[li]?.text = countdownText(line, ds[li], cur, now)
            val pl = Engine.plan(line, ds[li], now)
            servLabels[li]?.text = servText(pl.second[ds[li].size - 1], now)
        }
    }

    private fun finishRun(run: JSONObject) {
        Engine.cancelAll(this, run)
        Engine.saveRun(this, null)
        Toast.makeText(this, "Finito! Buon appetito!", Toast.LENGTH_LONG).show()
        showList()
    }

    private fun cancelRun() {
        val run = Engine.loadRun(this)
        if (run != null) Engine.cancelAll(this, run)
        Engine.saveRun(this, null)
        showList()
    }
}
