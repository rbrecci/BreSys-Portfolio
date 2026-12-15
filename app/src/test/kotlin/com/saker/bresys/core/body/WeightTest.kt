package com.saker.bresys.core.body

import com.saker.bresys.core.data.APP_ZONE
import com.saker.bresys.core.events.Event
import com.saker.bresys.core.events.EventSource
import com.saker.bresys.core.events.EventStatus
import com.saker.bresys.core.events.EventType
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WeightTest {
  private val today = LocalDate.of(2026, 10, 20)
  private val now = Instant.parse("2026-10-21T02:30:00Z")

  @Test
  fun `aceita ponto virgula e espacos e normaliza medidas para texto decimal`() {
    val result = validateWeight(WeightInput(" 70,25 ", " 082.500 ", "94,75", "100"))

    assertTrue(result.isValid)
    assertEquals(70.25, result.weightKg!!, 0.0)
    assertEquals(mapOf("waist_cm" to "82.5", "hip_cm" to "94.75", "chest_cm" to "100"), result.measurements)
  }

  @Test
  fun `cada campo pode ser a unica entrada preenchida`() {
    listOf(
      WeightInput(weightKg = "70"),
      WeightInput(waistCm = "82"),
      WeightInput(hipCm = "94"),
      WeightInput(chestCm = "100"),
    ).forEach { assertTrue(validateWeight(it).isValid) }
  }

  @Test
  fun `conjunto vazio ou so com espacos nao e valido`() {
    listOf(WeightInput(), WeightInput(" ", "\t", " ", "\n")).forEach { input ->
      val result = validateWeight(input)
      assertFalse(result.isValid)
      assertEquals("Informe pelo menos um peso ou uma medida.", result.error)
      assertThrows(IllegalArgumentException::class.java) { weightEvent(input, now, now, "new") }
    }
  }

  @Test
  fun `entrada invalida em qualquer campo bloqueia todo o evento`() {
    val invalid = listOf(
      "0", "0,0", "-1", "+1", "NaN", "Infinity", "-Infinity", "1e2", "1E2",
      "peso", "70 kg", "1.2.3", "1,2.3", ".5", "5.", "1 000", "1/2", "1\n2",
      "9".repeat(400), "0." + "0".repeat(400) + "1",
    )
    invalid.forEach { value ->
      val fields = mapOf(
        "weight_kg" to WeightInput(weightKg = value, waistCm = "82"),
        "waist_cm" to WeightInput(weightKg = "70", waistCm = value),
        "hip_cm" to WeightInput(weightKg = "70", hipCm = value),
        "chest_cm" to WeightInput(weightKg = "70", chestCm = value),
      )
      fields.forEach { (key, input) ->
        val result = validateWeight(input)
        assertFalse("$key: $value", result.isValid)
        assertTrue("$key: $value", key in result.fieldErrors)
        assertThrows(IllegalArgumentException::class.java) { weightEvent(input, now, now, "new") }
      }
    }
  }

  @Test
  fun `criacao usa contrato manual confirmado sem chave diaria`() {
    val at = instant(19)
    val event = weightEvent(WeightInput(weightKg = "70,5", waistCm = "82,5"), at, now, "new")

    assertEquals("new", event.id)
    assertEquals(EventType.WEIGHT, event.type)
    assertEquals(EventSource.MANUAL, event.source)
    assertEquals(EventStatus.CONFIRMED, event.status)
    assertEquals("Peso e medidas", event.title)
    assertEquals(70.5, event.quantity!!, 0.0)
    assertEquals("kg", event.unit)
    assertEquals(mapOf("waist_cm" to "82.5"), event.metadata)
    assertEquals(at, event.occurredAt)
    assertEquals(now, event.createdAt)
    assertEquals(now, event.updatedAt)
    assertNull(event.amountCents)
    assertNull(event.dedupeKey)
    assertNull(event.rawText)
    assertNull(event.confidence)
  }

  @Test
  fun `so medidas cria evento sem quantidade nem unidade`() {
    val event = weightEvent(WeightInput(waistCm = "82"), now, now, "new")
    assertNull(event.quantity)
    assertNull(event.unit)
    assertEquals(mapOf("waist_cm" to "82"), event.metadata)
  }

  @Test
  fun `edicao preserva identidade auditoria e metadata desconhecida e limpa campos conhecidos`() {
    val original = weight(19, 70.0).copy(
      source = EventSource.VOICE,
      status = EventStatus.PENDING,
      title = "Registro ditado",
      tags = listOf("corpo"),
      rawText = "peso setenta",
      confidence = 0.9,
      externalId = "external",
      dedupeKey = "legacy",
      metadata = mapOf("waist_cm" to "82", "hip_cm" to "95", "chest_cm" to "100", "custom" to "keep"),
    )
    val edited = weightEvent(WeightInput(waistCm = "83,5"), now, now, "ignored", original)

    assertEquals(
      original.copy(
        occurredAt = now,
        quantity = null,
        unit = null,
        metadata = mapOf("waist_cm" to "83.5", "custom" to "keep"),
        updatedAt = now,
      ),
      edited,
    )
  }

  @Test
  fun `adicionar peso na edicao define kg sem perder medidas informadas`() {
    val original = weight(19, null).copy(unit = "lb", metadata = mapOf("waist_cm" to "82"))
    val edited = weightEvent(WeightInput(weightKg = "70", waistCm = "82"), original.occurredAt, now, "ignored", original)
    assertEquals(70.0, edited.quantity!!, 0.0)
    assertEquals("kg", edited.unit)
    assertEquals(mapOf("waist_cm" to "82"), edited.metadata)
    assertThrows(IllegalArgumentException::class.java) {
      weightEvent(WeightInput(weightKg = "70"), now, now, "new", original.copy(type = EventType.MEAL))
    }
  }

  @Test
  fun `sem eventos nao inventa peso medida media ou variacao`() {
    val summary = projectWeight(emptyList(), now)
    assertNull(summary.latestWeight)
    assertTrue(summary.latestMeasurements.isEmpty())
    assertTrue(summary.series.isEmpty())
    assertEquals(WeightAverage(null, 0), summary.currentAverage)
    assertEquals(WeightAverage(null, 0), summary.previousAverage)
    assertNull(summary.weeklyChangeKg)
  }

  @Test
  fun `ultimo peso nao expira nem e substituido por evento so de medidas`() {
    val old = weight(1, 70.0).copy(occurredAt = Instant.parse("2020-01-01T15:00:00Z"))
    val measures = weight(20, null).copy(metadata = mapOf("waist_cm" to "82.5"))
    val summary = projectWeight(listOf(measures, old), now)

    assertEquals(old, summary.latestWeight)
    assertEquals(82.5, summary.latestMeasurements.getValue("waist_cm").valueCm, 0.0)
    assertEquals(measures, summary.latestMeasurements.getValue("waist_cm").event)
    assertEquals(WeightAverage(null, 0), summary.currentAverage)
  }

  @Test
  fun `so medidas nao produz serie de peso`() {
    val summary = projectWeight(listOf(weight(20, null).copy(metadata = mapOf("hip_cm" to "95"))), now)
    assertNull(summary.latestWeight)
    assertTrue(summary.series.isEmpty())
    assertEquals(95.0, summary.latestMeasurements.getValue("hip_cm").valueCm, 0.0)
    assertEquals(WeightAverage(null, 0), summary.currentAverage)
    assertNull(summary.weeklyChangeKg)
  }

  @Test
  fun `ignora pendente descartado outro tipo e futuro inclusive no mesmo dia`() {
    val valid = weight(14, 70.0).copy(metadata = mapOf("waist_cm" to "82"))
    val ignored = listOf(
      weight(20, 90.0).copy(status = EventStatus.PENDING),
      weight(20, 90.0).copy(status = EventStatus.DISMISSED),
      weight(20, 90.0).copy(type = EventType.MEAL),
      weight(20, 90.0).copy(occurredAt = now.plusSeconds(1)),
      weight(21, 90.0),
    ).map { it.copy(metadata = mapOf("waist_cm" to "100")) }

    assertEquals(projectWeight(listOf(valid), now), projectWeight(ignored + valid, now))
  }

  @Test
  fun `quantidade invalida ou unidade diferente nao vira peso`() {
    val valid = weight(14, 70.0)
    val invalid = listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
      .map { weight(20, it) } + listOf(
        weight(20, 150.0).copy(unit = "lb"),
        weight(20, 70.0).copy(unit = null),
      )

    assertEquals(projectWeight(listOf(valid), now), projectWeight(invalid + valid, now))
  }

  @Test
  fun `cada medida busca sua ultima leitura valida sem depender do peso`() {
    val old = weight(14, 70.0).copy(metadata = mapOf("waist_cm" to "82", "hip_cm" to "94", "chest_cm" to "100"))
    val newer = weight(16, null).copy(metadata = mapOf("waist_cm" to "83", "hip_cm" to "ilegivel"))
    val latest = weight(20, 150.0).copy(unit = "lb", metadata = mapOf("chest_cm" to "101"))
    val summary = projectWeight(listOf(newer, latest, old), now)

    assertEquals(old, summary.latestWeight)
    assertEquals(MeasurementReading(83.0, newer), summary.latestMeasurements["waist_cm"])
    assertEquals(MeasurementReading(94.0, old), summary.latestMeasurements["hip_cm"])
    assertEquals(MeasurementReading(101.0, latest), summary.latestMeasurements["chest_cm"])
  }

  @Test
  fun `metadata conhecida ilegivel e ignorada apenas na projecao`() {
    val invalid = listOf("ilegivel", "0", "-1", "NaN", "Infinity", "1e2", "82 cm", "82,5")
    invalid.forEach { value ->
      val event = weight(20, 69.0).copy(metadata = mapOf("waist_cm" to value, "custom" to "keep"))
      val summary = projectWeight(listOf(event), now)
      assertTrue(summary.latestMeasurements.isEmpty())
      assertEquals(event, summary.latestWeight)
      assertEquals(value, event.metadata["waist_cm"])
      assertEquals("keep", event.metadata["custom"])
    }
  }

  @Test
  fun `empate de instante usa updatedAt e depois id independentemente da ordem`() {
    val early = weight(20, 70.0).copy(id = "z", updatedAt = now.minusSeconds(1))
    val a = weight(20, 69.0).copy(id = "a", updatedAt = now, metadata = mapOf("waist_cm" to "82"))
    val b = a.copy(id = "b", quantity = 68.0, metadata = mapOf("waist_cm" to "83"))

    listOf(listOf(b, early, a), listOf(a, early, b)).forEach { events ->
      val summary = projectWeight(events, now)
      assertEquals(b, summary.latestWeight)
      assertEquals(68.0, summary.series.single().weightKg, 0.0)
      assertEquals(MeasurementReading(83.0, b), summary.latestMeasurements["waist_cm"])
    }
  }

  @Test
  fun `instante da pesagem prevalece sobre atualizacao posterior da pesagem antiga`() {
    val earlier = weight(20, 70.0).copy(updatedAt = now, metadata = mapOf("waist_cm" to "82"))
    val laterAt = instant(20).plusSeconds(3600)
    val later = weight(20, 69.0).copy(
      id = "later",
      occurredAt = laterAt,
      createdAt = laterAt,
      updatedAt = laterAt,
      metadata = mapOf("waist_cm" to "83"),
    )
    val summary = projectWeight(listOf(later, earlier), now)

    assertEquals(later, summary.latestWeight)
    assertEquals(69.0, summary.series.single().weightKg, 0.0)
    assertEquals(MeasurementReading(83.0, later), summary.latestMeasurements["waist_cm"])
  }

  @Test
  fun `exemplo do plano com dias 14 16 e 20 da 70 kg e tres amostras`() {
    val summary = projectWeight(listOf(weight(20, 69.0), weight(14, 70.0), weight(16, 71.0)), now)
    assertEquals(70.0, summary.currentAverage.weightKg!!, 1e-4)
    assertEquals(3, summary.currentAverage.samples)
    assertEquals(listOf(14, 16, 20), summary.series.map { it.date.dayOfMonth })
    assertEquals(70.5, summary.series[1].average.weightKg!!, 1e-4)
    assertEquals(2, summary.series[1].average.samples)
    assertNull(summary.weeklyChangeKg)
  }

  @Test
  fun `ultima pesagem diaria da 69 virgula 6667 e variacao de menos 1 virgula 3333`() {
    val latest = weight(20, 68.0).copy(id = "later", occurredAt = instant(20).plusSeconds(3600))
    val summary = projectWeight(
      listOf(weight(7, 71.0), weight(13, 71.0), weight(14, 70.0), weight(16, 71.0), latest, weight(20, 69.0)),
      now,
    )

    assertEquals(latest, summary.latestWeight)
    assertEquals(69.6666666667, summary.currentAverage.weightKg!!, 1e-4)
    assertEquals(3, summary.currentAverage.samples)
    assertEquals(71.0, summary.previousAverage.weightKg!!, 1e-4)
    assertEquals(2, summary.previousAverage.samples)
    assertEquals(-1.3333333333, summary.weeklyChangeKg!!, 1e-4)
    assertEquals(5, summary.series.size)
    assertEquals(68.0, summary.series.last().weightKg, 0.0)
    assertTrue(summary.currentAverage.weightKg!! != 69.67)
  }

  @Test
  fun `janela atual inclui dia 14 e exclui dia 13 sem completar dias vazios`() {
    val summary = projectWeight(listOf(weight(13, 100.0), weight(14, 70.0)), now)
    assertEquals(70.0, summary.currentAverage.weightKg!!, 1e-4)
    assertEquals(1, summary.currentAverage.samples)
    assertEquals(100.0, summary.previousAverage.weightKg!!, 1e-4)
    assertEquals(-30.0, summary.weeklyChangeKg!!, 1e-4)
    assertEquals(2, summary.series.size)
  }

  @Test
  fun `janela anterior inclui dia 7 exclui dia 6 e serie usa janela de cada data`() {
    val summary = projectWeight(
      listOf(weight(20, 66.0), weight(6, 90.0), weight(14, 68.0), weight(7, 72.0), weight(13, 70.0)),
      now,
    )

    assertEquals(71.0, summary.previousAverage.weightKg!!, 1e-4)
    assertEquals(2, summary.previousAverage.samples)
    assertEquals(67.0, summary.currentAverage.weightKg!!, 1e-4)
    assertEquals(2, summary.currentAverage.samples)
    assertEquals(-4.0, summary.weeklyChangeKg!!, 1e-4)
    assertEquals(listOf(6, 7, 13, 14, 20), summary.series.map { it.date.dayOfMonth })
    val averages = listOf(90.0, 81.0, 71.0, 69.0, 67.0)
    summary.series.zip(averages).forEach { (point, average) ->
      assertEquals(average, point.average.weightKg!!, 1e-4)
    }
    assertEquals(listOf(1, 2, 2, 2, 2), summary.series.map { it.average.samples })
  }

  @Test
  fun `media anterior sem amostra atual nao produz variacao`() {
    val summary = projectWeight(listOf(weight(13, 71.0)), now)
    assertEquals(WeightAverage(null, 0), summary.currentAverage)
    assertEquals(71.0, summary.previousAverage.weightKg!!, 1e-4)
    assertNull(summary.weeklyChangeKg)
  }

  @Test
  fun `virada de UTC ainda pertence ao dia 20 em Sao Paulo e agora e inclusivo`() {
    val late = weight(20, 68.0).copy(id = "late", occurredAt = now)
    val summary = projectWeight(listOf(weight(20, 69.0), late), now)
    assertEquals(late, summary.latestWeight)
    assertEquals(today, summary.series.single().date)
    assertEquals(68.0, summary.currentAverage.weightKg!!, 1e-4)
    assertEquals(1, summary.currentAverage.samples)
  }

  private fun instant(day: Int): Instant = today.withDayOfMonth(day).atTime(12, 0).atZone(APP_ZONE).toInstant()

  private fun weight(day: Int, kg: Double?): Event = Event(
    id = "weight-$day",
    occurredAt = instant(day),
    type = EventType.WEIGHT,
    source = EventSource.MANUAL,
    quantity = kg,
    unit = if (kg == null) null else "kg",
  )
}
