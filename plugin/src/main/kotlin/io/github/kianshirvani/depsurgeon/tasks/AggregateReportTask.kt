package io.github.kianshirvani.depsurgeon.tasks

import com.google.gson.GsonBuilder
import io.github.kianshirvani.depsurgeon.aggregator.FocusedReportAggregator
import io.github.kianshirvani.depsurgeon.model.ProjectInfo
import io.github.kianshirvani.depsurgeon.model.ToolVersions
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Generates focused DepSurgeon report combining duplicate class analysis with CVE data.
 *
 * Input files (auto-detected from standard build output locations):
 *   - build/reports/depsurgeon/duplicate-classes/duplicate-class-usage-stats.json (primary)
 *   - build/reports/depsurgeon/supporting-data/security/dependency-check-report.json (CVE enrichment)
 *   - build/reports/depsurgeon/supporting-data/sbom/bom.json (component metadata)
 *
 * Output:
 *   - build/reports/depsurgeon/depsurgeon-focused-report.json
 *
 * This task compiles FACTS ONLY about duplicate class conflicts and CVEs.
 * It makes NO recommendations. Track B (LLM) will consume this for decision-making.
 */
abstract class AggregateReportTask : DefaultTask() {

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Internal
    abstract val buildDirectory: DirectoryProperty

    @get:Input
    abstract val projectName: Property<String>

    @get:Input
    abstract val projectGroup: Property<String>

    @get:Input
    abstract val projectVersion: Property<String>

    @get:Input
    abstract val gradleVersion: Property<String>

    init {
        outputDir.convention(project.layout.buildDirectory.dir("reports/depsurgeon"))
        buildDirectory.convention(project.layout.buildDirectory)
        projectName.convention(project.name)
        projectGroup.convention(project.group.toString())
        projectVersion.convention(project.version.toString())
        gradleVersion.convention(project.gradle.gradleVersion)
    }

    @TaskAction
    fun aggregate() {
        val buildDir = buildDirectory.get().asFile
        val depSurgeonDir = outputDir.get().asFile

        // Input files - read from organized locations
        val duplicateClassReport = File(
            depSurgeonDir,
            "duplicate-classes/duplicate-class-usage-stats.json"
        )

        // Search for OWASP CVE reports - check both root and all subprojects
        logger.lifecycle("DepSurgeon: Searching for OWASP CVE reports...")
        val owaspReports = mutableListOf<File>()

        // Check root project locations
        val rootLocations = listOf(
            File(depSurgeonDir, "supporting-data/security/dependency-check-report.json"),
            File(buildDir, "reports/dependency-check-report.json")
        )
        rootLocations.forEach { location ->
            if (location.exists() && location.length() > 0) {
                owaspReports.add(location)
                logger.lifecycle("  ✓ Root: ${location.absolutePath} (${location.length()} bytes)")
            }
        }

        // Check subproject locations (for multi-module setups)
        project.rootProject.subprojects.forEach { subproject ->
            val subprojectBuildDir = subproject.layout.buildDirectory.get().asFile
            val subprojectLocations = listOf(
                File(subprojectBuildDir, "reports/depsurgeon/supporting-data/security/dependency-check-report.json"),
                File(subprojectBuildDir, "reports/dependency-check-report.json")
            )
            subprojectLocations.forEach { location ->
                if (location.exists() && location.length() > 0) {
                    owaspReports.add(location)
                    logger.lifecycle("  ✓ ${subproject.name}: ${location.absolutePath} (${location.length()} bytes)")
                }
            }
        }

        // Log summary
        if (owaspReports.isEmpty()) {
            logger.warn("DepSurgeon: No OWASP Dependency-Check reports found. CVE enrichment skipped.")
            logger.warn("  Run './gradlew dependencyCheckAnalyze' to generate CVE data.")
        } else {
            logger.lifecycle("DepSurgeon: ✓ Found ${owaspReports.size} OWASP report(s) for CVE enrichment")
        }

        // Try supporting-data location first, fall back to original locations
        val sbomReport = listOf(
            File(depSurgeonDir, "supporting-data/sbom/bom.json"),
            File(buildDir, "reports/cyclonedx/bom.json"),
            File(buildDir, "reports/cyclonedx-direct/bom.json")
        ).firstOrNull { it.exists() }

        // Validate primary input
        if (!duplicateClassReport.exists()) {
            logger.warn("DepSurgeon: Duplicate class analysis not found at ${duplicateClassReport.absolutePath}")
            logger.warn("Run './gradlew depSurgeonDuplicates' first to generate the analysis.")
            return
        }

        // Prepare project info
        val projectInfo = ProjectInfo(
            name = projectName.get(),
            group = projectGroup.get(),
            version = projectVersion.get(),
            gradleVersion = gradleVersion.get()
        )

        val toolVersions = ToolVersions(
            depSurgeon = "0.1.0",
            dependencyAnalysis = extractToolVersion("dependency-analysis"),
            owasp = extractToolVersion("owasp"),
            cyclonedx = extractToolVersion("cyclonedx")
        )

        // Parse and merge CVE data from all found reports
        val mergedCveFile = if (owaspReports.isNotEmpty()) {
            mergeCveReports(owaspReports, depSurgeonDir)
        } else {
            null
        }

        // Aggregate focused report
        logger.lifecycle("DepSurgeon: Aggregating duplicate class conflicts with CVE data...")
        val aggregator = FocusedReportAggregator()
        val report = aggregator.aggregate(
            duplicateClassAnalysisFile = duplicateClassReport,
            owaspReportFile = mergedCveFile,
            sbomFile = sbomReport,
            projectInfo = projectInfo,
            toolVersions = toolVersions
        )

        // Write output
        val outputFile = File(outputDir.get().asFile, "depsurgeon-focused-report.json")
        outputFile.parentFile.mkdirs()

        val gson = GsonBuilder().setPrettyPrinting().create()
        outputFile.writeText(gson.toJson(report))

        // Log summary
        logger.lifecycle("DepSurgeon: Focused report generated at ${outputFile.absolutePath}")
        logger.lifecycle("")
        logger.lifecycle("=== DepSurgeon Report Overview ===")
        logger.lifecycle("  Total conflicts: ${report.overview.totalConflicts}")
        logger.lifecycle("  Conflicts with CVEs: ${report.overview.conflictsWithCves}")
        logger.lifecycle("  Conflicts without CVEs: ${report.overview.conflictsWithoutCves}")
        logger.lifecycle("  Total vulnerabilities: ${report.overview.totalVulnerabilities}")
        logger.lifecycle("  Critical: ${report.overview.criticalVulnerabilities}, High: ${report.overview.highVulnerabilities}")
        logger.lifecycle("  Duplicate classes used: ${report.overview.totalDuplicateClassesUsed}")
        logger.lifecycle("  Affected source files: ${report.overview.affectedSourceFiles}")
        logger.lifecycle("===================================")
    }

