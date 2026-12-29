package dev.terncode.protocol.json

import dev.terncode.protocol.model.ShellStreamItem
import dev.terncode.protocol.model.ShellUnknown
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UnknownItem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule

/** The decoder settings of plan 2.7: typed subsets, unknown keys and union members tolerated. */
object ProtocolJson {
    val turnItems: Json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "type"
        serializersModule = SerializersModule {
            polymorphicDefaultDeserializer(TurnItem::class) { UnknownItem.serializer() }
        }
    }

    val shell: Json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "kind"
        serializersModule = SerializersModule {
            polymorphicDefaultDeserializer(ShellStreamItem::class) { ShellUnknown.serializer() }
        }
    }

    /** For concrete serializers picked by hand: `type` is just an unknown key. */
    @OptIn(ExperimentalSerializationApi::class)
    val plain: Json = Json {
        ignoreUnknownKeys = true
        classDiscriminatorMode = ClassDiscriminatorMode.NONE
    }

    fun shellItem(text: String): ShellStreamItem = shell.decodeFromString(ShellStreamItem.serializer(), text)
}
