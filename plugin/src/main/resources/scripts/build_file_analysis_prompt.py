#!/usr/bin/env python3
"""
DepSurgeon - File-Level Usage Analysis Prompt Builder

This script generates a detailed prompt for LLM analysis of how duplicate library classes
are used in a specific source file. It combines structured usage data from the focused report
with the actual source code to enable deep source-level migration analysis.

Usage:
    python3 build_file_analysis_prompt.py \
        --report depsurgeon-focused-report.json \
        --conflict-id 2 \
        --source-file src/test/java/org/apache/commons/configuration2/Logging.java \
        --track-b-analysis track-b-analysis.json \
        --output logging-file-analysis-prompt.md

Author: DepSurgeon
"""

import argparse
import json
import sys
from pathlib import Path
from typing import Dict, List, Optional, Any


def load_json(file_path: Path) -> Dict:
    """Load and parse JSON file."""
    try:
        with open(file_path, 'r', encoding='utf-8') as f:
            return json.load(f)
    except Exception as e:
        print(f"Error loading {file_path}: {e}", file=sys.stderr)
        sys.exit(1)


def load_source_file(file_path: Path) -> Optional[str]:
    """Load source file content."""
    try:
        with open(file_path, 'r', encoding='utf-8') as f:
            return f.read()
    except FileNotFoundError:
        return None
    except Exception as e:
        print(f"Error loading source file {file_path}: {e}", file=sys.stderr)
        return None


def normalize_file_path(path: str) -> str:
    """
    Normalize file path for comparison.
    Extracts just the filename for matching against report data.
    The focused report stores only filenames, not full paths.
    """
    # Convert to Path object to extract filename
    from pathlib import Path
    filename = Path(path).name
    # Normalize to lowercase for case-insensitive matching
    return filename.lower()


def find_conflict_by_id(focused_report: Dict, conflict_id: int) -> Optional[Dict]:
    """Find conflict by ID (1-based index)."""
    all_conflicts = (
        focused_report.get('conflictsWithVulnerabilities', []) +
        focused_report.get('conflictsWithoutVulnerabilities', [])
    )

    if 1 <= conflict_id <= len(all_conflicts):
        return all_conflicts[conflict_id - 1]

    return None


def find_track_b_decision(track_b_analysis: Optional[Dict], conflict_id: int) -> Optional[Dict]:
    """Find Track B decision for the given conflict ID."""
    if not track_b_analysis:
        return None

    for conflict in track_b_analysis.get('conflicts', []):
        if conflict.get('conflictId') == conflict_id:
            return conflict

    return None


def extract_file_usage_data(conflict: Dict, source_file_path: str) -> Dict[str, Any]:
    """Extract usage data for a specific source file from the conflict."""
    normalized_target = normalize_file_path(source_file_path)

    file_usage = {
        'scopes': [],
        'libraries': {},
        'total_classes_used': 0,
        'total_usage_locations': 0
    }

    per_scope = conflict.get('perScopeAnalysis', {})

    for scope_name, scope_data in per_scope.items():
        usage_locations = scope_data.get('usageLocations', {})
        scope_has_file = False

        for library_coords, class_usages in usage_locations.items():
            for class_name, locations in class_usages.items():
                # Filter locations for this specific file
                matching_locations = [
                    loc for loc in locations
                    if normalize_file_path(loc.get('sourceFile', '')) == normalized_target
                ]

                if matching_locations:
                    scope_has_file = True

                    if library_coords not in file_usage['libraries']:
                        file_usage['libraries'][library_coords] = {
                            'classes': {},
                            'scopes': []
                        }

                    if scope_name not in file_usage['libraries'][library_coords]['scopes']:
                        file_usage['libraries'][library_coords]['scopes'].append(scope_name)

                    file_usage['libraries'][library_coords]['classes'][class_name] = matching_locations
                    file_usage['total_usage_locations'] += len(matching_locations)

        if scope_has_file:
            file_usage['scopes'].append(scope_name)

    file_usage['total_classes_used'] = sum(
        len(lib_data['classes']) for lib_data in file_usage['libraries'].values()
    )

    return file_usage


def format_method_list(methods: List[Dict]) -> str:
    """Format method list for display."""
    if not methods:
        return "—"

    method_names = [m.get('name', 'unknown') for m in methods]
    return ', '.join(sorted(set(method_names)))


