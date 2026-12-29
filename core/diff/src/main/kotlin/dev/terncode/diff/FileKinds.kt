// What a changed file is, by its path alone: T3 Code packages/shared/src/changedFileKind.ts at 93274810b (MIT, see NOTICE).
package dev.terncode.diff

enum class FileKind { Code, Tests, Mocks, Generated, Docs }

@Suppress("ktlint", "MaxLineLength")
object FileKinds {
    private val GENERATED_FILES = setOf(
        ".pnp.cjs", ".pnp.js", ".pnp.loader.mjs", ".terraform.lock.hcl", "buf.lock", "bun.lock", "bun.lockb", "cargo.lock", "chart.lock", "composer.lock", "deno.lock",
        "flake.lock", "gemfile.lock", "gems.locked", "generated-uniwind-default-theme-variables.json", "generated-uniwind-theme-names.json", "generated-uniwind-themes.css",
        "go.sum", "go.work.sum", "gradle.lockfile", "gradlew", "gradlew.bat", "lint-baseline.xml", "mise.lock", "mix.lock", "module.bazel.lock", "mvnw", "mvnw.cmd",
        "next-env.d.ts", "npm-shrinkwrap.json", "package-lock.json", "package.resolved", "packages.lock.json", "pdm.lock", "pipfile.lock", "pixi.lock", "pnpm-lock.yaml",
        "podfile.lock", "poetry.lock", "pubspec.lock", "uniwind-types.d.ts", "uv.lock", "verification-metadata.xml", "worker-configuration.d.ts", "yarn.lock",
    )
    private val GENERATED_DIRS = setOf(
        "__generated__", "_generated", "generated",
    )
    private val MOCK_DIRS = setOf(
        "__fixtures__", "__image_snapshots__", "__mocks__", "__screenshots__", "__snapshots__", "fakes", "fixture", "fixtures", "mock", "mocks", "stubs", "testdata",
        "testfixtures",
    )
    private val TEST_DIRS = setOf(
        "__tests__", "__test__", "cypress", "e2e", "evals", "test", "tests",
    )
    private val SPEC_DIRS = setOf(
        "spec", "specs",
    )

