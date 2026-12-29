// T3 Code's own cases at 2fe9f932 (MIT, see NOTICE): packages/shared/src/changedFileKind.test.ts.
package dev.terncode.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FileKindsTest {
    @Test
    fun `each path is of its kind`() {
        val cases = listOf(
            "src/contest.py" to FileKind.Code,
            "test/fixtures/pr.json" to FileKind.Mocks,
            "src/MockTransport.ts" to FileKind.Mocks,
            "pnpm-lock.yaml" to FileKind.Generated,
            "convex/_generated/api.d.ts" to FileKind.Generated,
            "src/agent.eval.ts" to FileKind.Tests,
            "__mocks__/Button.stories.tsx" to FileKind.Mocks,
            "README.md" to FileKind.Docs,
            "LICENSE-APACHE-2.0" to FileKind.Docs,
            "scripts/license-check" to FileKind.Code,
            "Forms/Main.Designer.cs" to FileKind.Generated,
            "src/SVGTests.cpp" to FileKind.Code,
            "ut_host/SVGTests.cpp" to FileKind.Tests,
            "requirements/dev.txt" to FileKind.Code,
            ".pnp.cjs" to FileKind.Generated,
            "db/schema.rb" to FileKind.Generated,
            "vendor/github.com/spf13/cobra/command.go" to FileKind.Generated,
            "dist/app.min.mjs" to FileKind.Generated,
            "app/src/main/java/com/shop/PodSpec.java" to FileKind.Code,
            "src/FooSpec.scala" to FileKind.Tests,
            "docs/API_SPEC.md" to FileKind.Docs,
            ".kiro/specs/login/requirements.md" to FileKind.Docs,
            "app/src/androidTest/kotlin/A.kt" to FileKind.Tests,
            "Shop.Api.IntegrationTests/Setup.cs" to FileKind.Tests,
        )
        for ((path, kind) in cases) assertEquals(kind, FileKinds.of(path), path)
    }

    @Test
    fun `tests and their support are hidden together, a class named Latest is no test`() {
        assertTrue(FileKinds.isTest("app/src/test/kotlin/FooTest.kt"))
        assertTrue(FileKinds.isTest("src/__snapshots__/a.snap"))
        assertFalse(FileKinds.isTest("src/Latest.java"))
        assertFalse(FileKinds.isTest("src/Mockup.ts"))
    }
}
