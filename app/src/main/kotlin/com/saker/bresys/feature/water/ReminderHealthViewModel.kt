package com.saker.bresys.feature.water

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saker.bresys.core.data.ReminderLog
import com.saker.bresys.core.data.ReminderLogRepository
import com.saker.bresys.core.di.AppContainer
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Os tres diagnosticos de `docs/08-lembretes-e-miui.md`. A diferenca entre eles e
 * o que importa: "nao disparei" e "disparei e voce ignorou" tem solucao oposta.
 */
enum class HealthDiagnosis(val headline: String, val nextStep: String, val permissionRelated: Boolean) {
  KILLED_ALARM(
    headline = "O sistema matou o alarme.",
    nextStep = "Abra o diagnóstico de permissões e libere autostart e bateria sem restrições.",
    permissionRelated = true,
  ),
  DOZE_DELAY(
    headline = "O Doze está atrasando o disparo.",
    nextStep = "Revise a economia de bateria do app no diagnóstico de permissões.",
    permissionRelated = true,
  ),
  BAD_TIME(
    headline = "O lembrete dispara e você ignora.",
    nextStep = "Mude o horário ou o intervalo. Aqui não é problema de permissão.",
    permissionRelated = false,
  ),
}

data class HealthFinding(val diagnosis: HealthDiagnosis, val occurrences: Int, val detail: String)

data class ReminderHealthUiState(
  val slotsDue: Int = 0,
  val fired: Int = 0,
  val acted: Int = 0,
  val findings: List<HealthFinding> = emptyList(),
  val recoveredSlots: Int = 0,
) {
  /** Taxa de disparo dos ultimos sete dias. Zero slot vencido significa nada a julgar. */
  val fireRate: Float
    get() = if (slotsDue == 0) 0f else fired.toFloat() / slotsDue.toFloat()

  val hasData: Boolean
    get() = slotsDue > 0
}

class ReminderHealthViewModel(
  private val logs: ReminderLogRepository,
  private val clock: Clock,
  private val reminderId: String?,
) : ViewModel() {

  val uiState: StateFlow<ReminderHealthUiState> =
    logs
      .observeRecent(reminderId, WINDOW)
      .map { recent -> classify(recent, clock) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReminderHealthUiState())

  companion object {
    private val WINDOW: Duration = Duration.ofDays(7)

    /** Folga antes de chamar um slot de morto, porque alarme inexato chega atrasado por natureza. */
    val MISS_GRACE: Duration = Duration.ofMinutes(5)

    /** Acima disso o atraso deixa de ser imprecisao de alarme e passa a ser Doze. */
    val DOZE_THRESHOLD: Duration = Duration.ofMinutes(20)

    /** Abaixo disso nao ha disparo suficiente para acusar horario ruim. */
    const val MIN_FIRED_FOR_BAD_TIME = 3

    fun classify(logs: List<ReminderLog>, clock: Clock): ReminderHealthUiState {
      val now = clock.instant()
      val due = logs.filter { it.localAlarmExpected && it.scheduledAt.isBefore(now.minus(MISS_GRACE)) }
      val fired = due.filter { it.firedAt != null }
      val acted = fired.filter { it.actedAt != null }

      val missed = due.filter { it.firedAt == null }
      val delayed =
        fired.filter { log ->
          Duration.between(log.scheduledAt, log.firedAt).compareTo(DOZE_THRESHOLD) > 0
        }

      val findings = buildList {
        if (missed.isNotEmpty()) {
          add(
            HealthFinding(
              diagnosis = HealthDiagnosis.KILLED_ALARM,
              occurrences = missed.size,
              detail = "${missed.size} de ${due.size} horários passaram sem vibrar.",
            )
          )
        }
        if (delayed.isNotEmpty()) {
          val worst = delayed.maxOf { Duration.between(it.scheduledAt, it.firedAt).toMinutes() }
          add(
            HealthFinding(
              diagnosis = HealthDiagnosis.DOZE_DELAY,
              occurrences = delayed.size,
              detail = "${delayed.size} disparo(s) atrasaram, o pior em $worst minuto(s).",
            )
          )
        }
        if (fired.size >= MIN_FIRED_FOR_BAD_TIME && acted.isEmpty()) {
          add(
            HealthFinding(
              diagnosis = HealthDiagnosis.BAD_TIME,
              occurrences = fired.size,
              detail = "${fired.size} disparo(s) vibraram e nenhum virou registro.",
            )
          )
        }
      }

      return ReminderHealthUiState(
        slotsDue = due.size,
        fired = fired.size,
        acted = acted.size,
        findings = findings,
        recoveredSlots = logs.count { !it.localAlarmExpected },
      )
    }

    fun factory(container: AppContainer, reminderId: String?): ViewModelProvider.Factory = viewModelFactory {
      initializer { ReminderHealthViewModel(logs = container.reminderLogs, clock = container.clock, reminderId = reminderId) }
    }
  }
}
