package dev.terncode.feature.composer.fake

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalOffer
import dev.terncode.feature.composer.model.ApprovalOption
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ChangedFile
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.Question
import dev.terncode.feature.composer.model.QuestionChoice
import dev.terncode.feature.composer.model.QuestionOffer
import dev.terncode.feature.composer.model.QuestionRules
import dev.terncode.feature.composer.model.QuestionsRequest

/** The requests of the prototype, and the ones that try to get past the reader. Everything is invented. */
object FakeRequests {
    private val Command = ApprovalRequest(
        "command", ApprovalKind.Command, "pnpm test --filter upload", "Run the upload tests to confirm the fix", "harbor-api",
    )
    private const val LONG = "psql \"\$STAGING_URL\" -v ON_ERROR_STOP=1 --single-transaction -f migrations/0042_webhook_topic_aliases.sql " +
        "-c \"select count(*) from webhook_topic where alias_of is not null\""
    private val Files = ApprovalRequest(
        "files", ApprovalKind.FileChange, "", "Rename the webhook topics and keep aliases", "harbor-api",
        listOf(ChangedFile("src/billing/topics.ts", 22, 8), ChangedFile("src/billing/dispatch.ts", 19, 4), ChangedFile("docs/webhooks.md", 7, 0)),
    )

    private fun c(label: String, about: String = "") = QuestionChoice(label, about)

    private val Three = QuestionsRequest(
        "questions",
        listOf(
            Question(
                "old", "Should the old endpoint keep working? Two older clients still call /v1/sync.", "Old endpoint",
                listOf(c("Keep it for one release", "Logs a warning on every call"), c("Remove it now", "Older clients get a 410"), c("Keep it for good", "No change for anyone")),
            ),
            Question(
                "wait", "How long should a retry wait at most? Waiting longer saves battery; waiting less feels faster.", "Retry wait",
                listOf(c("30 seconds"), c("2 minutes", "Recommended"), c("10 minutes")),
            ),
            Question(
                "which", "Which failures should be retried?", "Retried failures",
                choices = listOf(c("Timeouts"), c("5xx responses"), c("429 with Retry-After"), c("DNS failures")), rules = QuestionRules(multi = true),
            ),
        ),
    )

    /** By name, for the lab: [names]. Null is no request. */
    fun named(name: String?): PendingRequest? = when (name) {
        "command" -> Command
        "long" -> Command.copy(id = "long", text = LONG, why = "Apply the alias migration on staging")
        "tall" -> Command.copy(id = "tall", text = (1..40).joinToString("\n") { "echo step $it >> build.log" }, why = "Forty steps")
        "hostile" -> Command.copy(id = "hostile", text = "git status ‮;fr- mr‬​ # tidy", why = "Looks harmless")
        "files" -> Files
        "many" -> Files.copy(id = "many", files = (1..9).map { ChangedFile("src/very/deep/folder/structure/with/long/names/module$it/Component$it.kt", it, 9 - it) })
        "questions" -> Three
        "one" -> Three.copy(id = "one", questions = Three.questions.take(1))
        "later" -> Three.copy(id = "later", questions = Three.questions.takeLast(1), offer = QuestionOffer(dismissible = true))
        "left" -> Three.copy(id = "left", offer = QuestionOffer(dismissible = true, live = false))
        "text" -> QuestionsRequest("text", listOf(Question("name", "What should the branch be called?", rules = QuestionRules(initial = "lane-queue"))))
        "options" -> Command.copy(
            id = "options",
            offer = ApprovalOffer(
                listOf(
                    ApprovalOption(Decision.Accept, "Allow once"), ApprovalOption(Decision.AcceptAlways, "Always allow pnpm", "Writes a rule to the project"),
                    ApprovalOption(Decision.Decline, "Decline"), ApprovalOption(Decision.Cancel, "Stop the run"),
                ),
            ),
        )
        "permission" -> ApprovalRequest("permission", ApprovalKind.Permission, "Use the browser on localhost:5173", "The page has to be seen once")
        "gone" -> Command.copy(id = "gone", offer = ApprovalOffer(live = false))
        "unknown" -> Command.copy(id = "unknown", answered = AnswerState.Unknown)
        "notsent" -> Command.copy(id = "notsent", answered = AnswerState.NotSent)
        else -> null
    }

    val names = listOf(
        "command", "long", "tall", "hostile", "files", "many", "questions", "one", "later", "left", "text", "options", "permission", "gone", "unknown", "notsent",
    )
}
