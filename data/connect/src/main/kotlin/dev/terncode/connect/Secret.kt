package dev.terncode.connect

/** Text that must not be printed. Only [reveal] returns it; `toString` and string templates do not. */
class Secret(private val text: String) {
    init {
        require(text.isNotEmpty() && text.none { it == '\r' || it == '\n' }) { "empty or multi-line secret" }
    }

    fun reveal(): String = text

    override fun toString() = "[secret]"
    override fun equals(other: Any?) = other is Secret && other.text == text
    override fun hashCode() = text.hashCode()
}
