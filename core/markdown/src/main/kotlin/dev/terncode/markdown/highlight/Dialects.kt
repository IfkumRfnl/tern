package dev.terncode.markdown.highlight

import dev.terncode.markdown.highlight.Token.BOOLEAN
import dev.terncode.markdown.highlight.Token.CONSTANT
import dev.terncode.markdown.highlight.Token.KEYWORD
import dev.terncode.markdown.highlight.Token.OPERATOR
import dev.terncode.markdown.highlight.Token.SPECIAL
import dev.terncode.markdown.highlight.Token.TYPE

/** Word lists, from the languages' own references, in the groups of the official client's highlighter. */
internal object Dialects {
    val kotlin by lazy {
        Dialect(
            Dialect.Family.KOTLIN,
            Words(
                KEYWORD to "break class continue do else for fun if interface object package return throw try " +
                    "typealias typeof val var when while by catch constructor delegate dynamic finally get import init set where actual abstract " +
                    "annotation companion const crossinline data enum expect external final infix inline inner internal lateinit noinline open " +
                    "operator out override private protected public reified sealed suspend tailrec value vararg",
                TYPE to "Any Boolean Byte Char Double Float Int Long Nothing Short String Unit",
                OPERATOR to "as in is",
                SPECIAL to "this super",
                BOOLEAN to "true false",
                CONSTANT to "null",
            ),
        )
    }

    val java by lazy {
        Dialect(
            Dialect.Family.JAVA,
            Words(
                KEYWORD to "abstract assert break case catch class const continue default do else enum extends final finally for goto if implements import " +
                    "interface native package private protected public return static strictfp switch synchronized throw throws " +
                    "transient try volatile while var yield record sealed permits non-sealed when module requires exports",
                TYPE to "boolean byte char double float int long short void",
                OPERATOR to "new instanceof",
                SPECIAL to "this super",
                BOOLEAN to "true false",
                CONSTANT to "null",
            ),
        )
    }

    val script by lazy {
        Dialect(
            Dialect.Family.SCRIPT,
            Words(
                KEYWORD to "abstract as asserts async await break case catch class const continue debugger declare default delete do else enum export extends " +
                    "finally for from function get if implements import in infer instanceof interface is keyof let module namespace new of out override " +
                    "package private protected public readonly return satisfies set static switch throw try type typeof unique using var void " +
                    "while with yield accessor",
                TYPE to "any bigint boolean never number object string symbol unknown",
                SPECIAL to "this super",
                BOOLEAN to "true false",
                CONSTANT to "null undefined NaN Infinity",
            ),
        )
    }

    val rust by lazy {
        Dialect(
            Dialect.Family.RUST,
            Words(
                KEYWORD to "async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut pub ref return " +
                    "static struct super trait type unsafe use where while abstract become box do final macro override priv try typeof unsized virtual " +
                    "yield union macro_rules",
                TYPE to "bool char f32 f64 i8 i16 i32 i64 i128 isize str u8 u16 u32 u64 u128 usize String Vec Option Result Box",
                OPERATOR to "as",
                SPECIAL to "self Self",
                BOOLEAN to "true false",
            ),
        )
    }

    val go by lazy {
        Dialect(
            Dialect.Family.GO,
            Words(
                KEYWORD to "break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select " +
                    "struct switch type var",
                TYPE to "any bool byte comparable complex64 complex128 error float32 float64 int int8 int16 int32 int64 rune string uint uint8 uint16 uint32 " +
                    "uint64 uintptr",
                BOOLEAN to "true false",
                CONSTANT to "nil iota",
            ),
        )
    }

    val c by lazy {
        Dialect(
            Dialect.Family.C,
            Words(
                KEYWORD to "alignas alignof and asm break case catch class co_await co_return co_yield concept const consteval constexpr constinit " +
                    "const_cast continue decltype default delete do dynamic_cast else enum explicit export extern final for friend goto if import inline " +
                    "module mutable namespace new noexcept not operator or override private protected public register reinterpret_cast requires restrict " +
                    "return sizeof static static_assert static_cast struct switch template thread_local throw try typedef typeid typename union using " +
                    "virtual volatile while _Alignas _Alignof _Atomic _Generic _Noreturn _Static_assert",
                TYPE to "auto bool char char8_t char16_t char32_t double float int long short signed unsigned void wchar_t size_t ssize_t ptrdiff_t int8_t int16_t " +
                    "int32_t int64_t uint8_t uint16_t uint32_t uint64_t intptr_t uintptr_t FILE",
                SPECIAL to "this",
                BOOLEAN to "true false",
                CONSTANT to "NULL nullptr",
            ),
        )
    }
}
