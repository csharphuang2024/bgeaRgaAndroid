from __future__ import annotations

import argparse
import json
import secrets
import sqlite3
import sys
import urllib.error
import urllib.request
from dataclasses import asdict
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from typing import Any

from knowledge_demo import BgeEmbedder, Embedder, KnowledgeBase, SqliteVecStore, generate_with_ollama


WEB_DIR = Path(__file__).resolve().parent / "web"
MAX_REQUEST_BYTES = 2 * 1024 * 1024


class AppServer(HTTPServer):
	def __init__(self, port: int, db: str, embedder: Embedder, ollama_url: str):
		super().__init__(("127.0.0.1", port), Handler)
		self.db = db
		self.embedder = embedder
		self.ollama_url = ollama_url.rstrip("/")
		self.token = secrets.token_urlsafe(32)

	def store(self) -> SqliteVecStore:
		return SqliteVecStore(self.db, self.embedder.identity, self.embedder.dimensions)


class Handler(BaseHTTPRequestHandler):
	server: AppServer

	def send_bytes(self, status: int, body: bytes, content_type: str) -> None:
		self.send_response(status)
		self.send_header("Content-Type", content_type)
		self.send_header("Content-Length", str(len(body)))
		self.send_header("Cache-Control", "no-store")
		self.send_header("X-Content-Type-Options", "nosniff")
		self.send_header("Content-Security-Policy", "default-src 'self'; style-src 'self'; script-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'")
		self.end_headers()
		self.wfile.write(body)

	def json_response(self, status: int, data: Any) -> None:
		self.send_bytes(status, json.dumps(data, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

	def valid_host(self) -> bool:
		return self.headers.get("Host") == f"127.0.0.1:{self.server.server_port}"

	def do_GET(self) -> None:
		if not self.valid_host():
			self.json_response(403, {"error": "请通过本机 127.0.0.1 地址访问"})
			return
		files = {"/": ("index.html", "text/html; charset=utf-8"), "/app.js": ("app.js", "text/javascript; charset=utf-8"), "/style.css": ("style.css", "text/css; charset=utf-8")}
		try:
			if self.path in files:
				name, content_type = files[self.path]
				self.send_bytes(200, (WEB_DIR / name).read_bytes(), content_type)
			elif self.path == "/api/config":
				self.json_response(200, {"token": self.server.token, "database": str(Path(self.server.db).resolve()), "ollama_url": self.server.ollama_url})
			elif self.path == "/api/documents":
				with self.server.store() as store:
					self.json_response(200, {"documents": store.list_documents()})
			elif self.path == "/api/models":
				with urllib.request.urlopen(self.server.ollama_url + "/api/tags", timeout=10) as response:
					data = json.load(response)
				self.json_response(200, {"models": [model["name"] for model in data["models"]]})
			else:
				self.json_response(404, {"error": "页面不存在"})
		except (OSError, sqlite3.Error, ValueError, KeyError) as exc:
			self.json_response(502, {"error": str(exc)})

	def do_POST(self) -> None:
		origin = f"http://127.0.0.1:{self.server.server_port}"
		if not self.valid_host() or self.headers.get("Origin") != origin or not secrets.compare_digest(self.headers.get("X-App-Token", ""), self.server.token):
			self.json_response(403, {"error": "请求来源无效，请刷新页面重试"})
			return
		try:
			if self.headers.get_content_type() != "application/json":
				raise ValueError("请求必须是 JSON")
			length = int(self.headers.get("Content-Length", "0"))
			if length <= 0 or length > MAX_REQUEST_BYTES:
				raise ValueError("请求为空或超过 2 MiB 限制")
			data = json.loads(self.rfile.read(length).decode("utf-8"))
			if not isinstance(data, dict):
				raise ValueError("请求格式无效")
			with self.server.store() as store:
				kb = KnowledgeBase(self.server.embedder, store)
				if self.path == "/api/ingest":
					name, text = data.get("name"), data.get("text")
					if not isinstance(name, str) or not name or len(name) > 255 or any(c in name for c in "/\\\x00") or Path(name).suffix.lower() not in {".txt", ".md"}:
						raise ValueError("文件名无效，仅支持 .txt 和 .md")
					if not isinstance(text, str):
						raise ValueError("文件内容无效")
					count = kb.ingest("网页导入：" + name, text.lstrip("\ufeff"))
					self.json_response(200, {"name": name, "chunks": count})
				elif self.path == "/api/ask":
					question, model = data.get("question"), data.get("model", "")
					if not isinstance(question, str) or not isinstance(model, str):
						raise ValueError("问题或模型名无效")
					results = kb.search(question, limit=3)
					answer = generate_with_ollama(question, results, model, self.server.ollama_url) if results and model else ""
					self.json_response(200, {"answer": answer, "results": [asdict(result) for result in results]})
				else:
					self.json_response(404, {"error": "接口不存在"})
		except urllib.error.HTTPError as exc:
			detail = exc.read(4096).decode("utf-8", errors="replace")
			self.json_response(502, {"error": f"Ollama 返回 HTTP {exc.code}: {detail}"})
		except (ValueError, UnicodeError, OSError, sqlite3.Error, RuntimeError) as exc:
			self.json_response(400, {"error": str(exc)})


def main() -> int:
	parser = argparse.ArgumentParser(description="本地知识库网页界面")
	parser.add_argument("--port", type=int, default=8765)
	parser.add_argument("--db", default="knowledge.db")
	parser.add_argument("--model-dir")
	parser.add_argument("--cache-dir")
	parser.add_argument("--ollama-url", default="http://127.0.0.1:11434")
	args = parser.parse_args()
	try:
		embedder = BgeEmbedder(args.cache_dir, args.model_dir)
		with AppServer(args.port, args.db, embedder, args.ollama_url) as server:
			with server.store():
				pass
			print(f"知识库网页：http://127.0.0.1:{server.server_port}  （按 Ctrl+C 停止）", flush=True)
			server.serve_forever()
	except KeyboardInterrupt:
		print("\n已停止。")
	except (OSError, ValueError, sqlite3.Error, RuntimeError, ImportError) as exc:
		print(f"启动失败：{exc}", file=sys.stderr)
		return 1
	return 0


if __name__ == "__main__":
	raise SystemExit(main())
