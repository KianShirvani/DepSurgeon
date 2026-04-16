"""
Duplicate Class Usage Analyzer — DepSurgeon Track A

Reads existing plugin intermediates (duplicate-classes, exploded-jars,
exploding-bytecode) for both main and test scopes.  For every duplicate-class
conflict pair it computes per-library usage stats and a dominance signal so
developers can see which library "owns" the codebase today.

Outputs
-------
duplicate-class-usage-stats.json   – machine-readable per-conflict stats
duplicate-class-usage-stats.html   – interactive HTML report with usage locations
"""

from __future__ import annotations

import argparse
import gzip
import json
import os
from datetime import date, datetime
from pathlib import Path
from typing import Any

# ---------------------------------------------------------------------------
# Path helpers
# ---------------------------------------------------------------------------
SCOPES = ["main", "test"]

# Global variable that will be set by command-line args or auto-detected
REPORT_BASE: Path = None  # type: ignore

def get_report_base(build_dir: Path | None = None) -> Path:
    """Determine the base path for dependency analysis reports."""
    if build_dir:
        # Use the provided build directory
        return build_dir / "reports" / "dependency-analysis"

    # Check if we're in a sample_outputs directory
    cwd = Path.cwd()
    if (cwd / "main" / "intermediates").exists():
        # Already in the dependency-analysis directory
        return cwd
    elif (cwd / "dependency-analysis" / "main" / "intermediates").exists():
        # In project sample directory
        return cwd / "dependency-analysis"
    else:
        # Assume standard Gradle build output
        return Path("build/reports/dependency-analysis")

def _dup_path(scope: str) -> Path:
    return REPORT_BASE / scope / "intermediates" / "duplicate-classes-compile.json"

def _jars_path(scope: str) -> Path:
    # Try gzipped version first (newer dependency-analysis versions), fallback to uncompressed
    gz_path = REPORT_BASE / scope / "intermediates" / "exploded-jars.json.gz"
    if gz_path.exists():
        return gz_path
    return REPORT_BASE / scope / "intermediates" / "exploded-jars.json"

def _bytecode_path(scope: str) -> Path:
    return REPORT_BASE / scope / "intermediates" / "exploding-bytecode.json"

def _source_path(scope: str) -> Path:
    return REPORT_BASE / scope / "intermediates" / "exploded-source.json"


# ---------------------------------------------------------------------------
# Loaders
# ---------------------------------------------------------------------------
def load_json(path: Path) -> Any:
    if not path.exists():
        return []

    # Handle gzipped files
    if path.suffix == '.gz':
        with gzip.open(path, 'rt', encoding='utf-8') as fh:
            return json.load(fh)
    else:
        with open(path, encoding='utf-8') as fh:
            return json.load(fh)


def _dep_key(dep: dict) -> str:
    """Return 'group:artifact:version' from a duplicate-classes dependency entry."""
    # Handle both external dependencies (with resolvedVersion) and project dependencies (with resolvedProject)
    if 'resolvedVersion' in dep:
        return f"{dep['identifier']}:{dep['resolvedVersion']}"
    elif 'resolvedProject' in dep:
        # For project dependencies, use the identifier without version
        return f"{dep['identifier']}:project"
    else:
        # Fallback
        return dep.get('identifier', 'unknown')


# ---------------------------------------------------------------------------
# 1.  Discover which library pairs have duplicate classes
#     duplicate-classes-compile.json only contains classes that are actually
#     *referenced* in bytecode — it is a usage-filtered list, not a complete
#     inventory intersection.  We use it here solely to discover which pairs
#     collide.  The true duplicate set for each pair is computed later from
#     the full JAR inventories (see _intersect_all / run).
# ---------------------------------------------------------------------------
def extract_conflict_pairs(scope: str) -> set[frozenset[str]]:
    """Return the set of library-pair frozensets that the plugin flagged."""
    raw: list[dict] = load_json(_dup_path(scope))
    pairs: set[frozenset[str]] = set()
    for entry in raw:
        # Convert each dependency to 'group:artifact:version' and store as a pair
        # frozenset ensures pairs are unordered (A,B) == (B,A)
        pairs.add(frozenset(_dep_key(d) for d in entry["dependencies"]))
    return pairs


# ---------------------------------------------------------------------------
# 2.  Build class inventory per dependency
#     exploded-jars.json: list of { coordinates: {identifier, resolvedVersion},
#                                   binaryClasses: [{className: ...}, ...] }
# ---------------------------------------------------------------------------
def build_inventory(scope: str) -> dict[str, set[str]]:
    """Returns { 'group:artifact:version' : {className, ...} }"""
    raw: list[dict] = load_json(_jars_path(scope))
    inv: dict[str, set[str]] = {}
    for entry in raw:
        key = _dep_key(entry["coordinates"])
        # Extract all class names from this JAR's binaryClasses list
        inv[key] = {c["className"] for c in entry.get("binaryClasses", [])}
    return inv


