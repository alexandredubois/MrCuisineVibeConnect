package app.toque.ui.screens

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.machine.DelayedStart
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.Limits
import app.toque.core.machine.Snapshot
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Ui
import java.util.Calendar
import java.util.Date

/** Uniquement sur le robot, en premier plan. Aucune programmation persistante ou distante. */
class DelayedStartScreen(a: MainActivity, private val spec: JobSpec) : Screen(a) {
    override val title = tr("Départ différé")
    override val keepAwake get() = pending != null
    private val preheat = spec.kind == JobKind.STEAM && a.prefs.steamPreheat
    private val format = android.text.format.DateFormat.getTimeFormat(a)
    private var minutes = 30
    private var pending: DelayedStart? = null
    private var lastReport = 0L
    private lateinit var shortcuts: LinearLayout
    private var selected = -1
    private lateinit var minus: View
    private lateinit var plus: View
    private lateinit var value: TextView
    private lateinit var timing: TextView
    private lateinit var notice: TextView
    private lateinit var action: View
    private lateinit var stop: View
    private var message = ""

    override fun build(): View {
        val root = Ui.vertical(c, Gravity.CENTER)
        root.setPadding(Ui.u(48), Ui.u(10), Ui.u(48), Ui.u(16))
        val card = Ui.card(c)
        card.gravity = Gravity.CENTER
        card.setPadding(Ui.u(24), Ui.u(18), Ui.u(24), Ui.u(18))
        val setting = spec.phases.single().setting
        val details = listOf(spec.label, Ui.duration((spec.totalMs / 1000).toInt()),
            setting.temperatureC.toString() + " °C", tr("Vitesse 0")).joinToString("   ·   ")
        card.addView(Ui.text(c, details, 23f, Ui.TEXT, Ui.MEDIUM), Ui.lp(Ui.WRAP))
        card.addView(Ui.text(c, if (preheat) tr("Préchauffage en plus, 10 min maximum")
            else tr("Montée en température comprise"), 17f, Ui.TEXT2), Ui.lp(Ui.WRAP, t = 4))
        card.addView(Ui.text(c, tr("Démarrage dans"), 20f, Ui.ACCENT_INK, Ui.MEDIUM), Ui.lp(Ui.WRAP, t = 20))
        val row = Ui.horizontal(c, Gravity.CENTER)
        fun adjust(delta: Int, icon: Icon.Kind, label: String) =
            Ui.button(c, "", Ui.Style.SECONDARY, icon, height = 72, textSize = 25f, padH = 0) {
                change(delta)
            }.apply { contentDescription = label }
        minus = adjust(-1, Icon.Kind.MINUS, tr("Réduire le délai"))
        plus = adjust(1, Icon.Kind.PLUS, tr("Augmenter le délai"))
        value = Ui.fitText(c, 62f, 38f, Ui.TEXT, Ui.MEDIUM).apply { gravity = Gravity.CENTER }
        row.addView(minus, Ui.lp(Ui.u(74)))
        row.addView(value, Ui.lp(Ui.u(330), Ui.u(84)))
        row.addView(plus, Ui.lp(Ui.u(74)))
        card.addView(row, Ui.lp(Ui.WRAP, t = 2))
        shortcuts = Ui.horizontal(c, Gravity.CENTER)
        card.addView(shortcuts, Ui.lp(Ui.WRAP, t = 4, b = 8))
        timing = Ui.text(c, "", 23f, Ui.TEXT, Ui.MEDIUM)
        card.addView(timing, Ui.lp(Ui.WRAP, t = 6))
        notice = Ui.text(c, "", 17f, Ui.WARN).apply { gravity = Gravity.CENTER }
        card.addView(notice, Ui.lp(t = 18))
        root.addView(card, Ui.lp())
        action = Ui.button(c, tr("Programmer le départ"), Ui.Style.PRIMARY, Icon.Kind.TIMER, height = 72) {
            if (pending == null) arm()
        }
        stop = Ui.button(c, tr("Annuler le départ"), Ui.Style.DANGER, Icon.Kind.CLOSE, height = 72) {
            cancel()
            a.back()
        }
        root.addView(action, Ui.lp(Ui.u(420), t = 16))
        root.addView(stop, Ui.lp(Ui.u(420), t = 16))
        render()
        return root
    }

    private fun change(delta: Int) {
        if (pending != null) return
        minutes = DelayedStart.adjust(minutes, delta)
        message = ""
        render()
    }

