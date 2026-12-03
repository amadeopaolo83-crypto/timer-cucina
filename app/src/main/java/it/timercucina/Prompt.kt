package it.timercucina

object Prompt {
    val TEXT = """Converti la ricetta che ti allego (PDF, foto o testo) in un file JSON per l'app "Timer cucina".
Rispondi SOLO con il JSON, senza spiegazioni e senza blocchi di codice.

Formato:
{
  "titolo": "Titolo completo",
  "nome_breve": "Nome corto (max 12 caratteri)",
  "porzioni": 4,
  "preparazione_min": 30,
  "ingredienti": [
    {"nome": "Farina 00", "qta": 50, "unita": "g", "nota": "facoltativa"}
  ],
  "fasi": [
    {"titolo": "Rosola la carne", "testo": "Infarina e rosola nel burro ({50 g}) 4-5 minuti per lato.", "durata_min": 10}
  ]
}

Regole:
- qta e' un numero (punto per i decimali). Per "quanto basta" metti qta 0. Unita: g, kg, ml, l, pz, cucchiai, cucchiaini...
- Ogni fase e' UNA sola operazione, con titolo breve e testo chiaro. Le fasi scorrono in automatico una dopo l'altra: durata_min e' il tempo (in minuti, anche decimale come 0.5) che quell'operazione occupa prima di passare alla successiva. Per un gesto istantaneo (es. aggiungi la cipolla) metti 1.
- Attese reali (lievitazione, riposo, cottura in forno, frigo) sono fasi con la loro durata reale.
- L'ultima fase ("In tavola", "Pronto") ha durata_min 0.
- Nel testo delle fasi, le quantita' che dipendono dal numero di persone vanno tra graffe con l'unita', come {50 g} o {150 ml}, cosi' l'app le ricalcola. Le quantita' fisse (tempi, temperature) restano normali.
- preparazione_min = minuti prima dell'inizio per cui avvisare di preparare la linea (se non sai, 30).
- Non inventare ingredienti o passaggi che non ci sono. Se manca un tempo, stimalo in modo realistico.
- Se la ricetta e' un impasto con lievitazione lunga, spezza in fasi: impasto, riposi, pieghe, lievitazione, formatura, cottura."""
}