# ---------------------------------------------------------------------------
# 3.  Build set of all classes referenced by project bytecode
#     exploding-bytecode.json: list of per-class entries with fields:
#       nonAnnotationClasses, annotationClasses, invisibleAnnotationClasses,
#       superClass, interfaces, binaryClassAccesses (keys use '/' separators)
# ---------------------------------------------------------------------------
def build_referenced_classes(scope: str) -> set[str]:
    """Aggregate all classes that appear in project bytecode (usage signal)."""
    raw: list[dict] = load_json(_bytecode_path(scope))
    refs: set[str] = set()
    for entry in raw:
        # Collect all types of class references from bytecode analysis
        refs.update(entry.get("nonAnnotationClasses", []))
        refs.update(entry.get("annotationClasses", []))
        refs.update(entry.get("invisibleAnnotationClasses", []))
        if entry.get("superClass"):
            refs.add(entry["superClass"])
        refs.update(entry.get("interfaces", []))
        # binaryClassAccesses keys are slash-separated; convert to dot notation
        for slash_key in entry.get("binaryClassAccesses", {}):
            refs.add(slash_key.replace("/", "."))
    return refs


# ---------------------------------------------------------------------------
# 4.  Build usage location mappings
# ---------------------------------------------------------------------------
def build_usage_locations(scope: str) -> dict[str, list[dict[str, Any]]]:
    """
    Returns mapping: {className -> [usage locations]}

    Each location contains:
        - source_file: relative path to .java source
        - project_class: the project class that uses the duplicate
        - usage_type: "import" or "bytecode_reference"
        - details: additional context (e.g., methods called)
    """
    bytecode_data: list[dict] = load_json(_bytecode_path(scope))
    source_data: list[dict] = load_json(_source_path(scope))

    # Build source import index: {className -> [list of source files that import it]}
    import_index: dict[str, list[dict]] = {}
    for src_entry in source_data:
        project_class = src_entry.get("className", "")
        source_file = src_entry.get("relativePath", "")
        for imported_class in src_entry.get("imports", []):
            if imported_class not in import_index:
                import_index[imported_class] = []
            import_index[imported_class].append({
                "source_file": source_file,
                "project_class": project_class,
                "usage_type": "import"
            })

    # Build bytecode reference index: {className -> [project classes + methods]}
    bytecode_index: dict[str, list[dict]] = {}
    for bc_entry in bytecode_data:
        project_class = bc_entry.get("className", "")
        source_file = bc_entry.get("sourceFile", "unknown")
        relative_path = bc_entry.get("relativePath", "")

        # Track all referenced classes from this project class
        referenced_classes = set()
        referenced_classes.update(bc_entry.get("nonAnnotationClasses", []))
        referenced_classes.update(bc_entry.get("annotationClasses", []))
        referenced_classes.update(bc_entry.get("invisibleAnnotationClasses", []))
        if bc_entry.get("superClass"):
            referenced_classes.add(bc_entry["superClass"])
        referenced_classes.update(bc_entry.get("interfaces", []))

        # Track method-level accesses
        method_accesses: dict[str, list[dict]] = {}
        for slash_class, accesses in bc_entry.get("binaryClassAccesses", {}).items():
            dot_class = slash_class.replace("/", ".")
            referenced_classes.add(dot_class)
            method_accesses[dot_class] = accesses

        # Record usage locations
        for ref_class in referenced_classes:
            if ref_class not in bytecode_index:
                bytecode_index[ref_class] = []

            location = {
                "source_file": source_file,
                "project_class": project_class,
                "class_file": relative_path,
                "usage_type": "bytecode_reference"
            }

            # Add method details if available
            if ref_class in method_accesses:
                location["methods"] = method_accesses[ref_class]

            bytecode_index[ref_class].append(location)

    # Merge both indices
    usage_locations: dict[str, list[dict]] = {}

    # Add import locations
    for class_name, locations in import_index.items():
        if class_name not in usage_locations:
            usage_locations[class_name] = []
        usage_locations[class_name].extend(locations)

    # Add bytecode locations (deduplicate by project_class)
    for class_name, locations in bytecode_index.items():
        if class_name not in usage_locations:
            usage_locations[class_name] = []

        # Deduplicate: only add if not already present from imports
        existing_classes = {loc["project_class"] for loc in usage_locations[class_name]}
        for loc in locations:
            if loc["project_class"] not in existing_classes:
                usage_locations[class_name].append(loc)

    return usage_locations


# ---------------------------------------------------------------------------
# 5.  Compute stats for one conflict pair
# ---------------------------------------------------------------------------
def _round2(value: float) -> float:
    return round(value, 3)


