package app.toque.core.machine

import app.toque.core.i18n.tr
import app.toque.core.protocol.Operation
import app.toque.core.robot.RobotProfiles

/** Départ local à usage unique. Toutes les dates sont monotones, jamais des heures civiles. */
class DelayedStart(private val spec: JobSpec, minutes: Int, now: Long) {
    init { require(minutes in choices && eligible(spec)) }
    val due = now + minutes * 60_000L
    private var last = now
    private var ended = false

    enum class Result { WAIT, START, CANCEL }

    fun observe(s: Snapshot, now: Long): Result {
        if (ended) return Result.CANCEL
        val valid = now - last in 0..MAX_GAP && now <= due + GRACE && refusal(s) == null && eligible(spec)
        last = now
        if (valid && now < due) return Result.WAIT
        ended = true
        return if (valid) Result.START else Result.CANCEL
    }

    companion object {
        private val choices = (5..60 step 5).toList() + (75..120 step 15) + (150..540 step 30)
        fun adjust(minutes: Int, delta: Int): Int {
            val position = choices.indexOf(minutes)
            require(position >= 0)
            return choices[(position + delta).coerceIn(0, choices.lastIndex)]
        }

        // Le service republie au moins toutes les secondes même quand rien ne change.
        const val MAX_GAP = 2500L
        const val GRACE = 1500L

        fun eligible(spec: JobSpec): Boolean {
            val p = spec.phases.singleOrNull() ?: return false
            return RobotProfiles.active == RobotProfiles.MC_CONNECT &&
                (spec.kind == JobKind.STEAM || spec.kind == JobKind.MANUAL) &&
                !spec.cyclic && !spec.ferment && !spec.hotBlendConfirmed && !p.preheat &&
                p.setting.operation == Operation.STEAM && p.setting.speed == 0 && p.setting.heated &&
                p.setting.program == null && SafetyPolicy.checkJob(spec, null).isEmpty()
        }

        fun refusal(s: Snapshot): String? = when {
            !s.ready || !s.transportUp || s.standby || !s.hasSample || s.sampleAgeMs !in 0..800 ||
                s.boardErrorCode != 0 -> tr("Départ impossible, vérifiez la base")
            s.busy || s.waitingStop || s.motorOn || s.heaterOn || s.rpm != 0 ->
                tr("Un programme est déjà en cours")
            s.lidOpen || s.bowlRemoved -> tr("Remettez le bol et fermez le couvercle")
            else -> null
        }
    }
}