def build_prompt(
    conflict: Dict,
    conflict_id: int,
    source_file_path: str,
    source_code: Optional[str],
    file_usage: Dict,
    track_b_decision: Optional[Dict],
    project_name: str
) -> str:
    """Build the file-level analysis prompt."""

    lines = []

    # Header
    lines.append("# DepSurgeon — Source File Usage Analysis")
    lines.append("")
    lines.append(f"**Project**: {project_name}")
    lines.append(f"**File**: `{source_file_path}`")
    lines.append(f"**Conflict ID**: {conflict_id}")
    lines.append("")

    # Context section
    lines.append("## Context")
    lines.append("")

    library_coords = [lib.get('coordinates') for lib in conflict.get('libraries', [])]
    lines.append(f"**Libraries in conflict**: {' vs '.join(library_coords)}")
    lines.append("")

    if track_b_decision:
        recommendation = track_b_decision.get('recommendation', 'UNKNOWN')
        lines.append(f"**Track B Recommendation**: {recommendation}")

        if recommendation == "KEEP_ONE":
            keep = track_b_decision.get('keepLibrary')
            remove = track_b_decision.get('removeLibrary')
            lines.append(f"- **KEEP**: `{keep}`")
            lines.append(f"- **REMOVE**: `{remove}`")

        confidence = track_b_decision.get('confidence', 'UNKNOWN')
        lines.append(f"**Confidence**: {confidence}")
        lines.append("")

    # File usage summary
    lines.append("## File Usage Summary")
    lines.append("")
    lines.append(f"- **Scopes**: {', '.join(file_usage['scopes'])}")
    lines.append(f"- **Total duplicate classes used**: {file_usage['total_classes_used']}")
    lines.append(f"- **Total usage locations**: {file_usage['total_usage_locations']}")
    lines.append("")

    # Per-library usage details
    lines.append("## Duplicate Library Classes Used in This File")
    lines.append("")

    for library_coords, lib_data in file_usage['libraries'].items():
        lines.append(f"### Library: `{library_coords}`")
        lines.append("")

        lines.append("| Duplicate Class | Usage Type | Methods Called | Usage Count |")
        lines.append("|-----------------|------------|----------------|-------------|")

        for class_name, locations in sorted(lib_data['classes'].items()):
            usage_types = set(loc.get('usageType', 'unknown') for loc in locations)
            usage_type_str = ', '.join(sorted(usage_types))

            # Collect all methods across locations
            all_methods = []
            for loc in locations:
                all_methods.extend(loc.get('methods', []))

            methods_str = format_method_list(all_methods)
            count = len(locations)

            lines.append(f"| `{class_name}` | {usage_type_str} | {methods_str} | {count} |")

        lines.append("")

    # Detailed usage locations
    lines.append("## Detailed Usage Locations")
    lines.append("")

    for library_coords, lib_data in file_usage['libraries'].items():
        lines.append(f"### `{library_coords}`")
        lines.append("")

        for class_name, locations in sorted(lib_data['classes'].items()):
            lines.append(f"**Class**: `{class_name}`")
            lines.append("")

            for i, loc in enumerate(locations, 1):
                usage_type = loc.get('usageType', 'unknown')
                project_class = loc.get('projectClass', 'unknown')

                lines.append(f"{i}. **Usage in**: `{project_class}`")
                lines.append(f"   - **Type**: {usage_type}")

                if usage_type == 'import':
                    lines.append(f"   - **Import statement** (resolve at compile-time)")
                elif usage_type == 'bytecode_reference':
                    methods = loc.get('methods', [])
                    if methods:
                        lines.append(f"   - **Methods called**: {format_method_list(methods)}")
                        for method in methods:
                            lines.append(f"     - `{method.get('name')}` → `{method.get('descriptor', '')}`")

                lines.append("")

            lines.append("")

    # Source code section
    if source_code:
        lines.append("## Source Code")
        lines.append("")
        lines.append("```java")
        lines.append(source_code)
        lines.append("```")
        lines.append("")
    else:
        lines.append("## Source Code")
        lines.append("")
        lines.append(f"**Note**: Source file not found at `{source_file_path}`. Please provide the source code manually.")
        lines.append("")

    # Analysis instructions
    lines.append("## Analysis Instructions")
    lines.append("")
    lines.append("For this source file, provide a detailed analysis addressing:")
    lines.append("")
    lines.append("### 1. Usage Inventory")
    lines.append("")
    lines.append("- List **every line number** where a duplicate library class is referenced")
    lines.append("- Identify the purpose of each usage (e.g., 'line 20: import for type declaration', 'line 55: instantiate ConsoleAppender')")
    lines.append("- Count total usage occurrences per class")
    lines.append("")

    lines.append("### 2. API Compatibility Check")
    lines.append("")

    if track_b_decision and track_b_decision.get('recommendation') == 'KEEP_ONE':
        keep_lib = track_b_decision.get('keepLibrary', 'the kept library')
        remove_lib = track_b_decision.get('removeLibrary', 'the removed library')

        lines.append(f"Track B recommends **keeping `{keep_lib}`** and **removing `{remove_lib}`**.")
        lines.append("")
        lines.append("For each class/method usage listed above, verify:")
        lines.append("")
        lines.append(f"- Does `{keep_lib}` provide the **exact same class**?")
        lines.append(f"- Does `{keep_lib}` provide the **exact same method signatures**?")
        lines.append("- Are there any behavioral differences between the two implementations?")
        lines.append("- Are there any deprecated methods or breaking changes?")
    else:
        lines.append("Compare the API surface of both libraries for the classes used in this file:")
        lines.append("")
        lines.append("- Do both libraries provide identical class names?")
        lines.append("- Do both libraries provide identical method signatures?")
        lines.append("- Are there behavioral differences or version incompatibilities?")

    lines.append("")

    lines.append("### 3. Required Source Changes")
    lines.append("")
    lines.append("Based on your API compatibility analysis:")
    lines.append("")
    lines.append("- **If APIs are identical**: State 'No source code changes required' explicitly")
    lines.append("- **If APIs differ**: Provide exact code changes with before/after examples and line numbers")
    lines.append("- **If imports need updates**: Show the old and new import statements")
    lines.append("- **If method signatures changed**: Show call site modifications")
    lines.append("")

    lines.append("### 4. Migration Risk Assessment")
    lines.append("")
    lines.append("- **Compilation risk**: Will this file compile after the library change?")
    lines.append("- **Runtime risk**: Could behavior change even if compilation succeeds?")
    lines.append("- **Test coverage**: Are there tests for this file? (check file path)")
    lines.append("- **Overall risk**: LOW / MEDIUM / HIGH")
    lines.append("")

    lines.append("## Expected Output Format")
    lines.append("")
    lines.append("Provide your analysis as a structured markdown report with these sections:")
    lines.append("")
    lines.append("```markdown")
    lines.append("# File-Level Migration Analysis: [filename]")
    lines.append("")
    lines.append("## Summary")
    lines.append("[1-2 sentence summary of findings]")
    lines.append("")
    lines.append("## Usage Inventory")
    lines.append("- Line X: [description]")
    lines.append("- Line Y: [description]")
    lines.append("")
    lines.append("## API Compatibility")
    lines.append("[Detailed compatibility analysis]")
    lines.append("")
    lines.append("## Required Changes")
    lines.append("[Either 'No changes required' or specific code diffs]")
    lines.append("")
    lines.append("## Risk Assessment")
    lines.append("- Compilation: [PASS/FAIL]")
    lines.append("- Runtime: [description]")
    lines.append("- Overall: [LOW/MEDIUM/HIGH]")
    lines.append("```")
    lines.append("")
    lines.append("---")
    lines.append("")
    lines.append("**Note**: Base your analysis ONLY on the source code and usage data provided above. Do not speculate about code not shown.")

    return '\n'.join(lines)


