// The cases of `commandDisplayText` are ported from T3 Code packages/client-runtime/src/work-log/commandLabel.test.ts at
// 2fe9f932 (MIT, see NOTICE); the others state the rules of commandLabel.ts that those cases do not reach.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.CommandLabel
import dev.terncode.feature.thread.model.commandText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CommandLabelTest {
    private fun shows(input: String, expected: String) = assertEquals(expected, CommandLabel.display(input), input)

    @Test
    fun `shell option terminators`() {
        shows("bash -eo pipefail -c \"printf ok\"", "printf ok")
    }

    @Test
    fun `a redacted command whose quoting is intact is unwrapped`() {
        shows(
            "/bin/zsh -lc 'curl -H \"Authorization: Bearer [REDACTED_SECRET]\" https://example.com'",
            "curl -H \"Authorization: Bearer [REDACTED_SECRET]\" https://example.com",
        )
    }

    @Test
    fun `Windows shell wrappers`() {
        shows("\"C:\\Program Files\\PowerShell\\7\\pwsh.exe\" -Command \"Get-Date -Format 'yyyy-MM-dd HH:mm:ss'\"", "Get-Date -Format 'yyyy-MM-dd HH:mm:ss'")
        shows("cmd.exe /c \"npm test\"", "npm test")
    }

    @Test
    fun `PowerShell takes prefixes of its parameters and skips its flags and values`() {
        shows("powershell -NoP -exec bypass -c \"git status\"", "git status")
        shows("powershell.exe -NoProfile -Command Get-ChildItem", "Get-ChildItem")
        shows("pwsh -NoLogo -NonInteractive -WorkingDirectory C:\\repo -Command \"dir\"", "dir")
        shows("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe -Command \"ls\"", "ls")
    }

    @Test
    fun `calls that are not just a wrapper around a script are kept`() {
        shows("pwsh -Version 7 -Command x", "pwsh -Version 7 -Command x")
        shows("pwsh -File run.ps1", "pwsh -File run.ps1")
        shows("bash -c 'echo \$0' name", "bash -c 'echo \$0' name")
        shows("bash run.sh", "bash run.sh")
        shows("zsh script.sh -c 'git status'", "zsh script.sh -c 'git status'")
        shows("bash -lc 'a' && b", "bash -lc 'a' && b")
        shows("bash -lc 'a'>out.txt", "bash -lc 'a'>out.txt")
        shows("bash -lc 'unclosed", "bash -lc 'unclosed")
    }

    @Test
    fun `quoting inside the script survives`() {
        shows("/bin/bash -lc \"echo \\\"hi\\\" && ls\"", "echo \"hi\" && ls")
        shows("bash -lc 'git log --format=\"%h %s\" | head'", "git log --format=\"%h %s\" | head")
        shows("bash -lc \"echo \$(date +%s)\"", "echo \$(date +%s)")
    }

    @Test
    fun `a backslash at a line end joins the lines`() {
        shows("bash -lc \\\n 'ls -la'", "ls -la")
    }

    @Test
    fun `control characters show as their pictures`() {
        shows("printf '\u001b[31mred'", "printf '␛[31mred'")
        assertEquals("a\tb\r\n␡", CommandLabel.visible("a\tb\r\n\u007f"))
    }

    @Test
    fun `the row's label is one line`() {
        assertEquals("pnpm test", commandText("/bin/bash -lc 'pnpm test'"))
        assertEquals("Get-Content a.txt | Select-Object -First 5", commandText("\"C:\\Program Files\\PowerShell\\7\\pwsh.exe\" -Command \"Get-Content a.txt |\n  Select-Object -First 5\""))
    }
}
