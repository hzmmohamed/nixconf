"""The llama-swap client: chat with a JSON schema, embeddings, what is loaded, and which
model file is behind an alias. Requests and answers carry diary text, so LlmError names
only the failure (class and HTTP status), never a body."""

import http.client
import json
import os
import urllib.error
import urllib.request


class LlmError(Exception):
    """Transport error, non-2xx, non-JSON, or a wrong shape. The message holds no content."""


class LlamaSwap:
    def __init__(self, base_url: str, timeout_s: float = 900):
        self.base_url = base_url.rstrip("/")
        self.timeout_s = timeout_s  # covers llama-swap's cold start (up to 600 s)
        # No proxy from the environment: diary text stays on this host.
        self._opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def _request(self, path: str, body: dict | None = None, timeout_s: float | None = None):
        """GET, or POST of [body]; the parsed JSON answer. [timeout_s] overrides the client's."""
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base_url + path, data, {"Content-Type": "application/json"})
        # `from None` everywhere: the causes hold the response body.
        try:
            with self._opener.open(request, timeout=timeout_s or self.timeout_s) as response:
                return json.loads(response.read())
        except urllib.error.HTTPError as e:
            e.close()
            raise LlmError(f"HTTPError {e.code}") from None
        except (OSError, http.client.HTTPException, ValueError) as e:
            raise LlmError(type(e).__name__) from None

    def chat_json(self, model: str, messages: list[dict], schema: dict) -> dict:
        answer = self._request(
            "/v1/chat/completions",
            {
                "model": model,
                "messages": messages,
                "temperature": 0,
                "response_format": {
                    "type": "json_schema",
                    "json_schema": {"name": "analysis", "schema": schema, "strict": True},
                },
            },
        )
        try:
            parsed = json.loads(answer["choices"][0]["message"]["content"])
        except (LookupError, TypeError, ValueError) as e:
            raise LlmError(type(e).__name__) from None
        if not isinstance(parsed, dict):
            raise LlmError("wrong shape")
        return parsed

    def embed(self, model: str, texts: list[str], timeout_s: float | None = None) -> list[list[float]]:
        """[timeout_s]: for a caller someone is waiting on; the default covers a cold start."""
        answer = self._request("/v1/embeddings", {"model": model, "input": texts}, timeout_s)
        try:
            rows = sorted(answer["data"], key=lambda row: row["index"])
            vectors = [[float(x) for x in row["embedding"]] for row in rows]
        except (LookupError, TypeError, ValueError) as e:
            raise LlmError(type(e).__name__) from None
        if len(vectors) != len(texts):
            raise LlmError("wrong shape")
        return vectors

    def running(self) -> list[str]:
        """Models llama-swap has loaded, or is loading or stopping."""
        answer = self._request("/running")
        try:
            return [m["model"] for m in answer["running"] if m["state"] != "stopped"]
        except (LookupError, TypeError) as e:
            raise LlmError(type(e).__name__) from None

    def identity(self, model: str) -> str:
        """`alias@file:size`, which changes when the alias starts serving another file.
        Loads the model if needed. Field names from llama.cpp 1.2.0, server-context.cpp:
        `/props` `model_path` is the GGUF's path; `/v1/models` `data[0].meta.size` is the
        bytes of its tensors. (`data[0].id` is the --alias when set, so not the file.)"""
        props = self._request(f"/upstream/{model}/props")
        models = self._request(f"/upstream/{model}/v1/models")
        try:
            name = os.path.basename(props["model_path"])
            size = int(models["data"][0]["meta"]["size"])
        except (LookupError, TypeError, ValueError) as e:
            raise LlmError(type(e).__name__) from None
        if not name:
            raise LlmError("wrong shape")
        return f"{model}@{name}:{size}"