    private val UNITY_META_PATH = Regex("""(^|/)(Assets|Packages)/.+\.meta$""")
    /** Yarn downloads itself here; `.yarn/patches` holds edits people make. */
    private val YARN_DOWNLOAD_PATH = Regex("""(^|/)\.yarn/(?:(?:releases|plugins)/.+\.[cm]?js|sdks/.+)$""")
    private val GENERATED_NAME = Regex("""(^zz_generated\.|^models_gen\.go$|\.generated\.|\.gen\.|\.(g|freezed)\.dart$|\.designer\.(cs|vb)$|\.g(\.i)?\.cs$|\.pb\.((gw|validate)\.)?go$|\.connect\.go$|_easyjson\.go$|\.sql\.go$|_templ\.go$|\.twirp\.go$|_generated\.(go|h|rs|swift|dart)$|\.(pb|grpc)\.swift$|\.pb(grpc|enum|json|server)?\.dart$|_pb2(_grpc)?\.pyi?$|_pb\.(js|ts|d\.ts|rb)$|\.pb-c\.[ch]$|\.pb\.(cc|h)$|\.tsbuildinfo$|\.min\.([cm]?js|css)$|\.([cm]?js|jsx|d\.[cm]?ts|css)\.map$)""", RegexOption.IGNORE_CASE)
    /** The schema state that Entity Framework, Drizzle Kit and Rails write beside a migration. */
    private val MIGRATION_SNAPSHOT_PATH = Regex("""ContextModelSnapshot\.cs$|(^|/)meta/(?:\d{4,}_snapshot|_journal)\.json$|(^|/)\d{14}_[^/]+/snapshot\.json$|(^|/)db/(?:\w+_)?(?:schema\.rb|structure\.sql)$""")
    private val ROOM_SCHEMA_PATH = Regex("""(^|/)schemas/\w+(?:\.\w+)+/\d+\.json$""")
    private val SQLX_QUERY_PATH = Regex("""(^|/)\.sqlx/query-[\da-f]+\.json$""")
    /** People write the ones in `sorbet/rbi/shims`. */
    private val TAPIOCA_RBI_PATH = Regex("""(^|/)sorbet/rbi/(?:gems|dsl|annotations)/.+\.rbi$""")
    /** Only `.go`: `vendor/acme.ui/` can hold product code in another language. */
    private val GO_VENDOR_PATH = Regex("""(^|/)vendor/(?:modules\.txt$|[a-z\d.-]+\.[a-z]+/.+\.go$)""")
    private val MOCK_NAME = Regex("""(\.snap$|\.(mocks?|fixtures?|stubs?|fakes?)\.[^.]+$|_(mocks?|fakes?)\.go$)""", RegexOption.IGNORE_CASE)
    /** Case-sensitive: `Order.Approved.cs` is a C# partial class. */
    private val DOTNET_SNAPSHOT_NAME = Regex("""\.(approved|verified)\.(cs|csv|html|json|md|sql|txt|xml|ya?ml)$""")
    /** Case-sensitive after the prefix: `MockClock.ts` is a mock, `Mockup.ts` is not. */
    private val MOCK_PREFIX = Regex("""^([Mm]ocks?|[Ff]ixtures?|[Ss]tubs?|[Ff]akes?)([-_.A-Z]|$)""")
    private val JS_TEST_SUPPORT = Regex("""(?:(?:^|[._-])test[-_]?fixtures?|\.testkit)\.(?:[cm]?[jt]s|[jt]sx)$""", RegexOption.IGNORE_CASE)
    private val JS_CAMEL_TEST_FIXTURE = Regex("""TestFixtures?\.(?:[cm]?[jt]s|[jt]sx)$""")
    private val PLAYWRIGHT_SNAPSHOT_DIR = Regex("""\.(?:test|spec)\.[cm]?[jt]sx?-snapshots$""")
    /** `API_SPEC.md` is a specification, `user_spec.rb` is a test. */
    private val TEST_NAME = Regex("""(\.(test|spec|e2e|eval|stories)\.[^.]+$|\.(test|spec)-d\.[cm]?[jt]sx?$|\.(cy|story)\.[cm]?[jt]sx?$|_tests?\.[^.]+$|_spec\.(?!(mdx?|markdown|rst|adoc|txt)$)[^.]+$|^test_.+\.py$|^tests\.(py|rs)$|\.tftest\.(hcl|json)$|^conftest\.py$|^(vitest|jest)\.setup\.[^.]+$|^setupTests\.[cm]?[jt]sx?$|\.bats$|\.feature$|\.robot$|\.tests\.ps1$)""", RegexOption.IGNORE_CASE)
    /** Case-sensitive: `FooTest.java` is a test class, `Latest.java` is not. `NativeFooSpec.mm` is a module interface. */
    private val CLASS_TEST_NAME = Regex("""Tests?\.(java|kt|kts|scala|groovy|cs|fs|vb|php|swift|mm?)$""")
    private val CLASS_SPEC_NAME = Regex("""Spec\.(java|kt|kts|scala|groovy|cs|fs|vb|php|swift|m)$""")
    private val CPP_FILE = Regex("""\.(cc|cpp|cxx|mm|h|hpp)$""", RegexOption.IGNORE_CASE)
    private val CPP_UNITTEST_NAME = Regex("""_unittests?\.[^.]+$""", RegexOption.IGNORE_CASE)
    /** `SVGTests.cpp` can be product code: a C++ class name counts only inside a folder such as `ut_host`. */
    private val CPP_CLASS_TEST_NAME = Regex("""Tests?\.(cc|cpp|cxx)$""")
    private val CPP_CLASS_TEST_DIR = Regex("""^(ut|ft|unittests|localtests)_""")
    private val STANDALONE_JS_TEST = Regex("""^(test|spec)\.([cm]?[jt]s|[jt]sx)$""", RegexOption.IGNORE_CASE)
    private val PERL_TEST_PATH = Regex("""(^|/)x?t/(?:.+/)?[^/]+\.t$""")
    private val GRADLE_TEST_PATH = Regex("""(^|/)src/[a-z]\w*Test/(?:(?:assets|groovy|java|kotlin|res|resources|scala)/|AndroidManifest\.xml$)""")
    /** Rails keeps the code that writes integration tests in `generators/`. */
    private val INTEGRATION_TEST_PATH = Regex("""^(?:(?!generators/)[^/]+/)*(?:e2e-tests|integration[-_]tests?)/""", RegexOption.IGNORE_CASE)
    /** `.kiro/specs/login/requirements.md` is a specification. */
    private val SPEC_DOC_NAME = Regex("""\.(mdx?|markdown|rst|adoc)$""", RegexOption.IGNORE_CASE)
    /** Product code, where `PodSpec.java` or a `spec` package is a specification. */
    private val JVM_MAIN_SOURCE = Regex("""(^|/)src/(?:main|[a-z]\w*Main)/(?:java|kotlin)/.+\.(?:java|kts?)$""")
    private val DOTNET_TEST_DIR = Regex("""\.(?:[A-Z][A-Za-z0-9]*)?Tests?$""")
    private val XCODE_TEST_PATH = Regex("""[^/]Tests/.*\.(?:swift|mm?|h|plist)$""")
    private val DOCS_NAME = Regex("""^(?:readme|changelog|contributing|authors|contributors|license|licence|copying|notice)$|\.(md|mdx|markdown|rst|adoc|txt)$""", RegexOption.IGNORE_CASE)
    /** Case-sensitive: `license-check` is a script. */
    private val LICENSE_VARIANT_NAME = Regex("""^(?:LICEN[SC]E|Licen[sc]e|COPYING)[-_][\w-]+(?:\.\d+)*$""")
    /** Plain-text files that tools read as config or input, not prose. */
    private val NOT_DOCS_NAME = Regex("""^(requirements.*|(dev|test)-requirements|constraints.*|CMakeLists|meson_options|conanfile|baseline-prof|robots|llms)\.txt$""", RegexOption.IGNORE_CASE)
    private val REQUIREMENTS_PATH = Regex("""(^|/)requirements/[^/]+\.txt$""", RegexOption.IGNORE_CASE)

