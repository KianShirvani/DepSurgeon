package io.github.kianshirvani.depsurgeon.aggregator

import com.google.gson.JsonParser
import io.github.kianshirvani.depsurgeon.model.ComponentInfo
import java.io.File

/**
 * Parses CycloneDX SBOM output (bom.json).
 *
 * Primary input: build/reports/cyclonedx/bom.json
 * Extracts: component metadata (name, version, description, licenses).
 *
 * Returns a Map from "group:artifact:version" coordinates to ComponentInfo.
 * This allows efficient lookup when enriching duplicate class conflicts.
 */
class CycloneDxParser {

    /**
     * Parse CycloneDX SBOM and return component metadata map.
     *
     * @param bomFile The bom.json file
     * @return Map from "group:artifact:version" to ComponentInfo
     */
    fun parseComponents(bomFile: File): Map<String, ComponentInfo> {
        if (!bomFile.exists()) {
            return emptyMap()
        }

        val json = JsonParser.parseReader(bomFile.reader()).asJsonObject
        val components = json.getAsJsonArray("components") ?: return emptyMap()

        val componentMap = mutableMapOf<String, ComponentInfo>()

        for (element in components) {
            val component = element.asJsonObject

            val purl = component.get("purl")?.asString ?: continue
            val coordinates = purlToCoordinates(purl) ?: continue

            val licenses = component.getAsJsonArray("licenses")
                ?.mapNotNull { licenseElement ->
                    licenseElement.asJsonObject
                        .getAsJsonObject("license")
                        ?.get("id")?.asString
                } ?: emptyList()

            componentMap[coordinates] = ComponentInfo(
                name = component.get("name")?.asString,
                version = component.get("version")?.asString,
                description = component.get("description")?.asString,
                licenses = licenses,
                purl = purl
            )
        }

        return componentMap
    }

    /**
     * Convert PURL to Maven coordinates.
     *
     * Example: pkg:maven/commons-logging/commons-logging@1.3.5
     *       -> commons-logging:commons-logging:1.3.5
     */
    private fun purlToCoordinates(purl: String): String? {
        val regex = """pkg:maven/([^/]+)/([^@]+)@(.+)""".toRegex()
        val match = regex.find(purl) ?: return null
        val (group, artifact, version) = match.destructured
        return "$group:$artifact:$version"
    }
}
