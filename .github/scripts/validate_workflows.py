#!/usr/bin/env python3
"""
Validates GitHub Actions workflows, job dependency graphs, action pinning,
permissions/secrets hygiene, and workflow-version.json compatibility rules.
"""
import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

try:
    import yaml  # type: ignore
except ImportError:
    yaml = None

SHA_USES_RE = re.compile(r"^[^@]+@[0-9a-f]{40}$")
WORKFLOW_DIR = Path(".github/workflows")
MANIFEST_PATH = Path(".github/workflow-version.json")


def check_basic_yaml_syntax(text: str, filename: str) -> List[str]:
    errors: List[str] = []
    for idx, line in enumerate(text.splitlines(), start=1):
        if "\t" in line:
            errors.append(f"{filename}:{idx}: Tabs are invalid in YAML indentation.")
    if yaml is not None:
        try:
            yaml.safe_load(text)
        except Exception as exc:
            errors.append(f"{filename}: YAML parse error: {exc}")
    return errors


def parse_jobs_fallback(text: str) -> Tuple[Optional[str], Dict[str, List[str]], List[str]]:
    """Lightweight fallback parser when PyYAML is unavailable."""
    name: Optional[str] = None
    jobs: Dict[str, List[str]] = {}
    uses_refs: List[str] = []
    in_jobs = False
    current_job: Optional[str] = None
    in_needs_list = False

    for raw_line in text.splitlines():
        stripped = raw_line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(raw_line) - len(raw_line.lstrip(" "))

        if indent == 0 and stripped.startswith("name:"):
            name = stripped.split(":", 1)[1].strip().strip("'\"")
        if indent == 0:
            in_jobs = stripped == "jobs:"
            current_job = None
            in_needs_list = False
            continue

        if in_jobs and indent == 2 and stripped.endswith(":"):
            current_job = stripped[:-1].strip()
            jobs.setdefault(current_job, [])
            in_needs_list = False
            continue

        if in_jobs and current_job is not None and indent == 4:
            in_needs_list = False
            if stripped.startswith("needs:"):
                val = stripped.split(":", 1)[1].strip()
                if val.startswith("[") and val.endswith("]"):
                    items = [x.strip().strip("'\"") for x in val[1:-1].split(",") if x.strip()]
                    jobs[current_job].extend(items)
                elif val:
                    jobs[current_job].append(val.strip("'\""))
                else:
                    in_needs_list = True
        elif in_jobs and current_job is not None and in_needs_list and indent >= 6 and stripped.startswith("- "):
            jobs[current_job].append(stripped[2:].strip().strip("'\""))

        uses_match = re.search(r"^\s*-?\s*uses:\s*([^\s#]+)", raw_line)
        if uses_match:
            uses_refs.append(uses_match.group(1).strip("'\""))

    return name, jobs, uses_refs


def extract_workflow_structure(text: str) -> Tuple[Optional[str], Dict[str, List[str]], List[str], List[str]]:
    errors: List[str] = []
    if yaml is not None:
        data = yaml.safe_load(text)
        if not isinstance(data, dict):
            return None, {}, [], ["Top-level YAML must be a mapping."]
        name = data.get("name")
        raw_jobs = data.get("jobs") or {}
        if not isinstance(raw_jobs, dict) or not raw_jobs:
            errors.append("Workflow defines no jobs.")
        jobs: Dict[str, List[str]] = {}
        uses_refs: List[str] = []

        # Check top-level permissions hygiene
        perms = data.get("permissions")
        if perms == "write-all":
            errors.append("Top-level 'permissions: write-all' violates least-privilege requirement.")

        for job_id, job_def in (raw_jobs.items() if isinstance(raw_jobs, dict) else []):
            if not isinstance(job_def, dict):
                errors.append(f"Job '{job_id}' must be a mapping.")
                continue
            needs = job_def.get("needs")
            dep_list: List[str] = []
            if isinstance(needs, str):
                dep_list = [needs]
            elif isinstance(needs, list):
                dep_list = [str(x) for x in needs]
            jobs[str(job_id)] = dep_list
            if "uses" in job_def and isinstance(job_def["uses"], str):
                uses_refs.append(job_def["uses"])
            for step in job_def.get("steps") or []:
                if isinstance(step, dict) and isinstance(step.get("uses"), str):
                    uses_refs.append(step["uses"])
        return name, jobs, uses_refs, errors

    name, jobs, uses_refs = parse_jobs_fallback(text)
    if not jobs:
        errors.append("Workflow defines no jobs.")
    if "permissions: write-all" in text:
        errors.append("Top-level 'permissions: write-all' violates least-privilege requirement.")
    return name, jobs, uses_refs, errors


