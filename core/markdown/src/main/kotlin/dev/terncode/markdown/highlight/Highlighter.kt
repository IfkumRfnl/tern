package dev.terncode.markdown.highlight

import dev.terncode.markdown.CodeChunk
import dev.terncode.markdown.Limits

/** The languages and the names they go by in a fence: those of the first tier, then those that [Table] reads. */
enum class Language(internal val names: String, internal val create: () -> Lexer) {
    KOTLIN("kotlin kt kts", { CLike(Dialects.kotlin) }),
    SCRIPT("typescript ts tsx javascript js jsx mjs cjs mts cts angular-ts lit ts-tags tsrx", { CLike(Dialects.script) }),
    JSON("json jsonc json5 jsonl", ::Json),
    PYTHON("python py python3 pyi", ::Python),
    SHELL("shell sh bash zsh ksh shellscript shellsession", ::Shell),
    RUST("rust rs", { CLike(Dialects.rust) }),
    GO("go golang", { CLike(Dialects.go) }),
    C("c h cpp c++ cc cxx hpp hxx hh cu cuda cuh", { CLike(Dialects.c) }),
    JAVA("java", { CLike(Dialects.java) }),
    YAML("yaml yml", ::Yaml),
    TOML("toml", ::Toml),
    HTML("html htm xhtml xml svg xsd xsl xslt html-derivative angular-html vue vue-html svelte astro razor cshtml erb handlebars hbs mustache jinja jinja2 j2 liquid twig blade markdown md mdc mdx", ::Html),
    CSS("css scss less sass postcss qss", ::Css),
    SQL("sql psql postgres postgresql mysql sqlite plpgsql plsql", ::Sql),
    DIFF("diff patch git-commit git-rebase", ::Diff),
    CSHARP("csharp cs c# vala", { Table(Specs.csharp) }),
    OBJC("objc objcpp objective-c objective-cpp objectivec m mm", { Table(Specs.objc) }),
    SWIFT("swift", { Table(Specs.swift) }),
    DART("dart", { Table(Specs.dart) }),
    SCALA("scala sbt sc", { Table(Specs.scala) }),
    GROOVY("groovy gradle gsh gvy gy nextflow nextflow-groovy nf", { Table(Specs.groovy) }),
    PHP("php hack", { Table(Specs.php) }),
    PERL("perl pl pm", { Table(Specs.perl) }),
    RUBY("ruby rb crystal cr", { Table(Specs.ruby) }),
    ELIXIR("elixir ex exs", { Table(Specs.elixir) }),
    ERLANG("erlang erl hrl", { Table(Specs.erlang) }),
    ELM("elm", { Table(Specs.elm) }),
    HASKELL("haskell hs purescript", { Table(Specs.haskell) }),
    OCAML("ocaml ml mli", { Table(Specs.ocaml) }),
    FSHARP("fsharp fs f# fsi fsx", { Table(Specs.fsharp) }),
    CLOJURE("clojure clj cljc cljs edn", { Table(Specs.clojure) }),
    LISPS("lisp cl el elisp emacs-lisp lsp racket rkt scheme scm", { Table(Specs.lisps) }),
    LUA("lua luau", { Table(Specs.lua) }),
    R("r rscript", { Table(Specs.r) }),
    JULIA("julia jl", { Table(Specs.julia) }),
    NIM("nim", { Table(Specs.nim) }),
    ZIG("zig zon", { Table(Specs.zig) }),
    ODIN("odin", { Table(Specs.odin) }),
    D("d", { Table(Specs.d) }),
    V("v vlang", { Table(Specs.v) }),
    HAXE("haxe hx", { Table(Specs.haxe) }),
    SOLIDITY("solidity sol", { Table(Specs.solidity) }),
    GLSL("glsl comp frag geom vert", { Table(Specs.glsl) }),
    HLSL("hlsl shader shaderlab", { Table(Specs.hlsl) }),
    WGSL("wgsl", { Table(Specs.wgsl) }),
    SHADER("gdshader gdshaderinc godot-shader", { Table(Specs.shader) }),
    GDSCRIPT("gdscript gd", { Table(Specs.gdscript) }),
    APEX("apex", { Table(Specs.apex) }),
    C3("c3", { Table(Specs.c3) }),
    MOONBIT("moonbit mbt", { Table(Specs.moonbit) }),
    GLEAM("gleam", { Table(Specs.gleam) }),
    KDL("kdl", { Table(Specs.kdl) }),
    PROTO("proto protobuf thrift", { Table(Specs.proto) }),
    ROSMSG("rosmsg", { Table(Specs.rosmsg) }),
    PRISMA("prisma", { Table(Specs.prisma) }),
    GRAPHQL("graphql gql", { Table(Specs.graphql) }),
    JSONNET("jsonnet libsonnet", { Table(Specs.jsonnet) }),
    HCL("hcl terraform tf tfvars", { Table(Specs.hcl) }),
    BICEP("bicep", { Table(Specs.bicep) }),
    NIX("nix", { Table(Specs.nix) }),
    PUPPET("puppet", { Table(Specs.puppet) }),
    DOCKER("docker dockerfile containerfile", { Table(Specs.docker) }),
    MAKE("make makefile mk", { Table(Specs.make) }),
    JUST("just justfile", { Table(Specs.just) }),
    CMAKE("cmake", { Table(Specs.cmake) }),
    NGINX("nginx", { Table(Specs.nginx) }),
    APACHE("apache apacheconf htaccess", { Table(Specs.apache) }),
    INI("ini properties desktop systemd dotenv env gdresource godot-resource tres tscn editorconfig", { Table(Specs.ini) }),
    REG("reg", { Table(Specs.reg) }),
    CODEOWNERS("codeowners", { Table(Specs.codeowners) }),
    HTTP("http", { Table(Specs.http) }),
    FISH("fish", { Table(Specs.fish) }),
    BATCH("bat batch batchfile cmd dos", { Table(Specs.batch) }),
    POWERSHELL("powershell ps ps1 psd1 psm1 pwsh", { Table(Specs.powershell) }),
    AWK("awk", { Table(Specs.awk) }),
    TCL("tcl", { Table(Specs.tcl) }),
    VIM("vim viml vimscript", { Table(Specs.vim) }),
    FORTRAN("fortran f03 f08 f90 f95 fortran-free-form", { Table(Specs.fortran) }),
    FORTRAN_FIXED("f f77 for fortran-fixed-form", { Table(Specs.fortranFixed) }),
    ADA("ada adb ads", { Table(Specs.ada) }),
    PASCAL("pascal delphi dpk dpr lpr object-pascal objectpascal pas pp", { Table(Specs.pascal) }),
    COBOL("cobol cbl cob", { Table(Specs.cobol) }),
    ABAP("abap", { Table(Specs.abap) }),
    SAS("sas", { Table(Specs.sas) }),
    STATA("stata", { Table(Specs.stata) }),
    MATLAB("matlab octave", { Table(Specs.matlab) }),
    MATHEMATICA("mathematica wl wolfram", { Table(Specs.mathematica) }),
    GNUPLOT("gnuplot gp", { Table(Specs.gnuplot) }),
    PROLOG("prolog", { Table(Specs.prolog) }),
    COQ("coq rocq", { Table(Specs.coq) }),
    LEAN("lean lean4", { Table(Specs.lean) }),
    ASM("asm assembly mips mipsasm riscv s", { Table(Specs.asm) }),
    LLVM("llvm", { Table(Specs.llvm) }),
    WAT("wat wasm", { Table(Specs.wat) }),
    VERILOG("verilog sv svh system-verilog systemverilog", { Table(Specs.verilog) }),
    VHDL("vhdl vhd", { Table(Specs.vhdl) }),
    OPENSCAD("openscad scad", { Table(Specs.openscad) }),
    QML("qml", { Table(Specs.qml) }),
    DAX("dax", { Table(Specs.dax) }),
    POWERQUERY("powerquery pq", { Table(Specs.powerquery) }),
    CYPHER("cypher cql", { Table(Specs.cypher) }),
    SPARQL("sparql", { Table(Specs.sparql) }),
    TURTLE("turtle ttl", { Table(Specs.turtle) }),
    PROMQL("promql", { Table(Specs.promql) }),
    GROQ("groq", { Table(Specs.groq) }),
    CODEQL("codeql ql", { Table(Specs.codeql) }),
    GHERKIN("gherkin cucumber feature", { Table(Specs.gherkin) }),
    LATEX("latex tex", { Table(Specs.latex) }),
    BIBTEX("bibtex bib", { Table(Specs.bibtex) }),
    TYPST("typst typ", { Table(Specs.typst) }),
    RST("rst restructuredtext", { Table(Specs.rst) }),
    ASCIIDOC("asciidoc adoc", { Table(Specs.asciidoc) }),
    MERMAID("mermaid mmd", { Table(Specs.mermaid) }),
    PO("po pot potx", { Table(Specs.po) }),
    LOG("log", { Table(Specs.log) }),
    COFFEE("coffee coffeescript", { Table(Specs.coffee) }),
    APPLESCRIPT("applescript", { Table(Specs.applescript) }),
    PUG("pug jade", { Table(Specs.pug) }),
    HAML("haml", { Table(Specs.haml) }),
    STYL("stylus styl", { Table(Specs.styl) }),
    ;

