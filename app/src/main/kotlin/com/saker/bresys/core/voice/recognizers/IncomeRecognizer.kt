package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.Recognizer

object IncomeRecognizer : Recognizer {

  override val type = EventType.INCOME

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? =
    MoneyIntent.recognize(type, Triggers.INCOME, text, ctx)
}
