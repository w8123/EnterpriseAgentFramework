"""Read the same ordered, LF-normalized migration sections as SchemaManager."""
import re
from pathlib import Path

DATABASE = Path(__file__).resolve().parents[2] / "sql/database"
SCHEMA = DATABASE / "upgrade.schema"


def sections(path):
    parts = re.split(r"(?m)^-- @version ", path.read_text(encoding="utf-8"))
    if len(parts) < 2 or any(not line.startswith("-- ") for line in parts[0].splitlines()):
        raise ValueError(f"Expected versioned sections in {path}")
    result = {}
    previous = ""
    for part in parts[1:]:
        version, _, body = part.partition("\n")
        if not re.fullmatch(r"[0-9]{8}\.[0-9]{2}", version) or version <= previous or not body.strip():
            raise ValueError(f"Invalid migration or order in {path}: {version}")
        result[version] = body  # The final newline is part of the receipt.
        previous = version
    return result


def apply_delta(tables, delta):
    header, *lines = delta.splitlines()
    if not re.fullmatch(r"# sql/initV2\.sql [0-9a-f]{64}", header):
        raise ValueError("Missing baseline checksum")
    for line in lines:
        if line.startswith("-"):
            del tables[line[1:]]
        else:
            table, _, _, _ = line.split("|")
            tables[table] = line


def schema_delta(previous, contract):
    """Store complete changed table rows and explicit deletions, never infer from DDL."""
    rows = contract.splitlines()
    current = {row.split("|", 1)[0]: row for row in rows[1:]}
    changes = [rows[0]]
    changes.extend("-" + t for t in sorted(previous.keys() - current.keys()))
    changes.extend(current[t] for t in sorted(current) if previous.get(t) != current[t])
    return "\n".join(changes) + "\n"


def update_schema(versions, contract):
    """Append the next release or regenerate only the final section."""
    history = sections(SCHEMA)
    target = versions[-1]
    if list(history) not in (versions, versions[:-1]):
        raise ValueError("Missing or reordered schema versions")
    history.pop(target, None)
    tables = {}
    for delta in history.values():
        apply_delta(tables, delta)
    history[target] = schema_delta(tables, contract)
    return "".join(f"-- @version {v}\n{body}" for v, body in history.items())
