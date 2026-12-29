package dev.terncode.cli

import dev.terncode.cli.gen.SnapshotGenerator
import dev.terncode.cli.gen.ThreadShape
import java.nio.file.Files
import java.nio.file.Path

object GenerateCommand : Command {
    override val name = "gen"
    override val usage = "<${ThreadShape.ALL.joinToString("|") { it.name }}|all> --out <folder>"

    override suspend fun run(context: Context, args: Args): Int {
        val wanted = args.at(0, "shape")
        val out = Path.of(args.option("out") ?: throw UsageException("missing --out"))
        val shapes = ThreadShape.ALL.filter { wanted == "all" || it.name == wanted }
        if (shapes.isEmpty()) throw UsageException("unknown shape $wanted")
        Files.createDirectories(out)
        for (shape in shapes) {
            val text = SnapshotGenerator(shape).generate().toString()
            Files.writeString(out.resolve("${shape.name}.json"), text)
            println("${shape.name}: ${utf8Size(text)} bytes, ${shape.items} items${if (shape.estimated) ", ESTIMATED shape" else ""}")
        }
        return 0
    }
}
