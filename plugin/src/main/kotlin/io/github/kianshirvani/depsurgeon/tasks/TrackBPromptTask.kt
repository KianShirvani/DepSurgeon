package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Task that generates a Track B prompt from the focused DepSurgeon report.
 *
 * Runs the build_track_b_prompt.py script to convert Track A's machine-readable
 * JSON into a structured markdown prompt for LLM consumption.
 */
abstract class TrackBPromptTask : DefaultTask() {

    @get:Internal
    abstract val focusedReport: RegularFileProperty

    @get:InputFile
    @get:Optional
    abstract val pinnedDependencies: RegularFileProperty

    @get:Input
    @get:Optional
    abstract val maxUsageLocations: Property<Int>

    @get:OutputFile
    abstract val promptOutput: RegularFileProperty

    init {
        description = "Generate Track B AI analysis prompt from Track A focused report"
        group = "DepSurgeon"

        // Default: show up to 5 usage locations per class
        maxUsageLocations.convention(5)
    }

    @TaskAction
    fun generatePrompt() {
        val reportFile = focusedReport.asFile.get()
        val outputFile = promptOutput.asFile.get()

        if (!reportFile.exists()) {
            logger.lifecycle("No Track A focused report found - this module has no JVM dependencies or duplicate class conflicts")
            logger.lifecycle("Skipping Track B prompt generation (nothing to analyze)")
            return
        }

        // Find the Python script and schema in plugin resources
        val scriptPath = findPythonScript("build_track_b_prompt.py")
        // Also ensure schema is extracted (Python script expects it in same directory)
        findPythonScript("track_b_schema.json")

        // Build command
        val command = mutableListOf(
            "python3",
            scriptPath.absolutePath,
            "--report", reportFile.absolutePath,
            "--output", outputFile.absolutePath,
            "--max-locations", maxUsageLocations.get().toString()
        )

        // Add pinned dependencies if provided
        if (pinnedDependencies.isPresent && pinnedDependencies.asFile.get().exists()) {
            command.add("--pinned")
            command.add(pinnedDependencies.asFile.get().absolutePath)
        }

        logger.lifecycle("Generating Track B prompt from: ${reportFile.name}")

        // Execute using ProcessBuilder (compatible with Gradle 9.x)
        val processBuilder = ProcessBuilder(command)
        processBuilder.directory(reportFile.parentFile) // Run in report directory
        processBuilder.redirectErrorStream(true)

        val process = processBuilder.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode != 0) {
            throw GradleException(
                "Track B prompt generation failed with exit code $exitCode\n" +
                "Command: ${command.joinToString(" ")}\n" +
                "Output:\n$output"
            )
        }

        // Log Python script output if any
        if (output.isNotBlank()) {
            logger.lifecycle(output)
        }

        logger.lifecycle("Track B prompt written to: ${outputFile.relativeTo(project.projectDir)}")
        logger.lifecycle("")
        logger.lifecycle("Next steps:")
        logger.lifecycle("  1. Review the prompt: ${outputFile.relativeTo(project.projectDir)}")
        logger.lifecycle("  2. Feed it to your LLM (Claude Code, Gemini CLI, ChatGPT, etc.)")
        logger.lifecycle("  3. Save the LLM's JSON output as track-b-analysis.json")
        logger.lifecycle("  4. Validate with: python3 plugin/src/main/resources/scripts/validate_track_b_output.py --input track-b-analysis.json")
    }

    private fun findPythonScript(scriptName: String): File {
        // Strategy 1: If running from source (development mode), use the source file
        val sourceScript = project.rootProject.file("plugin/src/main/resources/scripts/$scriptName")
        if (sourceScript.exists()) {
            logger.debug("Using source script: ${sourceScript.absolutePath}")
            return sourceScript
        }

        // Strategy 2: Extract from plugin JAR resources to temp cache directory
        val resourcePath = "/scripts/$scriptName"
        val inputStream = javaClass.getResourceAsStream(resourcePath)
            ?: throw GradleException(
                "Python script not found in plugin resources: $scriptName\n" +
                "Expected resource path: $resourcePath\n" +
                "This indicates the plugin was not built correctly or resources were not packaged."
            )

        // Cache in Gradle's build cache directory to avoid repeated extraction
        val cacheDir = project.rootProject.layout.buildDirectory.dir("depsurgeon-cache/scripts").get().asFile
        cacheDir.mkdirs()

        val cachedScript = cacheDir.resolve(scriptName)

        // Extract if not already cached
        if (!cachedScript.exists()) {
            logger.debug("Extracting script from plugin JAR to: ${cachedScript.absolutePath}")
            inputStream.use { input ->
                cachedScript.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            cachedScript.setExecutable(true)
        } else {
            logger.debug("Using cached script: ${cachedScript.absolutePath}")
        }

        return cachedScript
    }
}
