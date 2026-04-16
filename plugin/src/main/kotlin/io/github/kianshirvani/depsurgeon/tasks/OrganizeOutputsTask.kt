package io.github.kianshirvani.depsurgeon.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Organizes upstream plugin outputs into a clean directory structure.
 *
 * This task runs after all upstream plugins (OWASP, CycloneDX, dependency-analysis)
 * and reorganizes their outputs into:
 *
 * build/reports/depsurgeon/supporting-data/
 *   ├── dependency-analysis/  (autonomousapps plugin outputs)
 *   ├── sbom/                  (CycloneDX outputs)
 *   └── security/              (OWASP outputs)
 *
 * This keeps the main depsurgeon/ directory clean with only:
 *   - depsurgeon-focused-report.json (primary output)
 *   - duplicate-classes/ (core analysis)
 *   - supporting-data/ (all upstream tool outputs)
 */
abstract class OrganizeOutputsTask : DefaultTask() {

    @get:Internal
    abstract val buildDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        buildDirectory.convention(project.layout.buildDirectory)
        outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon/supporting-data"))
    }

    @TaskAction
    fun organize() {
        val buildDir = buildDirectory.get().asFile
        val reportsDir = File(buildDir, "reports")
        val supportingDataDir = outputDir.get().asFile

        // Create supporting-data directory structure
        val depAnalysisTarget = File(supportingDataDir, "dependency-analysis")
        val sbomTarget = File(supportingDataDir, "sbom")
        val securityTarget = File(supportingDataDir, "security")

        depAnalysisTarget.mkdirs()
        sbomTarget.mkdirs()
        securityTarget.mkdirs()

        // Track what we're going to move so we can clean up
        val filesToCleanup = mutableListOf<File>()

        // 1. Move dependency-analysis outputs
        val depAnalysisSource = File(reportsDir, "dependency-analysis")
        if (depAnalysisSource.exists()) {
            copyDirectoryContents(depAnalysisSource, depAnalysisTarget)
            filesToCleanup.add(depAnalysisSource)
            logger.lifecycle("DepSurgeon: Organized dependency-analysis outputs → supporting-data/dependency-analysis/")
        }

        // 2. Move CycloneDX outputs
        val cyclonedxSources = listOf(
            File(reportsDir, "cyclonedx"),
            File(reportsDir, "cyclonedx-direct")
        )

        for (source in cyclonedxSources) {
            if (source.exists()) {
                copyDirectoryContents(source, sbomTarget)
                filesToCleanup.add(source)
                logger.lifecycle("DepSurgeon: Organized ${source.name} outputs → supporting-data/sbom/")
            }
        }

        // 3. Move OWASP outputs (all dependency-check-* files)
        val owaspFiles = reportsDir.listFiles { file ->
            file.name.startsWith("dependency-check-") || file.name == "problems"
        }

        owaspFiles?.forEach { file ->
            val target = File(securityTarget, file.name)
            if (file.isDirectory) {
                copyDirectoryContents(file, target)
            } else {
                Files.copy(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            filesToCleanup.add(file)
        }

        if (owaspFiles != null && owaspFiles.isNotEmpty()) {
            logger.lifecycle("DepSurgeon: Organized OWASP outputs → supporting-data/security/")
        }

        // 4. Clean up original files now that they're safely copied
        var cleanedCount = 0
        filesToCleanup.forEach { file ->
            if (file.exists()) {
                if (file.deleteRecursively()) {
                    cleanedCount++
                } else {
                    logger.warn("DepSurgeon: Could not delete ${file.name}")
                }
            }
        }

        if (cleanedCount > 0) {
            logger.lifecycle("DepSurgeon: Cleaned up $cleanedCount original output directories/files")
        }

        logger.lifecycle("")
        logger.lifecycle("=== DepSurgeon Output Organization ===")
        logger.lifecycle("  Main report: build/reports/depsurgeon/depsurgeon-focused-report.json")
        logger.lifecycle("  Duplicate analysis: build/reports/depsurgeon/duplicate-classes/")
        logger.lifecycle("  Supporting data: build/reports/depsurgeon/supporting-data/")
        logger.lifecycle("========================================")
    }

    private fun copyDirectoryContents(source: File, target: File) {
        if (!source.exists()) return

        target.mkdirs()

        source.listFiles()?.forEach { file ->
            val targetFile = File(target, file.name)
            if (file.isDirectory) {
                copyDirectoryContents(file, targetFile)
            } else {
                Files.copy(file.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