def compute_conflict_stats(
    dep_keys: frozenset[str],
    duplicate_classes: list[str],
    inventory: dict[str, set[str]],
    referenced: set[str],
    usage_locations: dict[str, list[dict]],
) -> dict[str, Any]:
    """
    For each library in the conflict pair return:
        total_classes     – total classes in the JAR
        used_classes      – classes referenced by project bytecode
        used_pct          – used_classes / total_classes
        duplicate_classes – number of colliding class names in this conflict
        duplicate_used    – how many of those colliding classes are referenced
        unique_used       – classes referenced that exist ONLY in this library

    Also computes the dominance signal across the pair.
    Includes usage locations per library showing WHERE duplicates are used.
    """
    dep_list = sorted(dep_keys)  # deterministic ordering
    dup_set = set(duplicate_classes)

    # Per-library class sets (from inventory)
    lib_classes: dict[str, set[str]] = {}
    for dep in dep_list:
        lib_classes[dep] = inventory.get(dep, set())

    # --- Calculate per-library statistics ---
    stats: dict[str, Any] = {}
    unique_usage_by_lib: dict[str, dict[str, list[dict]]] = {}

    for dep in dep_list:
        all_classes = lib_classes[dep]
        total = len(all_classes)
        # Classes from this JAR that are actually used by project bytecode
        used = all_classes & referenced

        # Calculate unique classes: exist in THIS library but not in conflict partner(s)
        # This is the KEY metric for dominance — shows unique dependency on this library
        others = set()
        for other_dep in dep_list:
            if other_dep != dep:
                others |= lib_classes[other_dep]
        unique_classes = all_classes - others
        unique_used = unique_classes & referenced

        stats[dep] = {
            "total_classes": total,
            "used_classes": len(used),
            "used_pct": _round2(len(used) / total) if total > 0 else 0.0,
            "duplicate_classes": len(dup_set),
            "duplicate_used": len(dup_set & referenced),
            "unique_used": len(unique_used),  # Drives dominance signal
        }

        # Track unique class usage locations
        unique_usage_by_lib[dep] = {}
        for unique_class in unique_used:
            if unique_class in usage_locations:
                unique_usage_by_lib[dep][unique_class] = usage_locations[unique_class]

    # --- Dominance signal: which library does the codebase truly depend on? ---
    # Compare unique_used counts — higher count = stronger dependency
    unique_used_counts = {dep: stats[dep]["unique_used"] for dep in dep_list}
    total_unique = sum(unique_used_counts.values())

    if total_unique == 0:
        # Both libraries only provide duplicate classes, no unique usage signal
        dominance = {
            "status": "inconclusive",
            "reason": "No unique-class usage on either side. "
                      "Decision must be architectural or policy-driven.",
        }
    else:
        # Identify library with most unique-class usage
        dominant = max(unique_used_counts, key=unique_used_counts.get)  # type: ignore[arg-type]
        dominant_share = _round2(unique_used_counts[dominant] / total_unique)
        # Threshold: ≥70% = clear dominance, <70% = lean towards dominant
        dominance = {
            "status": "clear" if dominant_share >= 0.7 else "lean",
            "dominant_library": dominant,
            "dominant_share": dominant_share,
            "reason": f"{dominant} accounts for {dominant_share*100:.1f}% of unique-class usage.",
        }

    # Add usage locations organized by library
    per_library_usage: dict[str, dict[str, list[dict]]] = {}
    for dep in dep_list:
        per_library_usage[dep] = {}
        # Only include duplicate classes that this library provides
        for dup_class in duplicate_classes:
            if dup_class in lib_classes[dep] and dup_class in usage_locations:
                per_library_usage[dep][dup_class] = usage_locations[dup_class]

    return {
        "stats": stats,
        "dominance": dominance,
        "per_library_usage": per_library_usage,
        "unique_usage": unique_usage_by_lib,
    }


# ---------------------------------------------------------------------------
# 5.  Orchestrate across scopes, merge conflicts that span main+test
# ---------------------------------------------------------------------------
def _intersect_all(sets: list[set[str]]) -> set[str]:
    """Union of all pairwise intersections — classes present in 2+ sets.

    For a conflict pair [A, B], returns A ∩ B (the duplicate classes).
    For 3+ libraries, returns (A∩B) ∪ (A∩C) ∪ (B∩C) — all duplicated classes.
    """
    result: set[str] = set()
    for i in range(len(sets)):
        for j in range(i + 1, len(sets)):
            result |= sets[i] & sets[j]
    return result


def run() -> dict[str, Any]:
    """Main orchestration: load data, merge scopes, compute conflict stats."""

    # --- Step 1: Load all data for each scope (main, test) ---
    scoped_pairs: dict[str, set[frozenset[str]]] = {}
    scoped_inventory: dict[str, dict[str, set[str]]] = {}
    scoped_refs: dict[str, set[str]] = {}
    scoped_locations: dict[str, dict[str, list[dict]]] = {}

    for scope in SCOPES:
        scoped_pairs[scope] = extract_conflict_pairs(scope)
        scoped_inventory[scope] = build_inventory(scope)
        scoped_refs[scope] = build_referenced_classes(scope)
        scoped_locations[scope] = build_usage_locations(scope)

    # --- Step 2: Merge conflicts across scopes ---
    # A conflict in main OR test is still a conflict for the project
    all_pairs: set[frozenset[str]] = set()
    for scope in SCOPES:
        all_pairs |= scoped_pairs[scope]

    conflicts_out: list[dict[str, Any]] = []

    # --- Step 3: Process each conflict pair ---
    for pair in sorted(all_pairs, key=lambda s: sorted(s)):
        # Identify which scopes (main/test/both) contain this conflict
        present_scopes = [s for s in SCOPES if pair in scoped_pairs[s]]
        dep_list = sorted(pair)

        # Compute the COMPLETE duplicate set from JAR inventories (not just used classes)
        # Use the first scope that discovered the pair — both libraries are guaranteed to be
        # on that classpath, and class names in JARs are scope-independent.
        ref_scope = present_scopes[0]
        lib_sets = [scoped_inventory[ref_scope].get(dep, set()) for dep in dep_list]
        all_dup_classes: set[str] = _intersect_all(lib_sets)

        # Track which duplicates are actually referenced in ANY scope (usage signal)
        referenced_dups: set[str] = set()
        for scope in present_scopes:
            referenced_dups |= all_dup_classes & scoped_refs[scope]

        # Compute detailed stats + dominance independently for each scope
        per_scope: dict[str, Any] = {}
        for scope in present_scopes:
            per_scope[scope] = compute_conflict_stats(
                dep_keys=pair,
                duplicate_classes=list(all_dup_classes),
                inventory=scoped_inventory[scope],
                referenced=scoped_refs[scope],
                usage_locations=scoped_locations[scope],
            )

        conflicts_out.append({
            "libraries": dep_list,
            "scopes": present_scopes,
            "duplicate_class_names": sorted(all_dup_classes),
            "duplicate_used_names": sorted(referenced_dups),
            "per_scope": per_scope,
        })

    return {
        "generatedAt": date.today().isoformat(),
        "conflicts": conflicts_out,
    }


