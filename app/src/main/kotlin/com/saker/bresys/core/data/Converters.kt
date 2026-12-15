package com.saker.bresys.core.data

import androidx.room.TypeConverter
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * Json unico da camada de dados. `encodeDefaults` fica ligado porque o payload da
 * fila vai para o Postgres, onde campo ausente e campo nao enviado, e nao campo
 * com o default do Kotlin.
 */
internal val dataJson: Json = Json {
  encodeDefaults = true
  ignoreUnknownKeys = true
}

/**
 * Forma serializavel da agenda. Existe porque `ReminderSchedule` e contrato do
 * nucleo e nao pode ganhar anotacao, e porque as chaves aqui sao as mesmas do
 * `schedule` jsonb do Postgres.
 */
@Serializable
private data class ScheduleJson(
  val everyMinutes: Int? = null,
  val from: String,
  val to: String,
  val atTimes: List<String> = emptyList(),
)

@Serializable
private data class SilentWindowJson(val from: String, val to: String)

/** Agenda em TEXT, delegando para a forma serializavel acima. */
object ScheduleSerializer : KSerializer<ReminderSchedule> {
  override val descriptor: SerialDescriptor = ScheduleJson.serializer().descriptor

  override fun serialize(encoder: Encoder, value: ReminderSchedule) {
    encoder.encodeSerializableValue(
      ScheduleJson.serializer(),
      ScheduleJson(
        everyMinutes = value.everyMinutes,
        from = value.from.toString(),
        to = value.to.toString(),
        atTimes = value.atTimes.map { it.toString() },
      ),
    )
  }

  override fun deserialize(decoder: Decoder): ReminderSchedule {
    val raw = decoder.decodeSerializableValue(ScheduleJson.serializer())
    return ReminderSchedule(
      everyMinutes = raw.everyMinutes,
      from = LocalTime.parse(raw.from),
      to = LocalTime.parse(raw.to),
      atTimes = raw.atTimes.map(LocalTime::parse),
    )
  }
}

object SilentWindowSerializer : KSerializer<SilentWindow> {
  override val descriptor: SerialDescriptor = SilentWindowJson.serializer().descriptor

  override fun serialize(encoder: Encoder, value: SilentWindow) {
    encoder.encodeSerializableValue(
      SilentWindowJson.serializer(),
      SilentWindowJson(from = value.from.toString(), to = value.to.toString()),
    )
  }

  override fun deserialize(decoder: Decoder): SilentWindow {
    val raw = decoder.decodeSerializableValue(SilentWindowJson.serializer())
    return SilentWindow(from = LocalTime.parse(raw.from), to = LocalTime.parse(raw.to))
  }
}

/**
 * Tempo vira epoch millis em INTEGER, para comparacao e ordenacao acontecerem no
 * SQLite sem depender de formato de texto. Lista, mapa e objeto viram TEXT com
 * kotlinx-serialization.
 */
class Converters {
  @TypeConverter
  fun instantToMillis(value: Instant?): Long? = value?.toEpochMilli()

  @TypeConverter
  fun millisToInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)

  @TypeConverter
  fun localDateToText(value: LocalDate?): String? = value?.toString()

  @TypeConverter
  fun textToLocalDate(value: String?): LocalDate? = value?.let(LocalDate::parse)

  @TypeConverter
  fun stringListToJson(value: List<String>?): String? = value?.let(dataJson::encodeToString)

  @TypeConverter
  fun jsonToStringList(value: String?): List<String>? = value?.let(dataJson::decodeFromString)

  @TypeConverter
  fun longListToJson(value: List<Long>?): String? = value?.let(dataJson::encodeToString)

  @TypeConverter
  fun jsonToLongList(value: String?): List<Long>? = value?.let(dataJson::decodeFromString)

  @TypeConverter
  fun stringMapToJson(value: Map<String, String>?): String? = value?.let(dataJson::encodeToString)

  @TypeConverter
  fun jsonToStringMap(value: String?): Map<String, String>? = value?.let(dataJson::decodeFromString)

  @TypeConverter
  fun scheduleToJson(value: ReminderSchedule?): String? =
    value?.let { dataJson.encodeToString(ScheduleSerializer, it) }

  @TypeConverter
  fun jsonToSchedule(value: String?): ReminderSchedule? =
    value?.let { dataJson.decodeFromString(ScheduleSerializer, it) }

  @TypeConverter
  fun silentWindowsToJson(value: List<SilentWindow>?): String? =
    value?.let { dataJson.encodeToString(ListSerializer(SilentWindowSerializer), it) }

  @TypeConverter
  fun jsonToSilentWindows(value: String?): List<SilentWindow>? =
    value?.let { dataJson.decodeFromString(ListSerializer(SilentWindowSerializer), it) }
}
