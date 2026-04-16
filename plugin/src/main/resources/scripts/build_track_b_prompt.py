"""
Track B Prompt Builder — DepSurgeon

Reads a depsurgeon-focused-report.json (Track A output) and formats a structured
prompt for an LLM to analyze duplicate class conflicts and generate consolidation
recommendations.

Outputs
-------
track-b-prompt.md  – structured markdown prompt for LLM consumption
"""

from __future__ import annotations

import argparse
import json
from datetime import date
from pathlib import Path
from typing import Any


# ---------------------------------------------------------------------------
# Loaders
# ---------------------------------------------------------------------------
def load_json(path: Path) -> Any:
    """Load JSON file with error handling."""
    if not path.exists():
        raise FileNotFoundError(f"File not found: {path}")

    with open(path, encoding='utf-8') as fh:
        return json.load(fh)


def load_pinned_dependencies(path: Path | None) -> list[str]:
    """
    Load pinned dependency patterns from JSON file.

    Expected format:
    {
        "patterns": ["org.springframework:*", "com.google.guava:guava"]
    }
    """
    if not path or not path.exists():
        return []

    data = load_json(path)
    return data.get("patterns", [])


def matches_pinned_pattern(coordinates: str, patterns: list[str]) -> bool:
    """
    Check if library GAV coordinates match any pinned pattern.

    Supports:
    - Exact match: "commons-logging:commons-logging:1.3.5"
    - Artifact wildcard: "commons-logging:commons-logging"
    - Group wildcard: "org.springframework:*"
    """
    if not patterns:
        return False

    parts = coordinates.split(":")
    if len(parts) < 2:
        return False

    group = parts[0]
    artifact = parts[1]

    for pattern in patterns:
        # Group wildcard: "org.springframework:*"
        if pattern.endswith(":*"):
            pattern_group = pattern[:-2]
            if group == pattern_group:
                return True

        # Exact or artifact wildcard
        pattern_parts = pattern.split(":")
        if len(pattern_parts) >= 2:
            if group == pattern_parts[0] and artifact == pattern_parts[1]:
                return True

    return False


# ---------------------------------------------------------------------------
# Prompt Section Builders
# ---------------------------------------------------------------------------
def build_header_section(report: dict[str, Any]) -> str:
    """Format project metadata and overview statistics."""
    metadata = report.get("metadata", {})
    project = metadata.get("project", {})
    overview = report.get("overview", {})

    lines = [
        "# DepSurgeon Track B — Dependency Conflict Analysis",
        "",
        "## Project",
        f"- **Name**: {project.get('name', 'unknown')}",
        f"- **Group**: {project.get('group', 'unknown')}",
        f"- **Version**: {project.get('version', 'unknown')}",
        f"- **Analysis Date**: {date.today().isoformat()}",
        "",
        "## Overview",
        f"- Total duplicate class conflicts: **{overview.get('totalConflicts', 0)}**",
        f"- Conflicts with CVEs: **{overview.get('conflictsWithCves', 0)}**",
        f"- Total vulnerabilities in conflicting libraries: **{overview.get('totalVulnerabilities', 0)}**",
        f"- Total duplicate classes actively used: **{overview.get('totalDuplicateClassesUsed', 0)}**",
        f"- Affected source files: **{overview.get('affectedSourceFiles', 0)}**",
        "",
    ]

    return "\n".join(lines)


def build_constraints_section(pinned_deps: list[str]) -> str:
    """Format pinned dependency constraints."""
    if not pinned_deps:
        return "## Constraints (Pinned Dependencies)\n_No pinned dependencies configured._\n\n---\n"

    lines = [
        "## Constraints (Pinned Dependencies)",
        "",
        "The following dependency patterns are **PINNED** and **MUST NOT** be recommended for removal:",
        "",
    ]

    for pattern in pinned_deps:
        lines.append(f"- `{pattern}`")

    lines.extend(["", "---", ""])

    return "\n".join(lines)


