"""The llama-swap client against a canned stdlib HTTP server on loopback."""

import json
import threading
import time
import traceback
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import helpers  # puts diary_brain on sys.path

from diary_brain.llm import LlamaSwap, LlmError


class Canned(BaseHTTPRequestHandler):
    def do_GET(self):
        self._answer(None)

    def do_POST(self):
        self._answer(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))

    def _answer(self, body):
        self.server.requests.append((self.command, self.path, body))
        status, answer = self.server.routes.get(self.path, (404, b""))
        raw = answer if isinstance(answer, bytes) else json.dumps(answer).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def log_message(self, *args):
        pass


def chat(content):
    return 200, {"choices": [{"message": {"role": "assistant", "content": content}}]}


class LlamaSwapTest(unittest.TestCase):
    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Canned)
        self.server.routes, self.server.requests = {}, []
        threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.llm = LlamaSwap(f"http://127.0.0.1:{self.server.server_port}", timeout_s=10)

    def test_chat_json_sends_schema_and_temperature_zero(self):
        self.server.routes["/v1/chat/completions"] = chat('{"scale": 4}')
        messages = [{"role": "user", "content": "made up"}]
        schema = {"type": "object", "properties": {"scale": {"type": "integer"}}}

        self.assertEqual(self.llm.chat_json("diary:9b", messages, schema), {"scale": 4})

        self.assertEqual(
            self.server.requests,
            [
                (
                    "POST",
                    "/v1/chat/completions",
                    {
                        "model": "diary:9b",
                        "messages": messages,
                        "temperature": 0,
                        "response_format": {
                            "type": "json_schema",
                            "json_schema": {"name": "analysis", "schema": schema, "strict": True},
                        },
                    },
                )
            ],
        )

    def test_chat_json_non_json_content_raises(self):
        for content in ("not json, secret words", "[1]", None):
            self.server.routes["/v1/chat/completions"] = chat(content)
            with self.assertRaises(LlmError):
                self.llm.chat_json("diary:9b", [], {})

    def test_embed_timeout_covers_a_stalled_server(self):
        llm = LlamaSwap(helpers.stalled_server(self))  # the client's own timeout is 900 s
        started = time.monotonic()
        with self.assertRaises(LlmError):
            llm.embed("embed", ["made up"], timeout_s=0.2)
        self.assertLess(time.monotonic() - started, 5)

    def test_embed_returns_vectors_in_input_order(self):
        self.server.routes["/v1/embeddings"] = 200, {
            "data": [{"index": 1, "embedding": [0.0, 1.0]}, {"index": 0, "embedding": [1.0, 0.0]}]
        }
        self.assertEqual(self.llm.embed("embedder", ["a", "b"]), [[1.0, 0.0], [0.0, 1.0]])
        self.assertEqual(self.server.requests[0][2], {"model": "embedder", "input": ["a", "b"]})
        with self.assertRaises(LlmError):  # one vector short
            self.llm.embed("embedder", ["a", "b", "c"])

    def test_http_500_raises_llm_error(self):
        self.server.routes["/v1/chat/completions"] = 500, b"echo of the secret words"
        with self.assertRaises(LlmError) as caught:
            self.llm.chat_json("diary:9b", [{"role": "user", "content": "secret words"}], {})
        self.assertEqual(str(caught.exception), "HTTPError 500")
        self.assertNotIn("secret", "".join(traceback.format_exception(caught.exception)))

    def test_non_json_body_and_wrong_shape_raise(self):
        for answer in (b"<html>secret words</html>", {"unexpected": 1}, [1]):
            self.server.routes["/running"] = 200, answer
            with self.assertRaises(LlmError) as caught:
                self.llm.running()
            self.assertNotIn("secret", "".join(traceback.format_exception(caught.exception)))

    def test_unreachable_raises_llm_error(self):
        self.server.shutdown()
        self.server.server_close()
        with self.assertRaises(LlmError):
            self.llm.running()

    def test_running_filters_stopped(self):
        states = {"a": "ready", "b": "starting", "c": "stopping", "d": "stopped"}
        self.server.routes["/running"] = 200, {"running": [{"model": m, "state": s} for m, s in states.items()]}
        self.assertEqual(self.llm.running(), ["a", "b", "c"])

    def serve_model(self, path, size):
        self.server.routes["/upstream/diary:9b/props"] = 200, {"model_alias": "diary:9b", "model_path": path}
        self.server.routes["/upstream/diary:9b/v1/models"] = 200, {
            "object": "list",
            "data": [{"id": "diary:9b", "object": "model", "meta": {"size": size, "n_params": 9}}],
        }

    def test_identity_changes_with_file(self):
        self.serve_model("/cache/one/Synthetic-Q4.gguf", 100)
        first = self.llm.identity("diary:9b")
        self.assertEqual(first, "diary:9b@Synthetic-Q4.gguf:100")
        self.serve_model("/cache/one/Synthetic-Q5.gguf", 100)
        self.assertEqual(self.llm.identity("diary:9b"), "diary:9b@Synthetic-Q5.gguf:100")
        self.serve_model("/cache/two/Synthetic-Q4.gguf", 101)
        self.assertEqual(self.llm.identity("diary:9b"), "diary:9b@Synthetic-Q4.gguf:101")


if __name__ == "__main__":
    unittest.main()
