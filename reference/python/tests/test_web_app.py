import json
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest.mock import patch

from web_app import AppServer


class FakeEmbedder:
	identity = "test-web-model"
	dimensions = 2

	def embed_documents(self, texts):
		return [[1.0, 0.0] for _ in texts]

	def embed_query(self, text):
		return [1.0, 0.0]


class WebTests(unittest.TestCase):
	def setUp(self):
		self.temp = tempfile.TemporaryDirectory()
		self.server = AppServer(0, str(Path(self.temp.name) / "test.db"), FakeEmbedder(), "http://127.0.0.1:11434")
		self.url = f"http://127.0.0.1:{self.server.server_port}"
		self.thread = threading.Thread(target=self.server.serve_forever)
		self.thread.start()
		self.token = self.get('/api/config')["token"]

	def tearDown(self):
		self.server.shutdown()
		self.thread.join()
		self.server.server_close()
		self.temp.cleanup()

	def get(self, path):
		with urllib.request.urlopen(self.url + path) as response:
			return json.load(response)

	def post(self, path, data, origin=None, token=None):
		request = urllib.request.Request(self.url + path, data=json.dumps(data, ensure_ascii=False).encode(), headers={
			"Content-Type": "application/json", "Origin": origin or self.url, "X-App-Token": token or self.token,
		})
		with urllib.request.urlopen(request) as response:
			return json.load(response)

	def test_import_search_list_and_replace(self):
		self.assertEqual(self.get('/api/documents')['documents'], [])
		self.assertEqual(self.post('/api/ingest', {'name': '制度.md', 'text': '年假五天'})['chunks'], 1)
		self.assertEqual(self.get('/api/documents')['documents'][0]['source'], '网页导入：制度.md')
		result = self.post('/api/ask', {'question': '年假?', 'model': ''})
		self.assertEqual(result['results'][0]['text'], '年假五天')
		self.assertEqual(result['answer'], '')
		with patch('web_app.generate_with_ollama', return_value='五天 [1]') as generate:
			result = self.post('/api/ask', {'question': '年假?', 'model': 'example'})
			self.assertEqual(result['answer'], '五天 [1]')
			self.assertEqual(generate.call_args.args[2], 'example')
		self.post('/api/ingest', {'name': '制度.md', 'text': '年假十天'})
		self.assertEqual(self.post('/api/ask', {'question': '年假?'})['results'][0]['text'], '年假十天')
		self.assertEqual(len(self.get('/api/documents')['documents']), 1)

	def test_empty_and_invalid_input(self):
		self.assertEqual(self.post('/api/ask', {'question': '没有文档'})['results'], [])
		for path, data in [('/api/ask', {'question': ' '}), ('/api/ingest', {'name': '../a.md', 'text': 'x'}), ('/api/ingest', {'name': 'a.pdf', 'text': 'x'}), ('/api/ingest', {'name': 'a.md', 'text': ''})]:
			with self.subTest(data=data), self.assertRaises(urllib.error.HTTPError) as error:
				self.post(path, data)
			self.assertEqual(error.exception.code, 400)

	def test_cross_origin_and_bad_token_rejected(self):
		for origin, token in [('http://evil.example', self.token), (self.url, 'invalid')]:
			with self.assertRaises(urllib.error.HTTPError) as error:
				self.post('/api/ingest', {'name': 'a.md', 'text': 'x'}, origin, token)
			self.assertEqual(error.exception.code, 403)
		self.assertEqual(self.get('/api/documents')['documents'], [])

	def test_index_and_invalid_host(self):
		with urllib.request.urlopen(self.url + '/') as response:
			self.assertIn('本地知识库', response.read().decode())
		request = urllib.request.Request(self.url + '/', headers={'Host': 'evil.example'})
		with self.assertRaises(urllib.error.HTTPError) as error:
			urllib.request.urlopen(request)
		self.assertEqual(error.exception.code, 403)


if __name__ == '__main__':
	unittest.main()