def main():
    parser = argparse.ArgumentParser(
        description='Generate file-level usage analysis prompt from DepSurgeon focused report'
    )
    parser.add_argument('--report', type=Path, required=True,
                        help='Path to depsurgeon-focused-report.json')
    parser.add_argument('--conflict-id', type=int, required=True,
                        help='Conflict ID (1-based index from Track B prompt)')
    parser.add_argument('--source-file', type=Path, required=True,
                        help='Relative path to source file from project root')
    parser.add_argument('--track-b-analysis', type=Path, required=False,
                        help='Optional path to track-b-analysis.json for decision context')
    parser.add_argument('--output', type=Path, required=True,
                        help='Output path for the generated prompt')
    parser.add_argument('--project-root', type=Path, required=False,
                        help='Project root directory (for resolving source file path)')

    args = parser.parse_args()

    # Load focused report
    focused_report = load_json(args.report)
    project_name = focused_report.get('metadata', {}).get('project', {}).get('name', 'unknown')

    # Find conflict
    conflict = find_conflict_by_id(focused_report, args.conflict_id)
    if not conflict:
        print(f"Error: Conflict ID {args.conflict_id} not found in report", file=sys.stderr)
        sys.exit(1)

    # Load Track B analysis if provided
    track_b_decision = None
    if args.track_b_analysis:
        track_b_analysis = load_json(args.track_b_analysis)
        track_b_decision = find_track_b_decision(track_b_analysis, args.conflict_id)

    # Extract file usage data
    source_file_str = str(args.source_file)
    file_usage = extract_file_usage_data(conflict, source_file_str)

    if file_usage['total_classes_used'] == 0:
        print(f"Warning: No usage found for file '{source_file_str}' in conflict {args.conflict_id}", file=sys.stderr)
        print(f"Available files in this conflict:", file=sys.stderr)

        for scope_name, scope_data in conflict.get('perScopeAnalysis', {}).items():
            usage_locations = scope_data.get('usageLocations', {})
            all_files = set()
            for library_coords, class_usages in usage_locations.items():
                for class_name, locations in class_usages.items():
                    for loc in locations:
                        all_files.add(loc.get('sourceFile', 'unknown'))

            if all_files:
                print(f"  [{scope_name}]: {', '.join(sorted(all_files))}", file=sys.stderr)

    # Load source code if project root provided
    source_code = None
    if args.project_root:
        full_source_path = args.project_root / args.source_file
        source_code = load_source_file(full_source_path)
    else:
        # Try to load from current directory
        source_code = load_source_file(args.source_file)

    # Build prompt
    prompt = build_prompt(
        conflict=conflict,
        conflict_id=args.conflict_id,
        source_file_path=source_file_str,
        source_code=source_code,
        file_usage=file_usage,
        track_b_decision=track_b_decision,
        project_name=project_name
    )

    # Write output
    try:
        with open(args.output, 'w', encoding='utf-8') as f:
            f.write(prompt)
        print(f"File-level analysis prompt written to: {args.output}")
    except Exception as e:
        print(f"Error writing output: {e}", file=sys.stderr)
        sys.exit(1)


if __name__ == '__main__':
    main()
