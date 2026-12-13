package io.github.vlgook.kstarboiler

/**
 * Правила керування бойлером. Чиста функція без Android, щоб логіку можна було перевірити окремо.
 *
 * Порядок пріоритетів:
 *  1. Ручний режим (до його завершення). Ручне «увімкнено» скасовується без мережі, коли SoC ≤ [Cfg.floorSoc].
 *  2. Немає свіжих даних станції – розетку не чіпаємо.
 *  3. За [Cfg.leadMin] хв до відключення за графіком – вимкнути.
 *  4. Мережа з'явилася менше ніж [Cfg.pauseMin] хв тому – вимкнути.
 *  5. Гістерезис за SoC (і з мережею, і без неї): ≥ [Cfg.socOn] – увімкнути, ≤ [Cfg.socOff] – вимкнути,
 *     між порогами – лишити попереднє рішення.
 */
object Rules {
    data class Cfg(val socOn: Int, val socOff: Int, val pauseMin: Int, val leadMin: Int, val floorSoc: Int)

    data class In(
        val now: Long,
        val dataOk: Boolean,
        val island: Boolean,
        val soc: Double,
        val gridBackAt: Long,      // 0 – невідомо або давно
        val nextOutage: Long,      // 0 – немає в графіку
        val lastWanted: Boolean?,  // попереднє рішення правил
        val plugOn: Boolean?,      // фактичний стан розетки
        val ovOn: Boolean?,        // ручний режим: бажаний стан
        val ovUntil: Long
    )

    /** want = null – нічого не робити. cancelOverride – ручний режим треба зняти. */
    data class Out(val want: Boolean?, val reason: String, val cancelOverride: Boolean = false)

    fun decide(i: In, c: Cfg): Out {
        val ovActive = i.ovOn != null && i.now < i.ovUntil
        if (ovActive) {
            if (i.ovOn == true && i.dataOk && i.island && !i.soc.isNaN() && i.soc <= c.floorSoc)
                return Out(false, "Ручне ввімкнення скасовано: без мережі SoC ${fmt(i.soc)}% ≤ ${c.floorSoc}%", cancelOverride = true)
            return Out(i.ovOn, if (i.ovOn == true) "Ручний режим: увімкнено" else "Ручний режим: вимкнено")
        }
        if (!i.dataOk || i.soc.isNaN()) return Out(null, "Немає свіжих даних станції – розетку не змінюю")

        if (i.nextOutage > 0 && i.now >= i.nextOutage - c.leadMin * 60_000L && i.now < i.nextOutage)
            return Out(false, "За ${c.leadMin} хв відключення за графіком")

        if (!i.island && i.gridBackAt > 0 && i.now - i.gridBackAt < c.pauseMin * 60_000L) {
            val left = ((c.pauseMin * 60_000L - (i.now - i.gridBackAt) + 59_999) / 60_000).toInt()
            return Out(false, "Мережа з'явилася: пауза ще $left хв")
        }

        val where = if (i.island) "без мережі" else "мережа є"
        if (i.soc >= c.socOn) return Out(true, "SoC ${fmt(i.soc)}% ≥ ${c.socOn}%, $where")
        if (i.soc <= c.socOff) return Out(false, "SoC ${fmt(i.soc)}% ≤ ${c.socOff}%, $where")
        val keep = i.lastWanted ?: i.plugOn ?: return Out(null, "SoC ${fmt(i.soc)}% між порогами, $where")
        return Out(keep, "SoC ${fmt(i.soc)}% між ${c.socOff} і ${c.socOn}% – " + (if (keep) "лишаю ввімкненим" else "чекаю ${c.socOn}%") + ", $where")
    }

    private fun fmt(v: Double) = if (v == Math.floor(v)) v.toInt().toString() else "%.1f".format(v)
}
