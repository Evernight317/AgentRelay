from __future__ import annotations

import json

import httpx
import respx

from agentrelay_worker.executors.openai import OpenAIExecutor


class Context:
    def check_active(self) -> None:
        return None


@respx.mock
def test_openai_executor_uses_compatible_chat_completions(make_claim) -> None:
    route = respx.post("http://llm/v1/chat/completions").respond(
        200,
        json={
            "model": "model-x",
            "choices": [{"message": {"role": "assistant", "content": "real response"}}],
            "usage": {"total_tokens": 9},
        },
    )
    executor = OpenAIExecutor(api_key="key", base_url="http://llm/v1", model="model-x")
    try:
        result = json.loads(
            executor.execute(
                make_claim(node_type="openai", payload='{"input":"Say hello"}'), Context()
            )
        )
    finally:
        executor.close()

    assert result == {
        "content": "real response",
        "model": "model-x",
        "usage": {"total_tokens": 9},
    }
    request = route.calls[0].request
    assert request.headers["Authorization"] == "Bearer key"
    assert json.loads(request.content) == {
        "model": "model-x",
        "messages": [{"role": "user", "content": "Say hello"}],
    }