    /** Paths come from git, where `/` is the only separator. */
    fun of(path: String): FileKind {
        val segments = path.split('/')
        val name = segments.last()
        val folders = segments.dropLast(1)
        val dirs = folders.map { it.lowercase() }
        fun inDir(set: Set<String>) = dirs.any { it in set }
        infix fun String.fits(pattern: Regex) = pattern.containsMatchIn(this)
        return when {
            name.lowercase() in GENERATED_FILES || name fits GENERATED_NAME || name == "wire_gen.go" || path fits YARN_DOWNLOAD_PATH || inDir(GENERATED_DIRS) || path fits TAPIOCA_RBI_PATH -> FileKind.Generated
            name fits MOCK_NAME || name fits DOTNET_SNAPSHOT_NAME || name fits MOCK_PREFIX || name fits JS_TEST_SUPPORT || name fits JS_CAMEL_TEST_FIXTURE || dirs.any { it fits PLAYWRIGHT_SNAPSHOT_DIR } || inDir(MOCK_DIRS) -> FileKind.Mocks
            name fits TEST_NAME || name fits CLASS_TEST_NAME || name fits STANDALONE_JS_TEST || inDir(TEST_DIRS) || isSpec(path, name, inDir(SPEC_DIRS)) || folders.any { it fits DOTNET_TEST_DIR } ||
                path fits PERL_TEST_PATH || path fits GRADLE_TEST_PATH || path fits XCODE_TEST_PATH || isCppTest(name, dirs) -> FileKind.Tests
            // After mocks and tests, so a snapshot in a fixture folder stays test support.
            path fits GO_VENDOR_PATH || path fits MIGRATION_SNAPSHOT_PATH || path fits ROOM_SCHEMA_PATH || path fits SQLX_QUERY_PATH -> FileKind.Generated
            (name fits DOCS_NAME || name fits LICENSE_VARIANT_NAME) && !(name fits NOT_DOCS_NAME) && !(path fits REQUIREMENTS_PATH) -> FileKind.Docs
            path fits UNITY_META_PATH -> FileKind.Generated
            // After docs, so prose in these folders stays visible when tests are hidden.
            path fits INTEGRATION_TEST_PATH -> FileKind.Tests
            else -> FileKind.Code
        }
    }

    private fun isSpec(path: String, name: String, inSpecs: Boolean) = !JVM_MAIN_SOURCE.containsMatchIn(path) && (CLASS_SPEC_NAME.containsMatchIn(name) || inSpecs && !SPEC_DOC_NAME.containsMatchIn(name))

    private fun isCppTest(name: String, dirs: List<String>): Boolean = CPP_FILE.containsMatchIn(name) &&
        (CPP_UNITTEST_NAME.containsMatchIn(name) || "unittests" in dirs || CPP_CLASS_TEST_NAME.containsMatchIn(name) && dirs.any { CPP_CLASS_TEST_DIR.containsMatchIn(it) })

    /** T3's `isTestChangedFile`: tests and what supports them. */
    fun isTest(path: String): Boolean = of(path).let { it == FileKind.Tests || it == FileKind.Mocks }
}
