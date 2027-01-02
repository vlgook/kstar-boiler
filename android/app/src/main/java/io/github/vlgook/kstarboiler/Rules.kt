package io.github.vlgook.kstarboiler

/**
 * Правила керування бойлером. Чиста функція без Android, щоб логіку можна було перевірити окремо.
 *
 * Порядок пріоритетів:
 *  1. Ручний режим (до його завершення). Ручне «увімкнено» скасовується без мережі, коли SoC ≤ [Cfg.floorSoc].
 *  2. Немає свіжих даних станції – розетку не чіпаємо.
 *  3. Мережі немає, до її появи за графіком ≤ [Cfg.leadMin] хв або вона запізнюється не більше ніж на
 *     [Cfg.tolMin] хв – вимкнути, щоб мережа прийшла на вимкнений бойлер.
 *     Якщо мережа є, коли за графіком її мають дати, нічого не перемикаємо.
 *  4. Мережа є, триває пауза після її появи ([In.pauseUntil]) – вимкнути. Тривалість вибирає [Engine]; типово 15 хв
 *     за графіком, 45 хв, якщо до наступного відключення менше 2 год, 30 хв поза графіком.
 *  5. Гістерезис за SoC: ≥ [Cfg.socOn] – увімкнути, ≤ поріг вимкнення – вимкнути, між ними – лишити як є.
 *     Поріг вимкнення: з мережею [Cfg.socOff]; в аварійному острові [Cfg.socOffUnsched];
 *     в острові за графіком – резерв [Cfg.reserveSoc] плюс заряд, потрібний дому до кінця вікна
 *     (навантаження без бойлера × час, що лишився ÷ ємність), але не вище [Cfg.socOn] − 5.
 */
object Rules {
    data class Cfg(
        val socOn: Int, val socOff: Int, val socOffUnsched: Int, val leadMin: Int, val floorSoc: Int,
        val capKwh: Double, val reserveSoc: Int, val tolMin: Int = 15
    )

    data class In(
        val now: Long,
        val dataOk: Boolean,
        val island: Boolean,
        val soc: Double,
        val pauseUntil: Long,      // 0 – паузи немає
        val nextOn: Long,          // кінець поточного (або щойно минулого, в межах допуску) вікна відключення за графіком, 0 – немає
        val lastWanted: Boolean?,  // попереднє рішення правил
        val plugOn: Boolean?,      // фактичний стан розетки
        val ovOn: Boolean?,        // ручний режим: бажаний стан
        val ovUntil: Long,
        val unsched: Boolean,      // острів поза графіком (аварійне відключення або графік недоступний)
        val schedEnd: Long,        // кінець вікна за графіком для поточного острова, 0 – невідомо
        val loadW: Double          // навантаження дому без бойлера, Вт (NaN – невідомо)
    )

    /** want = null – нічого не робити. remember = false – рішення тимчасове, не запам'ятовувати як стан правил. */
    data class Out(val want: Boolean?, val reason: String, val cancelOverride: Boolean = false, val remember: Boolean = true)

    fun decide(i: In, c: Cfg): Out {
        val ovActive = i.ovOn != null && i.now < i.ovUntil
        if (ovActive) {
            if (i.ovOn == true && i.dataOk && i.island && !i.soc.isNaN() && i.soc <= c.floorSoc)
                return Out(false, "Ручне ввімкнення скасовано: без мережі SoC ${fmt(i.soc)}% ≤ ${c.floorSoc}%", cancelOverride = true)
            return Out(i.ovOn, if (i.ovOn == true) "Ручний режим: увімкнено" else "Ручний режим: вимкнено", remember = false)
        }
        if (!i.dataOk || i.soc.isNaN()) return Out(null, "Немає свіжих даних станції – розетку не змінюю")

        // без мережі: від leadMin до планової появи мережі і до +tolMin після неї бойлер вимкнений,
        // щоб мережа прийшла на вимкнений бойлер навіть із запізненням
        if (c.leadMin > 0 && i.island && i.nextOn > 0 &&
            i.now >= i.nextOn - c.leadMin * 60_000L && i.now <= i.nextOn + c.tolMin * 60_000L) {
            return if (i.now < i.nextOn) Out(false, "За ${((i.nextOn - i.now + 59_999) / 60_000)} хв мережа має з'явитися за графіком")
            else Out(false, "Мережа запізнюється на ${((i.now - i.nextOn) / 60_000)} хв: чекаю до ${c.tolMin} хв")
        }

        if (!i.island && i.now < i.pauseUntil) {
            val left = ((i.pauseUntil - i.now + 59_999) / 60_000).toInt()
            return Out(false, "Мережа з'явилася: пауза ще $left хв")
        }

        val (off, where) = offThreshold(i, c)
        if (i.soc >= c.socOn) return Out(true, "SoC ${fmt(i.soc)}% ≥ ${c.socOn}%, $where")
        if (i.soc <= off) return Out(false, "SoC ${fmt(i.soc)}% ≤ $off%, $where")
        val keep = i.lastWanted ?: i.plugOn ?: return Out(null, "SoC ${fmt(i.soc)}% між порогами, $where")
        return Out(keep, "SoC ${fmt(i.soc)}% між $off і ${c.socOn}% – " + (if (keep) "лишаю ввімкненим" else "чекаю ${c.socOn}%") + ", $where")
    }

    /** Поріг вимкнення і пояснення для поточної ситуації. */
    fun offThreshold(i: In, c: Cfg): Pair<Int, String> {
        if (!i.island) return c.socOff to "мережа є"
        if (i.unsched) return c.socOffUnsched to "аварійне відключення"
        if (i.schedEnd > i.now && !i.loadW.isNaN() && c.capKwh > 0) {
            val hours = (i.schedEnd - i.now) / 3_600_000.0
            val need = i.loadW / 1000.0 * hours / c.capKwh * 100.0
            val hi = maxOf(c.reserveSoc, c.socOn - 5)
            val off = Math.ceil(c.reserveSoc + need).toInt().coerceIn(c.reserveSoc, hi)
            val left = ((i.schedEnd - i.now + 59_999) / 60_000).toInt()
            return off to "без мережі за графіком, до кінця ${left / 60} год ${left % 60} хв, дому треба ~${fmt(need)}%"
        }
        return c.socOff to "без мережі"
    }

    private fun fmt(v: Double) = if (v == Math.floor(v)) v.toInt().toString() else "%.1f".format(v)
}
