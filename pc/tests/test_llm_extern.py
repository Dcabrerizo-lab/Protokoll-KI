"""Gemeinsamer Inferenzdienst (PK_LLAMA_URL): kein eigener llama-server, Schlüssel wird mitgeschickt,
falscher Schlüssel oder nicht erreichbar ergibt eine klare Fehlermeldung."""
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from pkpc import llm
from pkpc.generator import LlmError


class _Fake(BaseHTTPRequestHandler):
    key = "geheim"
    seen: list = []

    def log_message(self, *a):
        pass

    def _ok(self):
        if self.headers.get("Authorization") != "Bearer " + self.key:
            self.send_response(401)
            self.end_headers()
            return False
        return True

    def do_GET(self):
        if self.path == "/health":
            self.send_response(200)
            self.end_headers()
            return
        if not self._ok():
            return
        body = json.dumps({"default_generation_settings": {"n_ctx": 16384}}).encode()
        self.send_response(200)
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if not self._ok():
            return
        req = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        _Fake.seen.append(req)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for piece in ["<think>x</think>", "Hallo", " Welt"]:
            self.wfile.write(b"data: " + json.dumps({"choices": [{"delta": {"content": piece}}]}).encode() + b"\n\n")
        self.wfile.write(b"data: [DONE]\n\n")


@pytest.fixture()
def fake():
    srv = ThreadingHTTPServer(("127.0.0.1", 0), _Fake)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


def test_external_service(fake, monkeypatch, tmp_path):
    monkeypatch.setenv("PK_LLAMA_URL", fake)
    monkeypatch.setenv("PK_LLAMA_KEY", "geheim")
    monkeypatch.setattr(llm, "server_binary", lambda: pytest.fail("darf keinen eigenen Server starten"))
    m = llm.LocalLlm(tmp_path / "egal.gguf", 8192)
    assert m.settings == "extern" and m.context_size == 16384
    assert m.complete("sys", "nutzer", 50, 0.2, None, None) == "Hallo Welt"
    assert _Fake.seen[-1]["messages"][1]["content"] == "nutzer"
    m.close()


def test_external_wrong_key(fake, monkeypatch, tmp_path):
    monkeypatch.setenv("PK_LLAMA_URL", fake)
    monkeypatch.setenv("PK_LLAMA_KEY", "falsch")
    m = llm.LocalLlm(tmp_path / "egal.gguf", 8192)
    with pytest.raises(LlmError):
        m.complete("sys", "nutzer", 50, 0.2, None, None)


def test_external_bad_url(monkeypatch, tmp_path):
    monkeypatch.setenv("PK_LLAMA_URL", "https://extern.example")
    with pytest.raises(LlmError):
        llm.LocalLlm(tmp_path / "egal.gguf", 8192)


def test_unreachable(monkeypatch, tmp_path):
    monkeypatch.setenv("PK_LLAMA_URL", "http://127.0.0.1:1")
    real = llm.LocalLlm._wait_ready
    monkeypatch.setattr(llm.LocalLlm, "_wait_ready", lambda self, timeout: real(self, 1))
    with pytest.raises(LlmError, match="antwortet nicht"):
        llm.LocalLlm(tmp_path / "egal.gguf", 8192)


def test_public_only_and_download_only(tmp_path, monkeypatch):
    """Mietserver: Kopplungslink nur mit der öffentlichen Adresse; --download-only meldet vollständige Pakete."""
    from pkpc import catalog, hausserver
    monkeypatch.setenv("PK_EXTRA_ADDRESSES", "https://miete.example:8450")
    monkeypatch.setenv("PK_PUBLIC_ONLY", "1")
    haus = hausserver.Haus(tmp_path / "h", catalog.by_id("kompakt"), make_processor=lambda *a, **k: None)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    try:
        assert haus.urls == ["https://miete.example:8450"]
    finally:
        srv.shutdown()
        import shutil
        shutil.rmtree(haus.work, ignore_errors=True)
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    assert hausserver.download_only(catalog.by_id("kompakt")) == 0
    monkeypatch.setattr(catalog, "is_installed", lambda s: False)

    class D:
        running = False
        error = "kein Netz"

        def start(self, s):
            pass

        def snapshot(self):
            return {"status": ""}
    monkeypatch.setattr(catalog, "Downloader", D)
    assert hausserver.download_only(catalog.by_id("kompakt")) == 1
