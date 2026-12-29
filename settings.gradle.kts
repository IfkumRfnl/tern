pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { google(); mavenCentral() }
}
rootProject.name = "tern-code"
include(":app", ":benchmark")
include(":core:protocol", ":cli")
include(":data:connect")
include(":data:push")
include(":core:testing", ":core:sync")
// The folder is not design/: that one holds the prototype.
include(":design")
project(":design").projectDir = file("design-system")
include(":feature:inbox")
include(":feature:composer")
include(":feature:thread")
include(":data:net", ":data:store", ":data:store:android")
include(":core:markdown", ":core:diff", ":core:calls")
include(":data:keys", ":feature:account", ":feature:review")
include(":data:account")
include(":feature:cards")
include(":feature:usage")
include(":feature:settings")
include(":feature:prose")
include(":feature:pulls")
include(":feature:files")
include(":feature:git")
include(":feature:projects")
include(":feature:terminal")
include(":feature:tasks")
include(":feature:issues")
include(":feature:workflows")
include(":feature:voice")
include(":feature:camera")
include(":feature:browser")
include(":feature:render")
include(":feature:devices")