def build_conflict_section(
    conflict: dict[str, Any],
    index: int,
    total: int,
    pinned_deps: list[str],
    max_usage_locations: int = 5
) -> str:
    """
    Format a single conflict with all relevant evidence.

    Args:
        conflict: Conflict object from focused report
        index: 1-based conflict number
        total: Total number of conflicts
        pinned_deps: List of pinned dependency patterns
        max_usage_locations: Maximum usage locations to display per class
    """
    libraries = conflict.get("libraries", [])
    scopes = conflict.get("scopes", [])
    dup_class_names = conflict.get("duplicateClassNames", [])
    dup_used_names = conflict.get("duplicateUsedNames", [])
    per_scope = conflict.get("perScopeAnalysis", {})
    summary = conflict.get("summary", {})

    # Determine priority based on CVEs
    has_cves = summary.get("totalVulnerabilities", 0) > 0
    priority = "HIGH PRIORITY -- CVE PRESENT" if has_cves else "STANDARD PRIORITY"

    lines = [
        f"## Conflict {index} of {total} [{priority}]",
        "",
        "**Libraries in conflict:**",
        "",
    ]

    # Library comparison table
    table_header = "| Library | Total Classes | Used Classes | Used % | Duplicate Classes | Dup. Used | Unique Used | CVEs |"
    table_sep = "|---------|---------------|--------------|--------|-------------------|-----------|-------------|------|"
    lines.extend([table_header, table_sep])

    for lib in libraries:
        coords = lib.get("coordinates", "unknown")
        is_pinned = matches_pinned_pattern(coords, pinned_deps)
        pinned_marker = " [PINNED]" if is_pinned else ""

        total_classes = lib.get("totalClasses", 0)
        used_classes = lib.get("usedClasses", 0)
        used_pct = lib.get("usedPercentage", 0.0) * 100
        dup_classes = lib.get("duplicateClasses", 0)
        dup_used = lib.get("duplicateUsed", 0)
        unique_used = lib.get("uniqueUsed", 0)
        cve_count = len(lib.get("vulnerabilities", []))
        cve_display = f"**{cve_count}**" if cve_count > 0 else "0"

        lines.append(
            f"| {coords}{pinned_marker} | {total_classes} | {used_classes} | "
            f"{used_pct:.1f}% | {dup_classes} | {dup_used} | {unique_used} | {cve_display} |"
        )

    lines.append("")

    # Pinned library warnings
    for lib in libraries:
        if matches_pinned_pattern(lib.get("coordinates", ""), pinned_deps):
            lines.extend([
                f"**⚠️  {lib.get('coordinates')} is PINNED** — This library is protected by project configuration and MUST NOT be removed.",
                ""
            ])

    # CVE details
    vulnerabilities = []
    for lib in libraries:
        lib_coords = lib.get("coordinates", "unknown")
        for vuln in lib.get("vulnerabilities", []):
            vulnerabilities.append((lib_coords, vuln))

    if vulnerabilities:
        lines.append("**Vulnerabilities:**")
        for lib_coords, vuln in vulnerabilities:
            cve = vuln.get("cve", "UNKNOWN")
            severity = vuln.get("severity", "UNKNOWN")
            cvss = vuln.get("cvssScore", "N/A")
            vector = vuln.get("cvssVector", "")
            desc = vuln.get("description", "No description available")

            lines.append(f"- **{cve}** ({lib_coords}) — Severity: {severity}, CVSS: {cvss}")
            if vector:
                lines.append(f"  Vector: {vector}")
            lines.append(f"  Description: {desc}")
        lines.append("")
    else:
        lines.append("**Vulnerabilities:** None\n")

    # Duplicate class names (compress if > 10)
    lines.append(f"**Duplicate classes ({len(dup_class_names)} total, {len(dup_used_names)} used):**")

    if len(dup_class_names) <= 10:
        for class_name in dup_class_names:
            used_marker = " [USED]" if class_name in dup_used_names else ""
            lines.append(f"- `{class_name}`{used_marker}")
    else:
        # Show used classes + sample of unused
        for class_name in dup_used_names:
            lines.append(f"- `{class_name}` [USED]")

        unused = [c for c in dup_class_names if c not in dup_used_names]
        if unused:
            sample_size = min(5, len(unused))
            lines.append(f"- _{len(unused)} unused duplicate classes (showing first {sample_size}):_")
            for class_name in unused[:sample_size]:
                lines.append(f"  - `{class_name}`")

    lines.append("")

    # Per-scope analysis
    for scope_name, scope_data in per_scope.items():
        dominance = scope_data.get("dominance", {})
        dom_status = dominance.get("status", "unknown")
        dom_lib = dominance.get("dominantLibrary")
        dom_share = dominance.get("dominantShare")
        dom_reason = dominance.get("reason", "")

        lines.append(f"**Scope: {scope_name}**")

        if dom_lib:
            lines.append(f"- Dominance: **{dom_status.upper()}** for {dom_lib} ({dom_share * 100:.1f}% unique usage)")
        else:
            lines.append(f"- Dominance: **{dom_status.upper()}** — {dom_reason}")

        # Usage locations (compressed)
        # Aggregate usage data across all libraries to avoid duplication
        usage_locs = scope_data.get("usageLocations", {})
        class_usage_summary = {}  # class_name -> {locations, methods}

        for lib_coords, class_usages in usage_locs.items():
            for class_name, locations in class_usages.items():
                # Only track used duplicate classes
                if class_name not in dup_used_names:
                    continue

                if class_name not in class_usage_summary:
                    class_usage_summary[class_name] = {
                        "locations": [],
                        "methods": set()
                    }

                # Collect locations
                for loc in locations:
                    source_file = loc.get("sourceFile", "unknown")
                    if source_file not in class_usage_summary[class_name]["locations"]:
                        class_usage_summary[class_name]["locations"].append(source_file)

                    # Collect methods
                    for method in loc.get("methods", []):
                        method_name = method.get("name")
                        if method_name:
                            class_usage_summary[class_name]["methods"].add(method_name)

        # Output aggregated usage per class
        for class_name, data in class_usage_summary.items():
            locations = data["locations"]
            file_count = len(locations)

            more_text = f", +{file_count - max_usage_locations} more" if file_count > max_usage_locations else ""
            files_text = ", ".join(locations[:max_usage_locations]) + more_text

            lines.append(f"- Usage: `{class_name}` used in {file_count} file(s) ({files_text})")

            if data["methods"]:
                methods_text = ", ".join(sorted(data["methods"]))
                lines.append(f"  Methods called: `{methods_text}`")

        lines.append("")

    lines.append("---\n")

    return "\n".join(lines)


