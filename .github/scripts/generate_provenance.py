#!/usr/bin/env python3
"""
Generates build/release provenance metadata tying every artifact back to:
- Exact workflow file, workflow version, and workflow commit/ref
- Exact app source commit SHA, Git ref/branch, and app version/channel
- External actions & pinned refs
- Job status and artifact SHA-256 digests
"""
import argparse
import hashlib
import json
import re
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def extract_actions(workflow_path: Path) -> List[str]:
    if not workflow_path.exists():
        return []
    refs: List[str] = []
    for line in workflow_path.read_text(encoding="utf-8").splitlines():
        m = re.search(r"^\s*-?\s*uses:\s*([^\s#]+)", line)
        if m:
            refs.append(m.group(1).strip("'\""))
    return sorted(set(refs))


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate build provenance JSON")
    parser.add_argument("--workflow-file", required=True)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--git-ref", required=True)
    parser.add_argument("--app-channel", default="none")
    parser.add_argument("--app-version-name", default="")
    parser.add_argument("--app-version-code", default="0")
    parser.add_argument("--job-result", default="success")
    parser.add_argument("--artifact-dir", default="")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    wf_manifest_path = Path(".github/workflow-version.json")
    wf_version = "unknown"
    if wf_manifest_path.exists():
        wf_version = json.loads(wf_manifest_path.read_text(encoding="utf-8")).get("workflowVersion", "unknown")

    wf_file = Path(args.workflow_file)
    artifacts: List[Dict[str, Any]] = []
    if args.artifact_dir:
        art_root = Path(args.artifact_dir)
        if art_root.exists():
            for p in sorted(art_root.rglob("*")):
                if p.is_file() and p.suffix in {".apk", ".aab", ".md", ".txt", ".json"}:
                    artifacts.append(
                        {
                            "name": p.name,
                            "relativePath": str(p),
                            "sizeBytes": p.stat().st_size,
                            "sha256": sha256_file(p),
                        }
                    )

    payload = {
        "schemaVersion": 1,
        "generatedAtUtc": datetime.now(timezone.utc).isoformat(),
        "workflow": {
            "file": args.workflow_file,
            "workflowVersion": wf_version,
            "externalActions": extract_actions(wf_file),
            "jobResult": args.job_result,
        },
        "source": {
            "commitSha": args.source_sha,
            "gitRef": args.git_ref,
        },
        "application": {
            "channel": args.app_channel,
            "versionName": args.app_version_name,
            "versionCode": int(args.app_version_code) if str(args.app_version_code).isdigit() else 0,
        },
        "artifacts": artifacts,
    }

    out_path = Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote provenance metadata to {out_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
