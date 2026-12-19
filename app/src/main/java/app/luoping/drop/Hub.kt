package app.luoping.drop

import java.util.concurrent.CopyOnWriteArrayList

object Hub {
    @Volatile var baseUrl: String? = null
    @Volatile var error: String? = null
    @Volatile var dlnaName: String? = null
    @Volatile var mainForeground: Boolean = false

    sealed class Event {
        data class Ready(val url: String) : Event()
        data class Failed(val message: String) : Event()
        data class Received(val file: InboxFile, val open: Boolean) : Event()
        data class DlnaReady(val deviceName: String) : Event()
        data class CastOpen(val uri: String, val title: String) : Event()
    }

    private val listeners = CopyOnWriteArrayList<(Event) -> Unit>()

    fun listen(fn: (Event) -> Unit) {
        listeners.add(fn)
    }

    fun unlisten(fn: (Event) -> Unit) {
        listeners.remove(fn)
    }

    fun emit(event: Event) {
        when (event) {
            is Event.Ready -> {
                baseUrl = event.url
                error = null
            }
            is Event.Failed -> {
                error = event.message
            }
            is Event.DlnaReady -> {
                dlnaName = event.deviceName
            }
            is Event.Received, is Event.CastOpen -> {}
        }
        listeners.forEach { it(event) }
    }
}
