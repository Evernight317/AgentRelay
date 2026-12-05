"""Stable JSON encoding for checkpoints, results and tool request hashes."""

from __future__ import annotations

import json
from typing import Any


def canonical_json(value: Any) -> str:
    """Return deterministic JSON without insignificant whitespace."""

    return json.dumps(
        value,
        ensure_ascii=False,
        allow_nan=False,
        sort_keys=True,
        separators=(",", ":"),
    )