def validate_job_dag(jobs: Dict[str, List[str]], filename: str) -> List[str]:
    errors: List[str] = []
    for job_id, deps in jobs.items():
        for dep in deps:
            if dep not in jobs:
                errors.append(f"{filename}: Job '{job_id}' depends on missing job '{dep}'.")

    # Cycle detection via DFS
    visiting: Set[str] = set()
    visited: Set[str] = set()

    def dfs(node: str) -> bool:
        if node in visiting:
            return True
        if node in visited:
            return False
        visiting.add(node)
        for dep in jobs.get(node, []):
            if dep in jobs and dfs(dep):
                return True
        visiting.remove(node)
        visited.add(node)
        return False

    for j in jobs:
        if dfs(j):
            errors.append(f"{filename}: Cyclic dependency detected in jobs involving '{j}'.")
            break
    return errors


def validate_uses_pinning(uses_refs: List[str], filename: str) -> List[str]:
    errors: List[str] = []
    for ref in uses_refs:
        if ref.startswith("./"):
            continue
        if "@main" in ref or "@master" in ref:
            errors.append(f"{filename}: External action '{ref}' uses mutable branch ref; pin to commit SHA.")
        elif not SHA_USES_RE.match(ref):
            errors.append(f"{filename}: External action '{ref}' is not pinned to a 40-char commit SHA.")
    return errors


def check_diff_governance(base_ref: str) -> Tuple[List[str], List[str]]:
    errors: List[str] = []
    warnings: List[str] = []
    if not Path(".git").exists():
        return errors, warnings
    proc = subprocess.run(
        ["git", "diff", "--unified=1", base_ref, "--", ".github/"],
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        warnings.append(f"Could not diff against '{base_ref}'; skipping diff audit.")
        return errors, warnings

    diff_text = proc.stdout
    if not diff_text.strip():
        return errors, warnings

    sensitive_hits = []
    for line in diff_text.splitlines():
        if line.startswith(("+", "-")) and not line.startswith(("+++", "---")):
            lowered = line.lower()
            if "permissions:" in lowered or "secrets." in lowered:
                sensitive_hits.append(line.strip())
            if "workflow_call:" in lowered or "inputs:" in lowered or "outputs:" in lowered:
                sensitive_hits.append(line.strip())

    if sensitive_hits:
        warnings.append(
            "Detected changes affecting permissions, secrets, or reusable workflow contracts: "
            + "; ".join(sensitive_hits[:6])
        )
    return errors, warnings


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate NexoTransV GitHub workflows & governance")
    parser.add_argument("--base-ref", default="", help="Optional Git base ref for diff governance audit")
    parser.add_argument("--strict-pinning", action="store_true", help="Require 40-char SHA pinning on all external actions")
    args = parser.parse_args()

    all_errors: List[str] = []
    all_warnings: List[str] = []

    if not MANIFEST_PATH.exists():
        all_errors.append(f"Missing workflow version manifest: {MANIFEST_PATH}")
        manifest = {}
    else:
        try:
            manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        except Exception as exc:
            all_errors.append(f"Invalid JSON in {MANIFEST_PATH}: {exc}")
            manifest = {}

    if not WORKFLOW_DIR.exists():
        all_errors.append(f"Missing workflow directory: {WORKFLOW_DIR}")
        workflow_files: List[Path] = []
    else:
        workflow_files = sorted(
            list(WORKFLOW_DIR.glob("*.yml")) + list(WORKFLOW_DIR.glob("*.yaml"))
        )

    seen_names: Dict[str, str] = {}
    declared_workflows = set((manifest.get("workflows") or {}).keys())

    for wf in workflow_files:
        text = wf.read_text(encoding="utf-8")
        all_errors.extend(check_basic_yaml_syntax(text, str(wf)))
        name, jobs, uses_refs, struct_errs = extract_workflow_structure(text)
        all_errors.extend(f"{wf}: {e}" for e in struct_errs)
        all_errors.extend(validate_job_dag(jobs, str(wf)))
        if args.strict_pinning:
            all_errors.extend(validate_uses_pinning(uses_refs, str(wf)))
        if name:
            if name in seen_names:
                all_errors.append(f"Duplicate workflow display name '{name}' in {wf} and {seen_names[name]}.")
            seen_names[name] = str(wf)
        if declared_workflows and wf.name not in declared_workflows:
            all_errors.append(f"Workflow '{wf.name}' is not registered in {MANIFEST_PATH}.")

    if args.base_ref:
        diff_errs, diff_warns = check_diff_governance(args.base_ref)
        all_errors.extend(diff_errs)
        all_warnings.extend(diff_warns)

    for w in all_warnings:
        print(f"[WARN] {w}")
    for e in all_errors:
        print(f"[ERROR] {e}", file=sys.stderr)

    if all_errors:
        print(f"Workflow validation FAILED ({len(all_errors)} error(s)).", file=sys.stderr)
        return 1

    print(
        f"Workflow validation PASSED ({len(workflow_files)} workflows checked, "
        f"workflowVersion={manifest.get('workflowVersion', 'unknown')})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