# ---------------------------------------------------------------------------
# 6.  HTML renderer
# ---------------------------------------------------------------------------
def render_html(report: dict[str, Any]) -> str:
    """Render interactive HTML report with collapsible sections and color coding."""

    # Count totals for dashboard
    total_conflicts = len(report["conflicts"])
    total_dup_classes_used = sum(len(c.get("duplicate_used_names", [])) for c in report["conflicts"])
    all_files = set()
    for conflict in report["conflicts"]:
        for scope in conflict["scopes"]:
            scope_data = conflict["per_scope"][scope]
            for lib_usage in scope_data.get("per_library_usage", {}).values():
                for locations in lib_usage.values():
                    for loc in locations:
                        all_files.add(loc.get("source_file", ""))
    total_files = len(all_files)

    html = f"""<!DOCTYPE html>
<html>
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Duplicate Class Usage Analysis</title>
    <style>
        * {{ box-sizing: border-box; }}
        body {{ font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; line-height: 1.6; margin: 0; padding: 20px; background: #f5f5f5; }}
        .container {{ max-width: 1400px; margin: 0 auto; background: white; padding: 30px; border-radius: 8px; box-shadow: 0 2px 4px rgba(0,0,0,0.1); }}
        h1 {{ color: #333; border-bottom: 3px solid #007bff; padding-bottom: 10px; }}
        .meta {{ color: #666; font-size: 0.9em; margin-bottom: 20px; }}
        .dashboard {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); gap: 15px; margin: 20px 0; }}
        .metric-card {{ background: linear-gradient(135deg, #667eea 0%, #764ba2 100%); color: white; padding: 20px; border-radius: 8px; text-align: center; }}
        .metric-value {{ font-size: 2em; font-weight: bold; margin: 10px 0; }}
        .metric-label {{ font-size: 0.9em; opacity: 0.9; }}
        .conflict {{ background: #fff; border: 1px solid #ddd; border-radius: 8px; margin: 20px 0; overflow: hidden; }}
        .conflict-header {{ padding: 20px; cursor: pointer; background: #f8f9fa; border-bottom: 2px solid #ddd; }}
        .conflict-header:hover {{ background: #e9ecef; }}
        .conflict-title {{ font-size: 1.2em; font-weight: bold; color: #333; margin: 0 0 10px 0; }}
        .conflict-summary {{ color: #666; font-size: 0.9em; }}
        .badge {{ display: inline-block; padding: 4px 12px; border-radius: 12px; font-size: 0.85em; font-weight: bold; margin-left: 10px; }}
        .badge-clear {{ background: #28a745; color: white; }}
        .badge-lean {{ background: #ffc107; color: #333; }}
        .badge-inconclusive {{ background: #dc3545; color: white; }}
        .conflict-body {{ padding: 20px; display: none; }}
        .conflict-body.show {{ display: block; }}
        table {{ width: 100%; border-collapse: collapse; margin: 15px 0; }}
        th, td {{ padding: 12px; text-align: left; border-bottom: 1px solid #ddd; }}
        th {{ background: #f8f9fa; font-weight: 600; color: #333; }}
        tr:hover {{ background: #f8f9fa; }}
        .scope-section {{ margin: 20px 0; padding: 15px; background: #f8f9fa; border-radius: 6px; }}
        .locations {{ margin: 15px 0; }}
        .class-location {{ background: white; border-left: 4px solid #007bff; padding: 15px; margin: 10px 0; border-radius: 4px; }}
        .class-name {{ font-weight: bold; color: #007bff; font-family: monospace; font-size: 1.1em; margin-bottom: 10px; }}
        .usage-item {{ margin: 8px 0; padding: 8px; background: #f8f9fa; border-radius: 4px; }}
        .file-path {{ color: #28a745; font-family: monospace; font-size: 0.9em; }}
        .usage-type {{ display: inline-block; padding: 2px 8px; background: #6c757d; color: white; border-radius: 3px; font-size: 0.8em; margin-left: 5px; }}
        .methods {{ color: #6c757d; font-size: 0.85em; margin-top: 4px; font-family: monospace; }}
        .toggle-icon {{ float: right; transition: transform 0.3s; }}
        .toggle-icon.rotated {{ transform: rotate(90deg); }}
        .search-box {{ width: 100%; padding: 10px; margin: 15px 0; border: 2px solid #ddd; border-radius: 4px; font-size: 1em; }}
        details {{ margin: 10px 0; }}
        summary {{ cursor: pointer; padding: 10px; background: #f8f9fa; border-radius: 4px; font-weight: 500; }}
        summary:hover {{ background: #e9ecef; }}
    </style>
</head>
<body>
    <div class="container">
        <h1>📊 Duplicate Class Usage Analysis</h1>
        <div class="meta">
            <strong>Generated:</strong> {report['generatedAt']} |
            <strong>Source:</strong> Track A plugin intermediates (bytecode + source analysis)
"""

    # Add multi-module info if present
    if "mode" in report and report["mode"] == "multi-module":
        html += f"""
            <br><strong>Mode:</strong> Multi-Module ({report.get('moduleCount', 0)} modules) |
            <strong>Modules:</strong> {', '.join(report.get('modules', []))}
"""

    html += f"""
        </div>

        <div class="dashboard">
            <div class="metric-card">
                <div class="metric-label">Conflicts Found</div>
                <div class="metric-value">{total_conflicts}</div>
            </div>
            <div class="metric-card">
                <div class="metric-label">Duplicate Classes Used</div>
                <div class="metric-value">{total_dup_classes_used}</div>
            </div>
            <div class="metric-card">
                <div class="metric-label">Files Affected</div>
                <div class="metric-value">{total_files}</div>
            </div>
"""

    # Add module count metric if multi-module
    if "mode" in report and report["mode"] == "multi-module":
        html += f"""
            <div class="metric-card">
                <div class="metric-label">Modules Analyzed</div>
                <div class="metric-value">{report.get('moduleCount', 0)}</div>
            </div>
"""

    html += """        </div>

        <input type="text" class="search-box" id="searchBox" placeholder="🔍 Search by class name, file path, or library..." onkeyup="filterContent()">
"""

    for idx, conflict in enumerate(report["conflicts"]):
        libs = conflict["libraries"]
        total_dups = len(conflict["duplicate_class_names"])
        used_dups = len(conflict.get("duplicate_used_names", []))
        affected_modules = conflict.get("affected_modules", [])

        html += f"""
        <div class="conflict" id="conflict-{idx}">
            <div class="conflict-header" onclick="toggleConflict({idx})">
                <div class="conflict-title">
                    <span class="toggle-icon" id="icon-{idx}">▶</span>
                    {libs[0]} <strong>vs</strong> {libs[1]}
                </div>
                <div class="conflict-summary">
                    {total_dups} duplicate classes total • {used_dups} actually used • Scopes: {', '.join(conflict['scopes'])}
"""

        # Add affected modules if present
        if affected_modules:
            html += f"""<br>Modules affected: {', '.join(affected_modules)}"""

        html += f"""
                </div>
            </div>
            <div class="conflict-body" id="body-{idx}">
"""

        for scope in conflict["scopes"]:
            scope_data = conflict["per_scope"][scope]
            dom = scope_data["dominance"]

            # Dominance badge
            if dom["status"] == "inconclusive":
                badge_class = "badge-inconclusive"
                badge_text = "INCONCLUSIVE"
            elif dom["status"] == "clear":
                badge_class = "badge-clear"
                badge_text = f"CLEAR → {dom['dominant_library'].split(':')[1]}"
            else:
                badge_class = "badge-lean"
                badge_text = f"LEAN → {dom['dominant_library'].split(':')[1]}"

            html += f"""
                <div class="scope-section">
                    <h3>Scope: {scope.upper()}
                        <span class="badge {badge_class}">{badge_text}</span>
                    </h3>
"""

            # Stats table
            html += """
                    <table>
                        <thead>
                            <tr>
                                <th>Metric</th>
"""
            for lib in libs:
                lib_short = lib.split(':')[1]
                html += f"                                <th>{lib_short}</th>\n"

            html += """                            </tr>
                        </thead>
                        <tbody>
"""

            metrics = [
                ("Total classes in JAR", "total_classes"),
                ("Used classes (bytecode refs)", "used_classes"),
                ("Usage %", "used_pct"),
                ("Duplicate classes", "duplicate_classes"),
                ("Duplicate classes used", "duplicate_used"),
                ("Unique classes used", "unique_used"),
            ]

            for label, key in metrics:
                html += f"                            <tr><td>{label}</td>"
                for lib in libs:
                    val = scope_data["stats"][lib][key]
                    if key == "used_pct":
                        html += f"<td>{val*100:.1f}%</td>"
                    else:
                        html += f"<td>{val}</td>"
                html += "</tr>\n"

            html += """                        </tbody>
                    </table>
"""

            # Unique class usage locations
            unique_usage = scope_data.get("unique_usage", {})
            if unique_usage:
                for lib in libs:
                    lib_unique = unique_usage.get(lib, {})
                    if lib_unique:
                        lib_short = lib.split(':')[1]
                        html += f"""
                    <details>
                        <summary>✨ Unique Classes from {lib_short} ({len(lib_unique)} classes used)</summary>
                        <div class="locations">
                            <p style="color: #666; font-size: 0.9em; margin-bottom: 10px;">
                                These classes exist ONLY in {lib_short} and are used by the codebase.
                                This drives the dominance signal.
                            </p>
"""
                        for unique_class in sorted(lib_unique.keys()):
                            locations = lib_unique[unique_class]
                            html += f"""
                            <div class="class-location">
                                <div class="class-name">{unique_class}</div>
"""
                            for loc in locations:
                                project_class = loc.get("project_class", "unknown")
                                source_file = loc.get("source_file", "unknown")
                                usage_type = loc.get("usage_type", "unknown")
                                module = loc.get("module", "")

                                html += f"""
                                <div class="usage-item">
                                    <strong>{project_class}</strong>
                                    <span class="usage-type">{usage_type}</span>
"""
                                if module:
                                    html += f"""                                    <span class="usage-type" style="background: #17a2b8;">{module}</span>\n"""

                                html += f"""                                    <div class="file-path">{source_file}</div>
"""
                                methods = loc.get("methods", [])
                                if methods:
                                    method_names = [m.get('name', '?') for m in methods[:5]]
                                    if len(methods) > 5:
                                        html += f"                                    <div class=\"methods\">Methods: {', '.join(method_names)} + {len(methods)-5} more</div>\n"
                                    else:
                                        html += f"                                    <div class=\"methods\">Methods: {', '.join(method_names)}</div>\n"

                                html += "                                </div>\n"

                            html += "                            </div>\n"

                        html += """                        </div>
                    </details>
"""

            # Usage locations
            per_lib_usage = scope_data.get("per_library_usage", {})
            if per_lib_usage:
                # Collect all unique duplicate classes used
                all_dup_classes_in_scope = set()
                for lib_usage in per_lib_usage.values():
                    all_dup_classes_in_scope.update(lib_usage.keys())

                html += f"""
                    <details>
                        <summary>📍 Usage Locations ({len(all_dup_classes_in_scope)} duplicate classes used)</summary>
                        <div class="locations">
"""

                # Show locations per duplicate class (not per library to avoid duplication)
                for dup_class in sorted(all_dup_classes_in_scope):
                    # Get locations from first library that has this class
                    locations = None
                    for lib_usage in per_lib_usage.values():
                        if dup_class in lib_usage:
                            locations = lib_usage[dup_class]
                            break

                    if locations:
                        html += f"""
                            <div class="class-location">
                                <div class="class-name">{dup_class}</div>
"""
                        for loc in locations:
                            project_class = loc.get("project_class", "unknown")
                            source_file = loc.get("source_file", "unknown")
                            usage_type = loc.get("usage_type", "unknown")
                            module = loc.get("module", "")

                            html += f"""
                                <div class="usage-item">
                                    <strong>{project_class}</strong>
                                    <span class="usage-type">{usage_type}</span>
"""
                            if module:
                                html += f"""                                    <span class="usage-type" style="background: #17a2b8;">{module}</span>\n"""

                            html += f"""                                    <div class="file-path">{source_file}</div>
"""

                            methods = loc.get("methods", [])
                            if methods:
                                method_names = [m.get('name', '?') for m in methods[:5]]
                                if len(methods) > 5:
                                    html += f"                                    <div class=\"methods\">Methods: {', '.join(method_names)} + {len(methods)-5} more</div>\n"
                                else:
                                    html += f"                                    <div class=\"methods\">Methods: {', '.join(method_names)}</div>\n"

                            html += "                                </div>\n"

                        html += "                            </div>\n"

                html += """                        </div>
                    </details>
"""

            html += "                </div>\n"

        html += """            </div>
        </div>
"""

    html += """
    </div>

    <script>
        function toggleConflict(idx) {
            const body = document.getElementById('body-' + idx);
            const icon = document.getElementById('icon-' + idx);
            body.classList.toggle('show');
            icon.classList.toggle('rotated');
        }

        function filterContent() {
            const searchTerm = document.getElementById('searchBox').value.toLowerCase();
            const conflicts = document.querySelectorAll('.conflict');

            conflicts.forEach(conflict => {
                const text = conflict.textContent.toLowerCase();
                if (text.includes(searchTerm)) {
                    conflict.style.display = 'block';
                } else {
                    conflict.style.display = 'none';
                }
            });
        }
    </script>
</body>
</html>"""

    return html


