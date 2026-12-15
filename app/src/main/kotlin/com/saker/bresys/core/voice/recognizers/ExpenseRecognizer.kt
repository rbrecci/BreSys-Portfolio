package com.saker.bresys.core.voice.recognizers

import com.saker.bresys.core.events.EventType
import com.saker.bresys.core.voice.NormalizedText
import com.saker.bresys.core.voice.ParseContext
import com.saker.bresys.core.voice.ParsedEvent
import com.saker.bresys.core.voice.Recognizer

object ExpenseRecognizer : Recognizer {

  override val type = EventType.EXPENSE

  override fun recognize(text: NormalizedText, ctx: ParseContext): ParsedEvent? =
    MoneyIntent.recognize(type, Triggers.EXPENSE, text, ctx)
}