    private fun extractToolVersion(toolName: String): String? {
        // Versions match those declared in gradle/libs.versions.toml
        return when (toolName) {
            "dependency-analysis" -> "2.8.0"
            "owasp" -> "11.1.1"
            "cyclonedx" -> "3.1.0"
            else -> null
        }
    }

    /**
     * Merge CVE reports from multiple sources (root + subprojects) into a single aggregated report.
     * This is necessary for multi-module projects where each subproject has its own CVE scan.
     *
     * Deduplicates dependencies by PURL coordinates to avoid inflated CVE counts.
     */
    private fun mergeCveReports(cveFiles: List<File>, outputDir: File): File {
        logger.lifecycle("DepSurgeon: Merging ${cveFiles.size} CVE report(s)...")

        val gson = com.google.gson.GsonBuilder().setPrettyPrinting().create()

        // Use Map to deduplicate by coordinates
        val dependencyMap = mutableMapOf<String, com.google.gson.JsonObject>()
        var latestScanInfo: com.google.gson.JsonObject? = null
        var projectInfo: com.google.gson.JsonObject? = null

        // Parse each CVE file and collect dependencies
        cveFiles.forEach { file ->
            try {
                val json = com.google.gson.JsonParser.parseReader(file.reader()).asJsonObject

                // Keep the first project info and latest scan info
                if (projectInfo == null) {
                    projectInfo = json.getAsJsonObject("projectInfo")
                }
                if (latestScanInfo == null) {
                    latestScanInfo = json.getAsJsonObject("scanInfo")
                }

                // Collect and deduplicate dependencies
                val deps = json.getAsJsonArray("dependencies")
                if (deps != null) {
                    deps.forEach { depElement ->
                        val dep = depElement.asJsonObject

                        // Extract PURL for deduplication key
                        val purl = extractPurl(dep)
                        val coords = purlToCoordinates(purl)

                        if (coords != null) {
                            if (coords in dependencyMap) {
                                // MERGE: Dependency already exists, merge vulnerabilities
                                val existing = dependencyMap[coords]!!
                                val merged = mergeDependencyData(existing, dep)
                                dependencyMap[coords] = merged

                                logger.debug("DepSurgeon: Merged duplicate dependency: $coords")
                            } else {
                                // NEW: First occurrence of this dependency
                                dependencyMap[coords] = dep
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                logger.warn("DepSurgeon: Failed to parse CVE file ${file.absolutePath}: ${e.message}")
            }
        }

        // Build merged report
        val mergedReport = com.google.gson.JsonObject()
        mergedReport.addProperty("reportSchema", "1.1")
        mergedReport.add("scanInfo", latestScanInfo ?: com.google.gson.JsonObject())

        // Update project info to indicate this is a merged report
        val updatedProjectInfo = projectInfo?.deepCopy() ?: com.google.gson.JsonObject()
        updatedProjectInfo.addProperty("_merged", true)
        updatedProjectInfo.addProperty("_sourceCount", cveFiles.size)
        updatedProjectInfo.addProperty("_uniqueDependencies", dependencyMap.size)
        mergedReport.add("projectInfo", updatedProjectInfo)

        // Add deduplicated dependencies
        val depsArray = com.google.gson.JsonArray()
        dependencyMap.values.forEach { depsArray.add(it) }
        mergedReport.add("dependencies", depsArray)

        // Write merged report
        val mergedFile = File(outputDir, "supporting-data/security/dependency-check-report-merged.json")
        mergedFile.parentFile.mkdirs()
        mergedFile.writeText(gson.toJson(mergedReport))

        logger.lifecycle("DepSurgeon: ✓ Merged CVE report written to ${mergedFile.absolutePath}")
        logger.lifecycle("DepSurgeon:   → Unique dependencies: ${dependencyMap.size}")

        return mergedFile
    }

    /**
     * Merge vulnerability data from two dependency objects.
     * Deduplicates CVEs by CVE ID and keeps the most recent/severe data.
     */
    private fun mergeDependencyData(
        existing: com.google.gson.JsonObject,
        incoming: com.google.gson.JsonObject
    ): com.google.gson.JsonObject {
        val merged = existing.deepCopy()

        // Merge vulnerabilities array
        val existingVulns = existing.getAsJsonArray("vulnerabilities") ?: com.google.gson.JsonArray()
        val incomingVulns = incoming.getAsJsonArray("vulnerabilities") ?: com.google.gson.JsonArray()

        // Build map of CVE ID -> vulnerability object
        val vulnMap = mutableMapOf<String, com.google.gson.JsonObject>()

        // Add existing vulnerabilities
        existingVulns.forEach { vulnElement ->
            val vuln = vulnElement.asJsonObject
            val cveId = vuln.get("name")?.asString ?: "UNKNOWN"
            vulnMap[cveId] = vuln
        }

        // Merge incoming vulnerabilities (prefer newer data if CVSS score changed)
        incomingVulns.forEach { vulnElement ->
            val vuln = vulnElement.asJsonObject
            val cveId = vuln.get("name")?.asString ?: "UNKNOWN"

            if (cveId in vulnMap) {
                // CVE already exists - keep the one with higher CVSS score (more severe)
                val existingScore = vulnMap[cveId]?.getAsJsonObject("cvssv3")?.get("baseScore")?.asDouble ?: 0.0
                val incomingScore = vuln.getAsJsonObject("cvssv3")?.get("baseScore")?.asDouble ?: 0.0

                if (incomingScore > existingScore) {
                    vulnMap[cveId] = vuln
                }
            } else {
                // New CVE
                vulnMap[cveId] = vuln
            }
        }

        // Rebuild vulnerabilities array
        val mergedVulns = com.google.gson.JsonArray()
        vulnMap.values.forEach { mergedVulns.add(it) }
        merged.add("vulnerabilities", mergedVulns)

        return merged
    }

    /**
     * Extract PURL (Package URL) from dependency object.
     * OWASP stores PURLs in packages[].id field.
     */
    private fun extractPurl(dep: com.google.gson.JsonObject): String? {
        return dep.getAsJsonArray("packages")
            ?.firstOrNull()
            ?.asJsonObject
            ?.get("id")
            ?.asString
    }

    /**
     * Convert PURL to Maven coordinates.
     * Example: pkg:maven/commons-logging/commons-logging@1.3.5
     *       -> commons-logging:commons-logging:1.3.5
     */
    private fun purlToCoordinates(purl: String?): String? {
        if (purl == null) return null
        val regex = """pkg:maven/([^/]+)/([^@]+)@(.+)""".toRegex()
        val match = regex.find(purl) ?: return null
        val (group, artifact, version) = match.destructured
        return "$group:$artifact:$version"
    }
}