    companion object {
        private val byName: Map<String, Language> = entries.flatMap { language -> language.names.split(' ').map { it to language } }.toMap()

        /** [name] in lower case, as in [dev.terncode.markdown.Fence.language]. Null: no colours. */
        fun of(name: String): Language? = byName[name]
    }
}

/**
 * Colours for chunks of code, one after the other: a chunk needs the state that the one before it ended with, 0 for
 * the first. Keeps the results of up to [capacity] characters of code, least recently used first out. May be called
 * from any thread, one at a time goes through.
 */
class Highlighter(private val capacity: Int = 1 shl 20) {
    private class Key(val language: Language, val state: Int, val text: String) {
        // The text's own hash is kept in the string. Equal hashes are told apart by the text.
        override fun hashCode() = (text.hashCode() * 31 + state) * 31 + language.ordinal
        override fun equals(other: Any?) = other is Key && language == other.language && state == other.state && text == other.text
    }

    private val cache = LinkedHashMap<Key, Highlight>(64, 0.75f, true)
    private var held = 0
    private val lexers = arrayOfNulls<Lexer>(Language.entries.size)
    private val runs = Runs()

    /** What is known already; does no work. */
    @Synchronized
    fun cached(language: Language, text: String, state: Int = 0): Highlight? = cache[Key(language, state, text)]

