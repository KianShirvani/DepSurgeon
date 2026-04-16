package io.github.kianshirvani.depsurgeon.aggregator

import com.google.gson.JsonParser
import io.github.kianshirvani.depsurgeon.model.Vulnerability
import org.gradle.api.logging.LogLevel
import org.gradle.api.logging.Logger
import org.gradle.api.logging.Logging
import java.io.File

/**
 * Parses OWASP Dependency-Check report output.
 *
 * Primary input: build/reports/dependency-check-report.json
 * Extracts: CVE data, severity scores, vulnerability details per dependency.
 *
 * Returns a Map from "group:artifact:version" coordinates to list of vulnerabilities.
 * This allows efficient lookup when enriching duplicate class conflicts.
 */
class OwaspDependencyCheckParser {

    private val logger: Logger = Logging.getLogger(OwaspDependencyCheckParser::class.java)

    /**
     * Parse OWASP report and return vulnerability map.
     *
     * @param reportFile The dependency-check-report.json file
     * @return Map from "group:artifact:version" to List<Vulnerability>
     */
    fun parse(reportFile: File): Map<String, List<Vulnerability>> {
        // Validate file exists
        if (!reportFile.exists()) {
            logger.warn("OWASP report file does not exist: ${reportFile.absolutePath}")
            return emptyMap()
        }

        // Validate file is not empty
        if (reportFile.length() == 0L) {
            logger.warn("OWASP report file is empty: ${reportFile.absolutePath}")
            return emptyMap()
        }

        // Parse JSON with error handling
        val json = try {
            JsonParser.parseReader(reportFile.reader()).asJsonObject
        } catch (e: Exception) {
            logger.error("Failed to parse OWASP report JSON: ${reportFile.absolutePath}", e)
            return emptyMap()
        }

        val dependencies = json.getAsJsonArray("dependencies")

        // Handle case where dependencies array is missing or empty
        if (dependencies == null || dependencies.size() == 0) {
            logger.info("OWASP report contains no dependencies (clean scan - no vulnerabilities found)")
            return emptyMap()
        }

        // Map: coordinates -> List<Vulnerability>
        val vulnerabilityMap = mutableMapOf<String, MutableList<Vulnerability>>()

        for (element in dependencies) {
            val dep = element.asJsonObject

            // Extract PURL for correlation
            val purl = extractPurl(dep)
            val coordinates = purlToCoordinates(purl) ?: continue

            val vulns = dep.getAsJsonArray("vulnerabilities") ?: continue

            for (vulnElement in vulns) {
                val vuln = vulnElement.asJsonObject
                val vulnerability = Vulnerability(
                    cve = vuln.get("name")?.asString ?: "UNKNOWN",
                    severity = vuln.get("severity")?.asString ?: "UNKNOWN",
                    cvssScore = vuln.getAsJsonObject("cvssv3")
                        ?.get("baseScore")?.asDouble,
                    cvssVector = vuln.getAsJsonObject("cvssv3")
                        ?.get("version")?.asString?.let { version ->
                            // Construct vector from the cvssv3 object
                            val cvssObj = vuln.getAsJsonObject("cvssv3")
                            "CVSS:$version/AV:${cvssObj.get("attackVector")?.asString}/AC:${cvssObj.get("attackComplexity")?.asString}/PR:${cvssObj.get("privilegesRequired")?.asString}/UI:${cvssObj.get("userInteraction")?.asString}/S:${cvssObj.get("scope")?.asString}/C:${cvssObj.get("confidentialityImpact")?.asString}/I:${cvssObj.get("integrityImpact")?.asString}/A:${cvssObj.get("availabilityImpact")?.asString}"
                        },
                    description = vuln.get("description")?.asString,
                    cwe = vuln.getAsJsonArray("cwes")
                        ?.firstOrNull()?.asString,
                    references = vuln.getAsJsonArray("references")
                        ?.mapNotNull { refElement ->
                            refElement.asJsonObject.get("url")?.asString
                        } ?: emptyList()
                )

                vulnerabilityMap
                    .getOrPut(coordinates) { mutableListOf() }
                    .add(vulnerability)
            }
        }

        return vulnerabilityMap
    }

    /**
     * Extract PURL (Package URL) from dependency object.
     *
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
     *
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