# ---------------------------------------------------------------------------
# 7. Multi-Module Support Functions
# ---------------------------------------------------------------------------
def get_module_name(build_dir: Path) -> str:
    """Extract module name from build directory path."""
    # build_dir is typically /path/to/module/build
    return build_dir.parent.name if build_dir.name == "build" else build_dir.name


def extract_conflict_pairs_from_dir(build_dir: Path, scope: str) -> set[frozenset[str]]:
    """Extract conflict pairs from a specific build directory."""
    report_base = build_dir / "reports" / "dependency-analysis"
    dup_file = report_base / scope / "intermediates" / "duplicate-classes-compile.json"
    raw: list[dict] = load_json(dup_file)
    pairs: set[frozenset[str]] = set()
    for entry in raw:
        pairs.add(frozenset(_dep_key(d) for d in entry["dependencies"]))
    return pairs


def build_inventory_from_dir(build_dir: Path, scope: str) -> dict[str, set[str]]:
    """Build class inventory from a specific build directory."""
    report_base = build_dir / "reports" / "dependency-analysis"
    # Try gzipped version first (newer dependency-analysis versions), fallback to uncompressed
    jars_file = report_base / scope / "intermediates" / "exploded-jars.json.gz"
    if not jars_file.exists():
        jars_file = report_base / scope / "intermediates" / "exploded-jars.json"
    raw: list[dict] = load_json(jars_file)
    inv: dict[str, set[str]] = {}
    for entry in raw:
        key = _dep_key(entry["coordinates"])
        inv[key] = {c["className"] for c in entry.get("binaryClasses", [])}
    return inv


