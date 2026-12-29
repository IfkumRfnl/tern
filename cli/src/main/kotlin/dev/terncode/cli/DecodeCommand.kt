package dev.terncode.cli

import dev.terncode.protocol.decode.SealedUnionDecoder
import dev.terncode.protocol.decode.TypeFirstDecoder
import dev.terncode.protocol.model.ThreadStreamItem
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Times one decoder in a fresh process, so that its first decode is a cold one whatever the other decoder costs. */
object DecodeCommand : Command {
    override val name = "decode"
    override val usage = "<snapshot.json> --decoder sealed|typeFirst [--n 400]"

    override suspend fun run(context: Context, args: Args): Int {
        val decoder = when (val which = args.option("decoder")) {
            "sealed" -> SealedUnionDecoder
            "typeFirst" -> TypeFirstDecoder
            else -> throw UsageException("unknown decoder $which")
        }
        val text = Files.readString(Path.of(args.at(0, "file")))
        val n = args.option("n")?.toInt() ?: 400
        var rows = 0
        val all = LongArray(n) {
            val start = System.nanoTime()
            rows = (decoder.decode(text) as ThreadStreamItem.Snapshot).snapshot.projection.visibleTurnItems.size
            System.nanoTime() - start
        }
        val warm = all.copyOfRange(n / 2, n).apply { sort() }
        fun ms(nanos: Long) = Math.round(nanos / 10_000.0) / 100.0
        println(buildJsonObject {
            put("decoder", args.option("decoder")); put("bytes", utf8Size(text)); put("rows", rows); put("firstMs", ms(all[0]))
            put("tenthMs", ms(all[9])); put("warmP50Ms", ms(warm[warm.size / 2])); put("warmP90Ms", ms(warm[warm.size * 9 / 10]))
        })
        return 0
    }
}