    override fun onKnob(delta: Int): Boolean { change(delta); return true }
    override fun onKnobPress() = true // La molette ne programme jamais un départ par accident.

    private fun arm() {
        if (a.current !== this || a.delayBlocked || !DelayedStart.eligible(spec)) return
        DelayedStart.refusal(a.snapshot)?.let { message = it; render(); return }
        lastReport = SystemClock.elapsedRealtime()
        pending = DelayedStart(spec, minutes, lastReport)
        message = ""
        render()
        view.postDelayed(tick, 250)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (pending == null) return
            if (a.current !== this@DelayedStartScreen || a.delayBlocked ||
                SystemClock.elapsedRealtime() - lastReport > DelayedStart.MAX_GAP) {
                cancel()
                return
            }
            render()
            view.postDelayed(this, 250)
        }
    }

    override fun onHide() = cancel()

    fun cancel() {
        if (pending == null) return
        pending = null
        view.removeCallbacks(tick)
        message = tr("Départ différé annulé")
        render()
    }

    override fun onSnapshot(s: Snapshot) {
        val plan = pending
        if (plan == null) {
            if (SystemClock.elapsedRealtime() - lastReport >= 1000) {
                lastReport = SystemClock.elapsedRealtime()
                render()
            }
            return
        }
        lastReport = SystemClock.elapsedRealtime()
        if (a.current !== this || a.delayBlocked) return cancel()
        when (plan.observe(s, lastReport)) {
            DelayedStart.Result.WAIT -> return
            DelayedStart.Result.CANCEL -> {
                cancel()
                DelayedStart.refusal(s)?.let { message += " · " + it; render() }
            }
            DelayedStart.Result.START -> {
                pending = null
                view.removeCallbacks(tick)
                a.back()
                a.machine.startDelayed(spec, plan.due, preheat) { a.refusal(it) }
            }
        }
    }

    private fun duration(m: Int): String = when {
        m < 60 -> tr("%d min", m)
        m % 60 == 0 -> tr("%d h", m / 60)
        else -> tr("%d h %02d", m / 60, m % 60)
    }

    private fun previewTime(now: Long, time: Long): String {
        val date = Calendar.getInstance()
        date.timeInMillis = now
        val today = date.get(Calendar.DAY_OF_YEAR)
        date.timeInMillis = time
        val text = format.format(Date(time))
        return if (date.get(Calendar.DAY_OF_YEAR) == today) text else tr("%s (demain)", text)
    }

    private fun render() {
        val plan = pending
        val left = if (plan == null) minutes * 60_000L else (plan.due - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        val now = System.currentTimeMillis()
        val start = now + left
        val end = start + spec.totalMs + if (preheat) Limits.MAX_MS_STEAM_PREHEAT else 0L
        val display = if (plan == null) duration(minutes) else Ui.clock(left)
        if (value.text.toString() != display) value.text = display
        val preview = tr("Départ à %s", previewTime(now, start)) + "   ·   " +
            tr("fin estimée vers %s", previewTime(now, end))
        if (timing.text.toString() != preview) timing.text = preview
        minus.visibility = if (plan == null) View.VISIBLE else View.INVISIBLE
        plus.visibility = minus.visibility
        Ui.setButtonEnabled(minus, minutes > 5)
        Ui.setButtonEnabled(plus, minutes < 540)
        shortcuts.visibility = if (plan == null) View.VISIBLE else View.GONE
        if (selected != minutes) {
            selected = minutes
            shortcuts.removeAllViews()
            for (m in listOf(30, 60, 120, 240, 540)) {
                shortcuts.addView(Ui.toggleChip(c, duration(m), minutes == m) {
                    if (pending == null) {
                        minutes = m
                        message = ""
                        render()
                    }
                }.apply { gravity = Gravity.CENTER }, Ui.lp(Ui.u(110), Ui.u(50), l = 5, r = 5))
            }
        }
        action.visibility = if (plan == null) View.VISIBLE else View.GONE
        stop.visibility = if (plan == null) View.GONE else View.VISIBLE
        val warning = if (plan == null) tr("Vérifiez le remplissage et le couvercle. Restez sur place pour surveiller le robot.")
            else tr("Départ automatique sous surveillance. Quitter cet écran annule le départ.")
        val food = if (minutes >= 60) tr("Ne laissez pas d’aliments périssables à température ambiante.") else ""
        val text = listOf(message, warning, food).filter { it.isNotEmpty() }.joinToString("\n")
        if (notice.text.toString() != text) notice.text = text
    }
}
