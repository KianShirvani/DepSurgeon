package io.github.kianshirvani.depsurgeon.aggregator

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.github.kianshirvani.depsurgeon.model.*
import java.io.File
import java.time.Instant

/**
 * Focused Report Aggregator - Track A Evidence Compiler
 *
 * Correlates duplicate class analysis (from Python script) with CVE data (from OWASP)
 * and component metadata (from CycloneDX SBOM).
 *
 * CRITICAL: This aggregator compiles FACTS ONLY. It makes NO recommendations,
 * provides NO opinions, and offers NO advice. Track B (LLM) will consume this
 * evidence and generate recommendations.
 */
class FocusedReportAggregator {

    fun aggregate(
        duplicateClassAnalysisFile: File,
        owaspReportFile: File?,
        sbomFile: File?,
        projectInfo: ProjectInfo,
        toolVersions: ToolVersions
    ): FocusedDepSurgeonReport {

        // 1. Load duplicate class analysis (primary data source)
        val duplicateAnalysis = parseDuplicateClassAnalysis(duplicateClassAnalysisFile)

        // 2. Load CVE data (enrichment source)
        val cveMap = if (owaspReportFile != null && owaspReportFile.exists()) {
            OwaspDependencyCheckParser().parse(owaspReportFile)
        } else {
            emptyMap()
        }

        // 3. Load SBOM component data (enrichment source)
        val componentMap = if (sbomFile != null && sbomFile.exists()) {
            CycloneDxParser().parseComponents(sbomFile)
        } else {
            emptyMap()
        }

        // 4. Build enriched conflicts with summaries
        val enrichedConflicts = duplicateAnalysis.map { conflict ->
            val enriched = enrichConflictWithCveAndSbom(conflict, cveMap, componentMap)
            enriched.copy(summary = buildConflictSummary(enriched))
        }

        // 5. Separate conflicts by CVE presence (for prioritization)
        val withCves = enrichedConflicts.filter { conflict ->
            conflict.libraries.any { it.vulnerabilities.isNotEmpty() }
        }
        val withoutCves = enrichedConflicts.filter { conflict ->
            conflict.libraries.all { it.vulnerabilities.isEmpty() }
        }

        // 6. Build overview statistics
        val overview = buildReportOverview(enrichedConflicts)

        return FocusedDepSurgeonReport(
            metadata = ReportMetadata(
                generatedAt = Instant.now().toString(),
                project = projectInfo,
                toolVersions = toolVersions
            ),
            overview = overview,
            conflictsWithVulnerabilities = withCves,
            conflictsWithoutVulnerabilities = withoutCves,
            sourceData = SourceDataReferences(
                duplicateClassAnalysis = duplicateClassAnalysisFile.absolutePath,
                owaspReport = owaspReportFile?.absolutePath,
                sbom = sbomFile?.absolutePath
            )
        )
    }

    private fun parseDuplicateClassAnalysis(file: File): List<RawConflict> {
        val json = JsonParser.parseReader(file.reader()).asJsonObject
        val conflicts = json.getAsJsonArray("conflicts")

        return conflicts.map { element ->
            val conflict = element.asJsonObject
            RawConflict(
                libraries = conflict.getAsJsonArray("libraries")
                    .map { it.asString },
                scopes = conflict.getAsJsonArray("scopes")
                    .map { it.asString },
                duplicateClassNames = conflict.getAsJsonArray("duplicate_class_names")
                    .map { it.asString },
                duplicateUsedNames = conflict.getAsJsonArray("duplicate_used_names")
                    .map { it.asString },
                perScope = parsePerScopeData(conflict.getAsJsonObject("per_scope"))
            )
        }
    }

    private fun parsePerScopeData(perScope: JsonObject): Map<String, RawScopeData> {
        return perScope.entrySet().associate { (scope, data) ->
            val scopeObj = data.asJsonObject
            scope to RawScopeData(
                stats = parseLibraryStats(scopeObj.getAsJsonObject("stats")),
                dominance = parseDominance(scopeObj.getAsJsonObject("dominance")),
                usageLocations = parseUsageLocations(
                    scopeObj.getAsJsonObject("per_library_usage")
                )
            )
        }
    }

    private fun parseLibraryStats(stats: JsonObject): Map<String, LibraryStats> {
        return stats.entrySet().associate { (lib, data) ->
            val statsObj = data.asJsonObject
            lib to LibraryStats(
                totalClasses = statsObj.get("total_classes").asInt,
                usedClasses = statsObj.get("used_classes").asInt,
                usedPct = statsObj.get("used_pct").asDouble,
                duplicateClasses = statsObj.get("duplicate_classes").asInt,
                duplicateUsed = statsObj.get("duplicate_used").asInt,
                uniqueUsed = statsObj.get("unique_used").asInt
            )
        }
    }

    private fun parseDominance(dom: JsonObject): DominanceSignal {
        return DominanceSignal(
            status = dom.get("status").asString,
            dominantLibrary = dom.get("dominant_library")?.asString,
            dominantShare = dom.get("dominant_share")?.asDouble,
            reason = dom.get("reason").asString
        )
    }

    private fun parseUsageLocations(usage: JsonObject): Map<String, Map<String, List<UsageLocation>>> {
        return usage.entrySet().associate { (lib, classUsage) ->
            lib to classUsage.asJsonObject.entrySet().associate { (className, locations) ->
                className to locations.asJsonArray.map { loc ->
                    val locObj = loc.asJsonObject

                    // Parse method accesses if present
                    val methods = locObj.getAsJsonArray("methods")?.map { methodElement ->
                        val method = methodElement.asJsonObject
                        MethodAccess(
                            name = method.get("name")?.asString ?: "unknown",
                            descriptor = method.get("descriptor")?.asString
                        )
                    }

                    UsageLocation(
                        projectClass = locObj.get("project_class").asString,
                        sourceFile = locObj.get("source_file")?.asString,
                        usageType = locObj.get("usage_type")?.asString ?: "unknown",
                        methods = methods
                    )
                }
            }
        }
    }