    /** [keep] false for the last chunk of a fence that is still being written: the next update makes it useless. */
    @Synchronized
    fun highlight(language: Language, text: String, state: Int = 0, keep: Boolean = true): Highlight {
        val key = Key(language, state, text)
        cache[key]?.let { return it }
        val result = compute(language, text, state)
        if (keep && text.length <= capacity) put(key, result)
        return result
    }

    fun highlight(language: Language, chunk: CodeChunk, state: Int): Highlight =
        highlight(language, chunk.text, state, keep = !chunk.part.last || chunk.part.complete)

    private fun put(key: Key, result: Highlight) {
        cache[key] = result
        held += key.text.length
        val oldest = cache.entries.iterator()
        while (held > capacity) {
            held -= oldest.next().key.text.length
            oldest.remove()
        }
    }

    private fun compute(language: Language, text: String, state: Int): Highlight {
        val lexer = lexers[language.ordinal] ?: language.create().also { lexers[language.ordinal] = it }
        runs.clear()
        val lines = lineCount(text)
        val starts = IntArray(lines)
        val firstRuns = IntArray(lines + 1)
        var now = state
        var from = 0
        for (line in 0 until lines) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            starts[line] = from
            firstRuns[line] = runs.count
            runs.line(from)
            // Colours do not help in a line that nobody can read, and each run costs a draw call.
            if (end - from <= Limits.HIGHLIGHT_LINE) now = lexer.line(text, from, end, now, runs) else runs.add(end, Token.PLAIN)
            from = end + 1
        }
        firstRuns[lines] = runs.count
        return Highlight(starts, firstRuns, runs.toArray(), now)
    }

    private fun lineCount(text: String): Int {
        var lines = 1
        for (at in text.indices) if (text[at] == '\n') lines++
        return lines
    }
}
