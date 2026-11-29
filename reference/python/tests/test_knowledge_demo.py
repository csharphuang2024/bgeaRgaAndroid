import math
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from knowledge_demo import BgeEmbedder, KnowledgeBase, SqliteVecStore, generate_with_ollama, split_text


class FakeEmbedder:
	identity = "test-model"
	dimensions = 2

	def embed_documents(self, texts):
		return [[1.0, 0.0] if "年假" in text else [0.0, 1.0] for text in texts]

	def embed_query(self, text):
		return [1.0, 0.0] if "年假" in text else [0.0, 1.0]


class KnowledgeTests(unittest.TestCase):
	def test_explicit_local_model_path(self):
		with tempfile.TemporaryDirectory() as directory:
			with patch("fastembed.TextEmbedding") as model:
				BgeEmbedder(model_dir=directory)
				self.assertEqual(model.call_args.kwargs["specific_model_path"], str(Path(directory).resolve()))
				with self.assertRaises(ValueError):
					BgeEmbedder(model_dir=Path(directory) / "missing")
				self.assertEqual(model.call_count, 1)

	def setUp(self):
		self.temp = tempfile.TemporaryDirectory()
		self.db_path = Path(self.temp.name) / "test.db"
		self.embedder = FakeEmbedder()
		self.store = SqliteVecStore(self.db_path, self.embedder.identity, self.embedder.dimensions)
		self.kb = KnowledgeBase(self.embedder, self.store)

	def tearDown(self):
		self.store.close()
		self.temp.cleanup()

	def test_split_overlap_and_invalid_options(self):
		self.assertEqual(split_text("abcdefghij", 4, 1), ["abcd", "defg", "ghij"])
		self.assertEqual(split_text("   "), [])
		for size, overlap in [(0, 0), (3, 3), (3, -1)]:
			with self.assertRaises(ValueError):
				split_text("text", size, overlap)

	def test_ingest_search_replace_and_persistence(self):
		self.kb.ingest("leave.md", "年假有五天")
		self.kb.ingest("expenses.md", "报销需要发票")
		results = self.kb.search("年假有多少天？", 2)
		self.assertEqual([r.source for r in results], ["leave.md", "expenses.md"])
		self.assertAlmostEqual(results[0].distance, 0)
		self.assertEqual(len(self.kb.search("年假", 5, max_distance=0.1)), 1)
		self.kb.ingest("leave.md", "年假有十天")
		self.assertEqual(self.kb.search("年假")[0].text, "年假有十天")
		with SqliteVecStore(self.db_path, self.embedder.identity, self.embedder.dimensions) as reopened:
			self.assertEqual(reopened.search([1, 0], 5)[0].text, "年假有十天")
			self.assertEqual(len(reopened.search([1, 0], 5)), 2)

	def test_bad_replacement_does_not_destroy_old_document(self):
		self.kb.ingest("leave.md", "年假有五天")
		for vectors in [[], [[0, 0]], [[math.nan, 0]], [[1]]]:
			with self.assertRaises(ValueError):
				self.store.replace_document("leave.md", ["replacement"], vectors)
		with self.assertRaises(ValueError):
			self.kb.ingest("leave.md", "   ")
		self.assertEqual(self.kb.search("年假")[0].text, "年假有五天")

	def test_failed_write_rolls_back_vectors_and_chunks(self):
		self.kb.ingest("leave.md", "年假有五天")
		self.store._db.execute("CREATE TRIGGER reject_insert BEFORE INSERT ON chunks BEGIN SELECT RAISE(ABORT, 'rejected'); END")
		with self.assertRaises(sqlite3.IntegrityError):
			self.kb.ingest("leave.md", "年假有十天")
		self.assertEqual(self.kb.search("年假")[0].text, "年假有五天")

	def test_model_mismatch_and_invalid_queries(self):
		with self.assertRaises(ValueError):
			SqliteVecStore(self.db_path, "another-model", 2)
		with self.assertRaises(ValueError):
			self.kb.search(" ")
		with self.assertRaises(ValueError):
			self.store.search([1, 0], 0)
		with self.assertRaises(ValueError):
			self.store.search([1, 0], 1, math.nan)

	def test_ollama_request_includes_citations_and_validates_response(self):
		self.kb.ingest("leave.md", "年假有五天")
		results = self.kb.search("年假")
		with patch("knowledge_demo.urllib.request.urlopen") as request:
			request.return_value.__enter__.return_value.read.return_value = b'{"response":"answer [1]"}'
			self.assertEqual(generate_with_ollama("年假？", results, "model", "http://localhost:11434"), "answer [1]")
			sent = request.call_args.args[0]
			self.assertIn("年假有五天", sent.data.decode("utf-8"))
			self.assertTrue(sent.full_url.endswith("/api/generate"))
		with patch("knowledge_demo.urllib.request.urlopen") as request:
			request.return_value.__enter__.return_value.read.return_value = b'{}'
			with self.assertRaises(ValueError):
				generate_with_ollama("年假？", results, "model", "http://localhost:11434")


if __name__ == "__main__":
	unittest.main()