    private fun enrichConflictWithCveAndSbom(
        conflict: RawConflict,
        cveMap: Map<String, List<Vulnerability>>,
        componentMap: Map<String, ComponentInfo>
    ): DuplicateClassConflict {

        // Build enriched library entries
        val enrichedLibraries = conflict.libraries.map { coordinates ->
            val stats = conflict.perScope.values
                .firstNotNullOfOrNull { it.stats[coordinates] }
                ?: LibraryStats(0, 0, 0.0, 0, 0, 0)

            LibraryInConflict(
                coordinates = coordinates,
                purl = componentMap[coordinates]?.purl,
                totalClasses = stats.totalClasses,
                usedClasses = stats.usedClasses,
                usedPercentage = stats.usedPct,
                duplicateClasses = stats.duplicateClasses,
                duplicateUsed = stats.duplicateUsed,
                uniqueUsed = stats.uniqueUsed,
                vulnerabilities = cveMap[coordinates] ?: emptyList(),
                componentInfo = componentMap[coordinates]
            )
        }

        // Build per-scope analysis
        val perScopeAnalysis = conflict.perScope.mapValues { (_, scopeData) ->
            ScopeAnalysis(
                dominance = scopeData.dominance,
                usageLocations = scopeData.usageLocations
            )
        }

        return DuplicateClassConflict(
            libraries = enrichedLibraries,
            scopes = conflict.scopes,
            duplicateClassNames = conflict.duplicateClassNames,
            duplicateUsedNames = conflict.duplicateUsedNames,
            perScopeAnalysis = perScopeAnalysis,
            summary = ConflictSummary(0, 0, 0, 0, 0, null, false, null)  // Will be computed
        )
    }

    private fun buildConflictSummary(conflict: DuplicateClassConflict): ConflictSummary {
        val libs = conflict.libraries

        // Count libraries with high/critical CVEs
        val libsWithHighCves = libs.count { lib ->
            lib.vulnerabilities.any { it.severity == "HIGH" }
        }
        val libsWithCriticalCves = libs.count { lib ->
            lib.vulnerabilities.any { it.severity == "CRITICAL" }
        }

        // Total vulnerabilities across all libraries in this conflict
        val totalVulns = libs.sumOf { it.vulnerabilities.size }

        // Highest CVSS score in this conflict
        val highestCvss = libs.flatMap { it.vulnerabilities }
            .mapNotNull { it.cvssScore }
            .maxOrNull()

        // Dominance information (use first scope's dominance)
        val dominance = conflict.perScopeAnalysis.values.firstOrNull()?.dominance
        val hasClearDominance = dominance?.status == "clear"
        val dominantLibrary = if (hasClearDominance) dominance?.dominantLibrary else null

        return ConflictSummary(
            totalDuplicateClasses = conflict.duplicateClassNames.size,
            duplicateClassesUsed = conflict.duplicateUsedNames.size,
            librariesWithHighSeverityCves = libsWithHighCves,
            librariesWithCriticalCves = libsWithCriticalCves,
            totalVulnerabilities = totalVulns,
            highestCvssScore = highestCvss,
            hasClearDominance = hasClearDominance,
            dominantLibrary = dominantLibrary
        )
    }

    private fun buildReportOverview(conflicts: List<DuplicateClassConflict>): ReportOverview {
        val withCves = conflicts.count { conflict ->
            conflict.libraries.any { it.vulnerabilities.isNotEmpty() }
        }

        val allVulns = conflicts.flatMap { conflict ->
            conflict.libraries.flatMap { it.vulnerabilities }
        }

        val criticalCount = allVulns.count { it.severity == "CRITICAL" }
        val highCount = allVulns.count { it.severity == "HIGH" }

        val totalDupClassesUsed = conflicts.sumOf { it.duplicateUsedNames.size }

        // Count affected source files
        val affectedFiles = conflicts.flatMap { conflict ->
            conflict.perScopeAnalysis.values.flatMap { scopeAnalysis ->
                scopeAnalysis.usageLocations.values.flatMap { classUsage ->
                    classUsage.values.flatten()
                }.mapNotNull { it.sourceFile }
            }
        }.toSet().size

        return ReportOverview(
            totalConflicts = conflicts.size,
            conflictsWithCves = withCves,
            conflictsWithoutCves = conflicts.size - withCves,
            totalVulnerabilities = allVulns.size,
            criticalVulnerabilities = criticalCount,
            highVulnerabilities = highCount,
            totalDuplicateClassesUsed = totalDupClassesUsed,
            affectedSourceFiles = affectedFiles
        )
    }
}

// Internal data classes for parsing the Python script output
private data class RawConflict(
    val libraries: List<String>,
    val scopes: List<String>,
    val duplicateClassNames: List<String>,
    val duplicateUsedNames: List<String>,
    val perScope: Map<String, RawScopeData>
)

private data class RawScopeData(
    val stats: Map<String, LibraryStats>,
    val dominance: DominanceSignal,
    val usageLocations: Map<String, Map<String, List<UsageLocation>>>
)

private data class LibraryStats(
    val totalClasses: Int,
    val usedClasses: Int,
    val usedPct: Double,
    val duplicateClasses: Int,
    val duplicateUsed: Int,
    val uniqueUsed: Int
)
