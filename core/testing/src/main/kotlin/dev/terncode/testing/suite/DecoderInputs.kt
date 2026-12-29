package dev.terncode.testing.suite

/** Values only: what a hostile or broken peer may put into JSON. Nothing here knows how it is read. */
object DecoderInputs {
    /** Right JSON. Inside a field nobody knows it must change nothing. */
    val strangeButValid: Map<String, String> = mapOf(
        "a number beyond double" to "1e999", "a negative one" to "-1e999", "a number too small" to "1e-999", "thirty digits" to "123456789012345678901234567890",
        "a long fraction" to "0." + "1".repeat(5_000), "ten thousand digits" to "9".repeat(10_000), "minus zero" to "-0", "an exponent with a plus" to "1E+2",
        "half a character" to "\"\\ud800\"", "the other half" to "\"\\udc00\"", "halves the wrong way round" to "\"\\udc00\\ud800\"", "half a character as a key" to "{\"\\ud83d\":1}",
        "half a character as it is" to "\"\uD800\"", "a NUL" to "\"\\u0000\"", "every escape" to "\"\\b\\f\\n\\r\\t\\/\\\\\\\"\"", "a key twice" to "{\"a\":1,\"a\":2}",
        "a long string" to "\"${"x".repeat(1_000_000)}\"", "many keys" to (1..5_000).joinToString(",", "{", "}") { "\"k$it\":$it" }, "spaces" to " \n\t\r{ \"a\" :\n[ ] } ",
    )

    /** Right JSON too, but a reader may refuse it. */
    val deep: Map<String, String> = listOf(100, 1_000, 10_000, 200_000).flatMap { depth ->
        listOf(
            "$depth lists" to "[".repeat(depth) + "]".repeat(depth),
            "$depth objects" to "{\"a\":".repeat(depth) + "1" + "}".repeat(depth),
        )
    }.toMap()

    /** No JSON. A value that has one of these anywhere cannot be read; a reader that skips over it must not fall over later. */
    val badScalars: List<String> = listOf(
        "tru", "TRUE", "nul", "undefined", "NaN", "Infinity", "-Infinity", "-", "+1", "01", "-01", "1.", ".5", "1e", "1e+", "1.e5", "0x10", "1_000", "--1", "1-1", "'a'", "a",
        "\"\\x\"", "\"\\u12\"", "\"\\u12G4\"", "\"a\nb\"", "\"\u0001\"", "\"open", "1 2", "\"a\" \"b\"", "[1,]", "[,1]", "{\"a\":1,}", "{a:1}", "{\"a\"}", "{\"a\" 1}", "[1", "]", "}",
        "\uFEFF1", "/*c*/1", "\\u0031", "\uD800",
    )

    /** None of these is a sequence: T3 has `NonNegativeInt`, which is a safe integer. */
    val badSequences: List<String> = listOf(
        "1.5", "0.1", "1e999", "-1e999", "-1", "\"9\"", "\"\"", "null", "true", "{}", "[]", "[9]", "99999999999999999999", "9223372036854775808", "1e30", "123456.5e-1", "9007199254740992.5",
    )

    /** In place of one row of a shell snapshot. `ID` is the id of the row that was there. */
    val badShellRows: List<String> = listOf(
        "null", "7", "\"row\"", "[]", "{}", "true", """{"id":null}""", """{"id":7,"title":"x"}""", """{"id":"ID"}""", """{"id":"ID","projectId":{},"title":[]}""",
        """{"title":"no id","projectId":"project-gen"}""", """{"id":"ID","projectId":"project-gen","title":7,"updatedAt":1e999}""", """{"id":"ID","title":"\ud800","createdAt":{}}""",
    )
}