def build_referenced_classes_from_dir(build_dir: Path, scope: str) -> set[str]:
    """Build referenced classes from a specific build directory."""
    report_base = build_dir / "reports" / "dependency-analysis"
    bytecode_file = report_base / scope / "intermediates" / "exploding-bytecode.json"
    raw: list[dict] = load_json(bytecode_file)
    refs: set[str] = set()
    for entry in raw:
        refs.update(entry.get("nonAnnotationClasses", []))
        refs.update(entry.get("annotationClasses", []))
        refs.update(entry.get("invisibleAnnotationClasses", []))
        if entry.get("superClass"):
            refs.add(entry["superClass"])
        refs.update(entry.get("interfaces", []))
        for slash_key in entry.get("binaryClassAccesses", {}):
            refs.add(slash_key.replace("/", "."))
    return refs


def build_usage_locations_from_dir(build_dir: Path, scope: str) -> dict[str, list[dict[str, Any]]]:
    """Build usage locations from a specific build directory."""
    report_base = build_dir / "reports" / "dependency-analysis"
    bytecode_file = report_base / scope / "intermediates" / "exploding-bytecode.json"
    source_file = report_base / scope / "intermediates" / "exploded-source.json"

    bytecode_data: list[dict] = load_json(bytecode_file)
    source_data: list[dict] = load_json(source_file)

    # Same logic as build_usage_locations but with explicit file paths
    import_index: dict[str, list[dict]] = {}
    for src_entry in source_data:
        project_class = src_entry.get("className", "")
        source_file_path = src_entry.get("relativePath", "")
        for imported_class in src_entry.get("imports", []):
            if imported_class not in import_index:
                import_index[imported_class] = []
            import_index[imported_class].append({
                "source_file": source_file_path,
                "project_class": project_class,
                "usage_type": "import"
            })

    bytecode_index: dict[str, list[dict]] = {}
    for bc_entry in bytecode_data:
        project_class = bc_entry.get("className", "")
        source_file_path = bc_entry.get("sourceFile", "unknown")
        relative_path = bc_entry.get("relativePath", "")

        referenced_classes = set()
        referenced_classes.update(bc_entry.get("nonAnnotationClasses", []))
        referenced_classes.update(bc_entry.get("annotationClasses", []))
        referenced_classes.update(bc_entry.get("invisibleAnnotationClasses", []))
        if bc_entry.get("superClass"):
            referenced_classes.add(bc_entry["superClass"])
        referenced_classes.update(bc_entry.get("interfaces", []))

        method_accesses: dict[str, list[dict]] = {}
        for slash_class, accesses in bc_entry.get("binaryClassAccesses", {}).items():
            dot_class = slash_class.replace("/", ".")
            referenced_classes.add(dot_class)
            method_accesses[dot_class] = accesses

        for ref_class in referenced_classes:
            if ref_class not in bytecode_index:
                bytecode_index[ref_class] = []

            location = {
                "source_file": source_file_path,
                "project_class": project_class,
                "class_file": relative_path,
                "usage_type": "bytecode_reference"
            }

            if ref_class in method_accesses:
                location["methods"] = method_accesses[ref_class]

            bytecode_index[ref_class].append(location)

    # Merge both indices
    usage_locations: dict[str, list[dict]] = {}
    for class_name, locations in import_index.items():
        if class_name not in usage_locations:
            usage_locations[class_name] = []
        usage_locations[class_name].extend(locations)

    for class_name, locations in bytecode_index.items():
        if class_name not in usage_locations:
            usage_locations[class_name] = []
        existing_classes = {loc["project_class"] for loc in usage_locations[class_name]}
        for loc in locations:
            if loc["project_class"] not in existing_classes:
                usage_locations[class_name].append(loc)

    return usage_locations


