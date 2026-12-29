package dev.terncode.protocol

import java.io.File

/** The child process of WarmupTest. */
fun main(args: Array<String>) = println(FirstDecode.run(args[0], File(args[1]).readText()))
