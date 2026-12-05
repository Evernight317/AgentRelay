"""Optional OpenAI-compatible chat-completions executor using only httpx."""

from __future__ import annotations

import json
from typing import Any

import httpx

from ..errors import ExecutionError
from ..models import Claim
from ..serialization import canonical_json
from .base import ExecutionContext, Executor


class OpenAIExecutor(Executor):
    node_type = "openai"

    def __init__(
        self,
        *,
        api_key: str,
        base_url: str,
        model: str,
        timeout: float = 120.0,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        if not api_key or not base_url or not model:
            raise ValueError("OpenAI api_key, base_url and model are all required")
        self.model = model
        self._client = httpx.Client(
            base_url=base_url.rstrip("/"),
            headers={"Authorization": f"Bearer {api_key}"},
            timeout=timeout,
            follow_redirects=False,
            transport=transport,
        )

    def close(self) -> None:
        self._client.close()

    def execute(self, claim: Claim, context: ExecutionContext) -> str:
        context.check_active()
        payload = self._payload(claim.payload)
        messages = payload.get("messages")
        if messages is None:
            value = payload.get("input", payload.get("text", claim.payload))
            content = value if isinstance(value, str) else canonical_json(value)
            messages = []
            if "system" in payload:
                if not isinstance(payload["system"], str):
                    raise ExecutionError("openai payload system must be a string")
                messages.append({"role": "system", "content": payload["system"]})
            messages.append({"role": "user", "content": content})
        if not isinstance(messages, list):
            raise ExecutionError("openai payload messages must be an array")

        try:
            response = self._client.post(
                "/chat/completions", json={"model": self.model, "messages": messages}
            )
        except httpx.HTTPError as exc:
            raise ExecutionError(f"OpenAI-compatible request failed: {exc}", retryable=True) from exc
        context.check_active()
        if response.status_code < 200 or response.status_code >= 300:
            retryable = response.status_code == 429 or response.status_code >= 500
            raise ExecutionError(
                f"OpenAI-compatible service returned HTTP {response.status_code}: "
                f"{response.text[:1000]}",
                retryable=retryable,
            )
        try:
            data = response.json()
            content = data["choices"][0]["message"]["content"]
        except (ValueError, KeyError, IndexError, TypeError) as exc:
            raise ExecutionError("OpenAI-compatible response has no message content") from exc
        if not isinstance(content, str):
            raise ExecutionError("OpenAI-compatible message content must be a string")
        context.check_active()
        return canonical_json(
            {
                "content": content,
                "model": data.get("model", self.model),
                "usage": data.get("usage"),
            }
        )

    @staticmethod
    def _payload(raw: str) -> dict[str, Any]:
        try:
            value = json.loads(raw or "{}")
        except json.JSONDecodeError as exc:
            # A plain string is also a useful user message.
            return {"input": raw}
        if not isinstance(value, dict):
            return {"input": value}
        return value
