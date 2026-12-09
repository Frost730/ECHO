package com.echo.offlinecommunications.core.diagnostics

import com.echo.offlinecommunications.domain.DiagnosticEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque

class DiagnosticsLogger(private val maxEvents: Int = 200) {
    private val eventsLock = Any()
    private val buffer = ArrayDeque<DiagnosticEvent>(maxEvents)
    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    fun log(category: String, message: String, isError: Boolean = false) {
        val event = DiagnosticEvent(
            timestampMs = System.currentTimeMillis(),
            category = category,
            message = message,
            isError = isError
        )
        synchronized(eventsLock) {
            if (buffer.size >= maxEvents) {
                buffer.removeFirst()
            }
            buffer.addLast(event)
            _events.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(eventsLock) {
            buffer.clear()
            _events.value = emptyList()
        }
    }
}