def run_multi_module(build_dirs: list[Path]) -> dict[str, Any]:
    """
    Orchestrate multi-module analysis: aggregate data from all modules.

    Strategy:
    - Collect conflict pairs, inventory, references, and usage locations from ALL modules
    - Merge them together with module attribution
    - Generate unified report showing which modules have which conflicts
    """
    print(f"Multi-module analysis: processing {len(build_dirs)} modules...")

    # Track which modules we're analyzing
    module_names = [get_module_name(bd) for bd in build_dirs]
    print(f"Modules: {', '.join(module_names)}")

    # Aggregate data across all modules for each scope
    all_scoped_pairs: dict[str, set[frozenset[str]]] = {scope: set() for scope in SCOPES}
    all_scoped_inventory: dict[str, dict[str, set[str]]] = {scope: {} for scope in SCOPES}
    all_scoped_refs: dict[str, set[str]] = {scope: set() for scope in SCOPES}
    all_scoped_locations: dict[str, dict[str, list[dict]]] = {scope: {} for scope in SCOPES}

    # Track which modules have which conflicts (for attribution)
    conflict_module_map: dict[frozenset[str], set[str]] = {}

    for build_dir in build_dirs:
        module_name = get_module_name(build_dir)
        print(f"  Processing module: {module_name}")

        for scope in SCOPES:
            # Extract data from this module
            pairs = extract_conflict_pairs_from_dir(build_dir, scope)
            inventory = build_inventory_from_dir(build_dir, scope)
            refs = build_referenced_classes_from_dir(build_dir, scope)
            locations = build_usage_locations_from_dir(build_dir, scope)

            # Merge into aggregated collections
            all_scoped_pairs[scope] |= pairs

            # Track which modules have which conflicts
            for pair in pairs:
                if pair not in conflict_module_map:
                    conflict_module_map[pair] = set()
                conflict_module_map[pair].add(module_name)

            # Merge inventory (union all libraries across modules)
            for dep, classes in inventory.items():
                if dep not in all_scoped_inventory[scope]:
                    all_scoped_inventory[scope][dep] = set()
                all_scoped_inventory[scope][dep] |= classes

            # Merge references (union all referenced classes)
            all_scoped_refs[scope] |= refs

            # Merge usage locations (combine locations from all modules)
            for class_name, locs in locations.items():
                if class_name not in all_scoped_locations[scope]:
                    all_scoped_locations[scope][class_name] = []
                # Add module context to each location
                for loc in locs:
                    loc_with_module = loc.copy()
                    loc_with_module["module"] = module_name
                    all_scoped_locations[scope][class_name].append(loc_with_module)

    # Now process conflicts same as single-module, but with module attribution
    all_pairs: set[frozenset[str]] = set()
    for scope in SCOPES:
        all_pairs |= all_scoped_pairs[scope]

    conflicts_out: list[dict[str, Any]] = []

    for pair in sorted(all_pairs, key=lambda s: sorted(s)):
        present_scopes = [s for s in SCOPES if pair in all_scoped_pairs[s]]
        dep_list = sorted(pair)

        # Get affected modules for this conflict
        affected_modules = sorted(conflict_module_map.get(pair, set()))

        ref_scope = present_scopes[0]
        lib_sets = [all_scoped_inventory[ref_scope].get(dep, set()) for dep in dep_list]
        all_dup_classes: set[str] = _intersect_all(lib_sets)

        referenced_dups: set[str] = set()
        for scope in present_scopes:
            referenced_dups |= all_dup_classes & all_scoped_refs[scope]

        per_scope: dict[str, Any] = {}
        for scope in present_scopes:
            per_scope[scope] = compute_conflict_stats(
                dep_keys=pair,
                duplicate_classes=list(all_dup_classes),
                inventory=all_scoped_inventory[scope],
                referenced=all_scoped_refs[scope],
                usage_locations=all_scoped_locations[scope],
            )

        conflicts_out.append({
            "libraries": dep_list,
            "scopes": present_scopes,
            "duplicate_class_names": sorted(all_dup_classes),
            "duplicate_used_names": sorted(referenced_dups),
            "per_scope": per_scope,
            "affected_modules": affected_modules,  # NEW: module attribution
        })

    return {
        "generatedAt": date.today().isoformat(),
        "mode": "multi-module",
        "moduleCount": len(build_dirs),
        "modules": module_names,
        "conflicts": conflicts_out,
    }


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
if __name__ == "__main__":
    parser = argparse.ArgumentParser(
        description="Analyze duplicate class usage from dependency-analysis intermediates"
    )
    parser.add_argument(
        "--build-dir",
        type=Path,
        help="Path to the Gradle build directory (single-module mode)"
    )
    parser.add_argument(
        "--build-dirs",
        type=str,
        help="Comma-separated build directories (multi-module mode)"
    )
    parser.add_argument(
        "--multi-module",
        action="store_true",
        help="Enable multi-module aggregation mode"
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        help="Output directory for reports (optional, defaults to current directory)"
    )
    args = parser.parse_args()

    # Determine output directory
    output_dir = args.output_dir if args.output_dir else Path.cwd()
    output_dir.mkdir(parents=True, exist_ok=True)

    # Multi-module or single-module mode?
    if args.multi_module and args.build_dirs:
        # Parse comma-separated build directories
        build_dirs = [Path(d.strip()) for d in args.build_dirs.split(",")]
        print(f"Running in MULTI-MODULE mode with {len(build_dirs)} modules")
        report = run_multi_module(build_dirs)
    else:
        # Single-module mode (backward compatible)
        print("Running in SINGLE-MODULE mode")
        REPORT_BASE = get_report_base(args.build_dir)
        report = run()

    # --- JSON output ---
    json_path = output_dir / "duplicate-class-usage-stats.json"
    with open(json_path, "w") as fh:
        json.dump(report, fh, indent=2)
    print(f"Wrote {json_path}")

    # --- HTML output ---
    html_path = output_dir / "duplicate-class-usage-stats.html"
    with open(html_path, "w") as fh:
        fh.write(render_html(report))
    print(f"Wrote {html_path}")