def build_instructions_section(schema_json: str) -> str:
    """Format analysis instructions and output schema for the LLM."""
    lines = [
        "## Analysis Instructions",
        "",
        "For each conflict above, provide the following analysis:",
        "",
        "1. **Functional Category**: Classify the pair of conflicting libraries using one of these categories:",
        "   - `logging-facade` — Logging API/facade (e.g., SLF4J, commons-logging)",
        "   - `logging-implementation` — Logging backend (e.g., Logback, Log4j, reload4j)",
        "   - `test-framework` — Testing frameworks (e.g., JUnit, TestNG)",
        "   - `test-utility` — Testing utilities (e.g., Hamcrest, AssertJ, Mockito)",
        "   - `json-processing` — JSON libraries (e.g., Jackson, Gson)",
        "   - `http-client` — HTTP client libraries",
        "   - `xml-processing` — XML parsers/processors",
        "   - `string-utility` — String manipulation utilities",
        "   - `compression` — Compression/decompression libraries",
        "   - `crypto` — Cryptography libraries",
        "   - `other` — Other functional categories",
        "",
        "2. **Recommendation**: Choose one of:",
        "   - `KEEP_ONE` — Recommend keeping one library and removing the other",
        "   - `KEEP_BOTH` — Both libraries serve different purposes and should be kept",
        "   - `ARCHITECTURAL_DECISION_NEEDED` — Insufficient evidence; requires team decision",
        "",
        "3. **Reasoning**: Explain your recommendation using **specific evidence from the report above**. Consider:",
        "   - **CVE presence and severity** — Removing a vulnerable library is high-value",
        "   - **Dominance signals** — If one library has clear/lean dominance, it indicates actual usage",
        "   - **Library provenance** — Is one a transitive dependency? Original vs. re-packaged?",
        "   - **Scope impact** — main scope is higher risk than test-only",
        "   - **Unique class usage** — If zero on both sides (inconclusive), no strong technical signal",
        "   - **Pinned dependencies** — MUST NOT recommend removing pinned libraries",
        "   - **Library maturity** — Active maintenance, community support, modern vs. legacy",
        "",
        "4. **Confidence**: ",
        "   - `HIGH` — Strong evidence supports the recommendation",
        "   - `MEDIUM` — Moderate evidence; some ambiguity",
        "   - `LOW` — Mostly judgment-based; limited technical evidence",
        "",
        "5. **Risk Assessment**:",
        "   - **Removal risk** — What could break if the library is removed?",
        "   - **CVE risk** — Security impact of keeping vs. removing",
        "   - **Scope impact** — Which build scopes are affected?",
        "   - **Affected source files** — How many files need potential changes?",
        "",
        "6. **Migration Steps**: Provide concrete, ordered steps to resolve the conflict safely.",
        "",
        "7. **Facade Suggestion** (optional): If unifying the APIs would simplify future changes, suggest:",
        "   - Facade class name and package",
        "   - Method mappings from current library calls to facade methods",
        "",
        "### Critical Rules",
        "",
        "- **Pinned Dependencies**: If a library is marked as [PINNED], you MUST NOT recommend removing it. ",
        "  Instead, recommend removing the OTHER library, or use KEEP_BOTH/ARCHITECTURAL_DECISION_NEEDED.",
        "- **Evidence-Based**: Every recommendation must cite specific evidence from the conflict data.",
        "- **Inconclusive Signals**: When dominance is INCONCLUSIVE (uniqueUsed = 0 on both sides), ",
        "  rely on CVE risk, library provenance, and architectural considerations.",
        "",
        "## Expected Output Format",
        "",
        "Return your analysis as a **single valid JSON object** matching this schema. ",
        "**Do NOT include markdown code fences, explanatory text, or any other formatting around the JSON.**",
        "",
        "```json",
        schema_json,
        "```",
        "",
        "**Important**: Return ONLY the JSON object. No markdown formatting. No explanations before or after.",
    ]

    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Prompt Assembler
