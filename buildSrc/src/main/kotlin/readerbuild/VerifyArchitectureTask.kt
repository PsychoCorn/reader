package readerbuild

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.tasks.TaskAction
import java.io.File

private data class ArchitectureRule(
    val allowedProjects: Set<String>,
    val forbiddenModulePrefixes: List<String>,
    val forbiddenImports: List<String>,
    val allowTestingImport: Boolean = false,
    val checkNoFormatBranches: Boolean = false,
    val allowRenderingImplementations: Boolean = false,
)

/**
 * Автоматический шлюз направлений зависимостей этапа 1.
 *
 * Проверяет объявления main-зависимостей и импорты main-исходников.
 * Тестовые конфигурации намеренно не входят в правило: тестам оболочки
 * разрешено подключать :testing:rendering.
 */
abstract class VerifyArchitectureTask : DefaultTask() {
    @TaskAction
    fun verify() {
        val engineModules = listOf("androidx.pdf", "org.readium", "androidx.webkit")
        val engineAndComposeModules = engineModules + "androidx.compose"
        val architectureRules = mapOf(
            ":core:design" to ArchitectureRule(
                allowedProjects = emptySet(),
                forbiddenModulePrefixes = engineModules,
                forbiddenImports = listOf(
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":rendering:api" to ArchitectureRule(
                allowedProjects = emptySet(),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":core:library" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = engineAndComposeModules + "androidx.sqlite",
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "android.database.",
                    "androidx.sqlite.",
                    "android.content.",
                    "android.net.",
                    "io.requery.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.platform.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":testing:rendering" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowTestingImport = true,
            ),
            ":feature:reader" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":core:design", ":core:library"),
                forbiddenModulePrefixes = engineModules,
                forbiddenImports = listOf(
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.requery.",
                    "androidx.sqlite.",
                    "android.database.",
                    "io.github.psychocorn.reader.platform.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.app.",
                ),
                checkNoFormatBranches = true,
            ),
            ":feature:library" to ArchitectureRule(
                allowedProjects = setOf(":core:library", ":core:design"),
                forbiddenModulePrefixes = engineModules + listOf("io.requery", "androidx.sqlite"),
                forbiddenImports = listOf(
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.requery.",
                    "androidx.sqlite.",
                    "android.database.",
                    "android.content.",
                    "android.net.",
                    "android.provider.",
                    "java.io.File",
                    "java.nio.file.",
                    "io.github.psychocorn.reader.platform.",
                    "io.github.psychocorn.reader.core.library.platform",
                    "io.github.psychocorn.reader.testing.",
                ),
            ),
            ":platform:library" to ArchitectureRule(
                allowedProjects = setOf(
                    ":core:library", ":rendering:api", ":platform:documents",
                ),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                    "io.github.psychocorn.reader.app.",
                ),
                allowRenderingImplementations = false,
            ),
            ":platform:documents" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":rendering:webflow" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = listOf("androidx.compose", "androidx.pdf", "org.readium"),
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                    "io.github.psychocorn.reader.rendering.docx.",
                    "io.github.psychocorn.reader.rendering.fb2.",
                    "io.github.psychocorn.reader.rendering.html.",
                    "io.github.psychocorn.reader.rendering.txt.",
                ),
                allowRenderingImplementations = true,
            ),
            ":rendering:pdf" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = listOf("androidx.compose", "org.readium", "androidx.webkit"),
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":rendering:epub" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api"),
                forbiddenModulePrefixes = listOf("androidx.compose", "androidx.pdf", "androidx.webkit"),
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
            ),
            ":rendering:docx" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":rendering:webflow"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowRenderingImplementations = true,
            ),
            ":rendering:fb2" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":rendering:webflow"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowRenderingImplementations = true,
            ),
            ":rendering:html" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":rendering:webflow"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowRenderingImplementations = true,
            ),
            ":rendering:txt" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":rendering:webflow"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowRenderingImplementations = true,
            ),
            ":rendering:markdown" to ArchitectureRule(
                allowedProjects = setOf(":rendering:api", ":rendering:webflow"),
                forbiddenModulePrefixes = engineAndComposeModules,
                forbiddenImports = listOf(
                    "androidx.compose.",
                    "androidx.pdf.",
                    "org.readium.",
                    "android.webkit.",
                    "androidx.webkit.",
                    "io.github.psychocorn.reader.testing.",
                    "io.github.psychocorn.reader.feature.",
                ),
                allowRenderingImplementations = true,
            ),
        )
        val mainConfigurations = setOf(
            "api", "implementation", "compileOnly", "runtimeOnly",
            "debugApi", "debugImplementation", "debugCompileOnly", "debugRuntimeOnly",
            "releaseApi", "releaseImplementation", "releaseCompileOnly", "releaseRuntimeOnly",
        )
        val violations = mutableListOf<String>()
        val rootDir = project.rootDir

        for ((modulePath, rule) in architectureRules) {
            val module = project.rootProject.project(modulePath)

            for (configuration in module.configurations.filter { it.name in mainConfigurations }) {
                for (dependency in configuration.dependencies) {
                    if (dependency is ProjectDependency) {
                        if (dependency.path !in rule.allowedProjects) {
                            violations += "$modulePath: запрещённая main-зависимость ${configuration.name} -> ${dependency.path}"
                        }
                    } else {
                        val group = dependency.group.orEmpty()
                        val name = dependency.name
                        if (isForbiddenModule(group, name, rule.forbiddenModulePrefixes)) {
                            violations += "$modulePath: запрещённая main-зависимость ${configuration.name} -> $group:$name"
                        }
                    }
                }
            }

            val sourceRoot = File(module.projectDir, "src/main/kotlin")
            if (sourceRoot.exists()) {
                sourceRoot.walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .forEach { file ->
                        checkSourceFile(file, rootDir, modulePath, rule, violations)
                    }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Нарушены границы зависимостей этапа 1:\n" +
                    violations.joinToString("\n") { " - $it" },
            )
        }
        project.logger.lifecycle(
            "verifyArchitecture: проверены границы core:design, rendering:*, testing:rendering, platform:*, feature:library, feature:reader; нарушений нет",
        )
    }

    private fun checkSourceFile(
        file: File,
        rootDir: File,
        modulePath: String,
        rule: ArchitectureRule,
        violations: MutableList<String>,
    ) {
        val text = file.readText()
        val relative = file.relativeTo(rootDir).invariantSeparatorsPath
        val imports = Regex("""^\s*import\s+([\w.]+)""", RegexOption.MULTILINE)
            .findAll(text)
            .map { it.groupValues[1] }
            .toList()
        for (imported in imports) {
            if (rule.forbiddenImports.any { imported.startsWith(it) }) {
                violations += "$relative: запрещённый импорт $imported"
            }
            if (!rule.allowTestingImport && imported.startsWith("io.github.psychocorn.reader.testing.")) {
                violations += "$relative: main-код не должен импортировать testing"
            }
            if (imported.startsWith("io.github.psychocorn.reader.rendering.") &&
                !imported.startsWith("io.github.psychocorn.reader.rendering.api.") &&
                !rule.allowRenderingImplementations
            ) {
                violations += "$modulePath: $relative импортирует реализацию движка $imported"
            }
        }
        if (rule.checkNoFormatBranches) {
            if (Regex("""\bDocumentFormat\b""").containsMatchIn(text)) {
                violations += "$relative: оболочка не должна знать DocumentFormat"
            }
            val branch = Regex(
                """\b(?:when|if)\s*\([^)]*\b(?:format|engineId)\b""",
                RegexOption.DOT_MATCHES_ALL,
            )
            if (branch.containsMatchIn(text)) {
                violations += "$relative: найдена ветвь по формату или engineId"
            }
        }
    }

    private fun isForbiddenModule(group: String, name: String, prefixes: List<String>): Boolean =
        prefixes.any { prefix ->
            group == prefix || group.startsWith("$prefix.") || "$group:$name".startsWith(prefix)
        }
}
