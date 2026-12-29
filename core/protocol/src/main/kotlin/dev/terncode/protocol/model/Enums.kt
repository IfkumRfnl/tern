package dev.terncode.protocol.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** An enum whose wire names this client may not all know. */
interface Wire { val wire: String }

/** Decodes unknown names to [unknown], so a newer server never fails a decode. */
abstract class TolerantEnum<E>(values: List<E>, private val unknown: E) : KSerializer<E> where E : Enum<E>, E : Wire {
    private val byName = values.associateBy { it.wire }
    override val descriptor = PrimitiveSerialDescriptor(unknown.javaClass.name, PrimitiveKind.STRING)
    fun of(wire: String): E = byName[wire] ?: unknown
    override fun deserialize(decoder: Decoder): E = of(decoder.decodeString())
    override fun serialize(encoder: Encoder, value: E) = encoder.encodeString(value.wire)
}

@Serializable(RunStatus.Codec::class)
enum class RunStatus(override val wire: String) : Wire {
    Preparing("preparing"), Queued("queued"), Starting("starting"), Running("running"), Waiting("waiting"),
    Completed("completed"), Interrupted("interrupted"), Failed("failed"), Cancelled("cancelled"), RolledBack("rolled_back"),
    Idle("idle"), Unknown("");
    object Codec : TolerantEnum<RunStatus>(entries, Unknown)
}

@Serializable(ItemStatus.Codec::class)
enum class ItemStatus(override val wire: String) : Wire {
    Idle("idle"), Pending("pending"), Running("running"), Waiting("waiting"), Completed("completed"),
    Interrupted("interrupted"), Failed("failed"), Cancelled("cancelled"), Unknown("");
    object Codec : TolerantEnum<ItemStatus>(entries, Unknown)
}

@Serializable(RequestStatus.Codec::class)
enum class RequestStatus(override val wire: String) : Wire {
    Pending("pending"), Resolved("resolved"), Cancelled("cancelled"), Expired("expired"), Unknown("");
    object Codec : TolerantEnum<RequestStatus>(entries, Unknown)
}

@Serializable(Role.Codec::class)
enum class Role(override val wire: String) : Wire {
    User("user"), Assistant("assistant"), System("system"), Unknown("");
    object Codec : TolerantEnum<Role>(entries, Unknown)
}

@Serializable(Visibility.Codec::class)
enum class Visibility(override val wire: String) : Wire {
    Local("local"), Inherited("inherited"), Synthetic("synthetic"), Unknown("");
    object Codec : TolerantEnum<Visibility>(entries, Unknown)
}

@Serializable(RuntimeMode.Codec::class)
enum class RuntimeMode(override val wire: String) : Wire {
    ApprovalRequired("approval-required"), AutoAcceptEdits("auto-accept-edits"), Auto("auto"), FullAccess("full-access"), Unknown("");
    object Codec : TolerantEnum<RuntimeMode>(entries, Unknown)
}