# ---------------------------------------------------------------------------
def build_prompt(
    report: dict[str, Any],
    pinned_deps: list[str],
    schema_path: Path,
    max_usage_locations: int = 5
) -> str:
    """
    Assemble the complete prompt from all sections.

    Args:
        report: Focused DepSurgeon report (Track A output)
        pinned_deps: List of pinned dependency patterns
        schema_path: Path to track_b_schema.json
        max_usage_locations: Max usage locations to show per class

    Returns:
        Complete markdown prompt text
    """
    # Handle zero-conflict edge case
    overview = report.get("overview", {})
    total_conflicts = overview.get("totalConflicts", 0)

    if total_conflicts == 0:
        project = report.get("metadata", {}).get("project", {})
        return f"""# DepSurgeon Track B — No Analysis Needed

## Project: {project.get('name', 'unknown')}

No duplicate class conflicts were detected in this project. No AI analysis is required.

**Conflicts found**: 0
**Analysis date**: {date.today().isoformat()}
"""

    # Load schema
    schema_json = load_json(schema_path)
    schema_text = json.dumps(schema_json, indent=2)

    # Build sections
    sections = []

    sections.append(build_header_section(report))
    sections.append(build_constraints_section(pinned_deps))

    # Conflicts with CVEs first (high priority)
    conflicts_with_cves = report.get("conflictsWithVulnerabilities", [])
    conflicts_without_cves = report.get("conflictsWithoutVulnerabilities", [])
    all_conflicts = conflicts_with_cves + conflicts_without_cves

    for i, conflict in enumerate(all_conflicts, start=1):
        sections.append(build_conflict_section(
            conflict, i, total_conflicts, pinned_deps, max_usage_locations
        ))

    sections.append(build_instructions_section(schema_text))

    return "\n".join(sections)


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
def main():
    parser = argparse.ArgumentParser(
        description="Build Track B AI analysis prompt from Track A focused report"
    )
    parser.add_argument(
        "--report",
        type=Path,
        required=True,
        help="Path to depsurgeon-focused-report.json"
    )
    parser.add_argument(
        "--pinned",
        type=Path,
        help="Path to pinned-dependencies.json (optional)"
    )
    parser.add_argument(
        "--output",
        type=Path,
        help="Output path for track-b-prompt.md (default: stdout)"
    )
    parser.add_argument(
        "--max-locations",
        type=int,
        default=5,
        help="Maximum usage locations to display per duplicate class (default: 5)"
    )

    args = parser.parse_args()

    # Load inputs
    report = load_json(args.report)
    pinned_deps = load_pinned_dependencies(args.pinned)

    # Find schema (should be in same directory as this script)
    script_dir = Path(__file__).parent
    schema_path = script_dir / "track_b_schema.json"

    if not schema_path.exists():
        raise FileNotFoundError(f"Schema file not found: {schema_path}")

    # Build prompt
    prompt = build_prompt(report, pinned_deps, schema_path, args.max_locations)

    # Output
    if args.output:
        args.output.write_text(prompt, encoding='utf-8')
        print(f"Track B prompt written to: {args.output}")
    else:
        print(prompt)


if __name__ == "__main__":
    main()
