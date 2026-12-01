#!/usr/bin/env python3
"""Validate the reusable project-scoped Codex agent package."""

from __future__ import annotations

import re
import sys
import tomllib
from pathlib import Path


REQUIRED_DOCS = {
    "AGENTS.md",
    "docs/AGENT_GUIDE.md",
    "docs/AGENT_CATALOG.md",
    "docs/ORCHESTRATION.md",
    "docs/ROUTING.md",
    "docs/PARALLELISM.md",
    "docs/TASK_PROTOCOL.md",
    "docs/templates/TASK_PLAN.md",
    "docs/templates/RELEASE_FEATURE_LIST.md",
}

REQUIRED_AGENT_FIELDS = {"name", "description", "developer_instructions"}
ALLOWED_MODELS = {"gpt-5.6-luna", "gpt-5.6-terra", "gpt-5.6-sol"}
ALLOWED_EFFORTS = {"none", "low", "medium", "high", "xhigh", "max", "ultra"}
ALLOWED_SANDBOXES = {"read-only", "workspace-write"}
REQUIRED_AGENT_CONFIG_KEYS = {
    "enabled",
    "max_concurrent_threads_per_session",
    "default_subagent_model",
    "default_subagent_reasoning_effort",
    "interrupt_message",
}
ROLE_NAME_PATTERN = re.compile(r"^[a-z][a-z0-9_]*$")


def load_toml(path: Path) -> dict:
    try:
        with path.open("rb") as source:
            return tomllib.load(source)
    except (OSError, tomllib.TOMLDecodeError) as error:
        raise ValueError(f"{path}: invalid TOML: {error}") from error


def validate(root: Path) -> list[str]:
    errors: list[str] = []

    for relative_path in sorted(REQUIRED_DOCS):
        if not (root / relative_path).is_file():
            errors.append(f"missing required file: {relative_path}")

    config_path = root / ".codex/config.toml"
    if not config_path.is_file():
        errors.append("missing required file: .codex/config.toml")
    else:
        try:
            config = load_toml(config_path)
            agents = config.get("agents")
            if not isinstance(agents, dict):
                errors.append(".codex/config.toml: [agents] table is required")
                agents = {}

            configured_keys = set(agents)
            for key in sorted(REQUIRED_AGENT_CONFIG_KEYS - configured_keys):
                errors.append(f".codex/config.toml: agents.{key} is required")
            for key in sorted(configured_keys - REQUIRED_AGENT_CONFIG_KEYS):
                errors.append(f".codex/config.toml: unsupported agents key: {key}")

            enabled = agents.get("enabled")
            if not isinstance(enabled, bool):
                errors.append(".codex/config.toml: agents.enabled must be boolean")

            concurrency = agents.get("max_concurrent_threads_per_session")
            if type(concurrency) is not int or concurrency < 1:
                errors.append(
                    ".codex/config.toml: max_concurrent_threads_per_session "
                    "must be an integer >= 1"
                )

            default_model = agents.get("default_subagent_model")
            if default_model not in ALLOWED_MODELS:
                errors.append(
                    ".codex/config.toml: unsupported "
                    f"default_subagent_model: {default_model!r}"
                )

            default_effort = agents.get("default_subagent_reasoning_effort")
            if default_effort not in ALLOWED_EFFORTS:
                errors.append(
                    ".codex/config.toml: unsupported "
                    f"default_subagent_reasoning_effort: {default_effort!r}"
                )

            interrupt_message = agents.get("interrupt_message")
            if not isinstance(interrupt_message, bool):
                errors.append(
                    ".codex/config.toml: agents.interrupt_message must be boolean"
                )
        except ValueError as error:
            errors.append(str(error))

    role_manifest_path = root / ".codex/agent-roles.toml"
    role_flags: dict[str, bool] = {}
    if not role_manifest_path.is_file():
        errors.append("missing required file: .codex/agent-roles.toml")
    else:
        try:
            role_manifest = load_toml(role_manifest_path)
            if role_manifest.get("schema_version") != 1:
                errors.append(
                    ".codex/agent-roles.toml: schema_version must be integer 1"
                )
            raw_roles = role_manifest.get("roles")
            if not isinstance(raw_roles, dict):
                errors.append(".codex/agent-roles.toml: [roles] table is required")
            else:
                for role_name, enabled in raw_roles.items():
                    if not ROLE_NAME_PATTERN.fullmatch(role_name):
                        errors.append(
                            f".codex/agent-roles.toml: invalid role name {role_name!r}"
                        )
                    if not isinstance(enabled, bool):
                        errors.append(
                            ".codex/agent-roles.toml: "
                            f"roles.{role_name} must be a boolean"
                        )
                    else:
                        role_flags[role_name] = enabled
        except ValueError as error:
            errors.append(str(error))

    agent_dir = root / ".codex/agents"
    agent_files = sorted(agent_dir.glob("*.toml")) if agent_dir.is_dir() else []
    if not agent_files:
        errors.append("no custom agents found under .codex/agents")

    names: dict[str, Path] = {}
    for path in agent_files:
        try:
            agent = load_toml(path)
        except ValueError as error:
            errors.append(str(error))
            continue

        missing = REQUIRED_AGENT_FIELDS - agent.keys()
        if missing:
            errors.append(f"{path}: missing fields: {', '.join(sorted(missing))}")

        name = agent.get("name")
        if not isinstance(name, str) or not name.strip():
            errors.append(f"{path}: name must be a non-empty string")
        elif name in names:
            errors.append(f"{path}: duplicate agent name also used by {names[name]}")
        else:
            names[name] = path
            if path.stem != name:
                errors.append(
                    f"{path}: filename must match agent name {name!r}"
                )

        model = agent.get("model")
        if model not in ALLOWED_MODELS:
            errors.append(f"{path}: unsupported model in this template: {model!r}")

        effort = agent.get("model_reasoning_effort")
        if effort not in ALLOWED_EFFORTS:
            errors.append(f"{path}: unsupported reasoning effort: {effort!r}")

        sandbox = agent.get("sandbox_mode")
        if sandbox is not None and sandbox not in ALLOWED_SANDBOXES:
            errors.append(f"{path}: unsupported sandbox_mode: {sandbox!r}")

        instructions = agent.get("developer_instructions", "")
        if "AGENTS.md" not in instructions:
            errors.append(f"{path}: instructions must defer to the root AGENTS.md")

    installed_roles = set(names)
    configured_roles = set(role_flags)
    for role_name in sorted(installed_roles - configured_roles):
        errors.append(
            f".codex/agent-roles.toml: installed role is missing a switch: {role_name}"
        )
    for role_name in sorted(configured_roles - installed_roles):
        errors.append(
            f".codex/agent-roles.toml: switch has no installed agent: {role_name}"
        )

    return errors


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    errors = validate(root)
    if errors:
        print("Agent package validation failed:", file=sys.stderr)
        for error in errors:
            print(f"- {error}", file=sys.stderr)
        return 1

    agent_count = len(list((root / ".codex/agents").glob("*.toml")))
    role_manifest = load_toml(root / ".codex/agent-roles.toml")
    role_flags = role_manifest["roles"]
    enabled_count = sum(role_flags.values())
    disabled_count = len(role_flags) - enabled_count
    print(
        "Agent package validation passed: "
        f"{agent_count} custom agents, {enabled_count} enabled, "
        f"{disabled_count} disabled"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
