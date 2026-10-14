import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('client', Path(__file__).parents[1] / 'python-assistant/java_api_client.py')
client = importlib.util.module_from_spec(spec)
spec.loader.exec_module(client)

class PythonClientTest(unittest.TestCase):
    def test_accepts_loopback(self):
        self.assertEqual(client.JavaApiClient('http://127.0.0.1:8086/').base_url, 'http://127.0.0.1:8086')

    def test_rejects_remote_urls_and_userinfo(self):
        for url in ['http://example.com:8086', 'http://demo:secret@localhost:8086', 'http://localhost:8086/api', 'http://localhost:8086?secret=x', 'http://localhost', 'file:///tmp/file']:
            with self.subTest(url=url), self.assertRaises(ValueError):
                client.JavaApiClient(url)

    def test_rejects_foreign_api_paths(self):
        c = client.JavaApiClient('http://localhost:8086')
        for path in ['https://example.com', '//example.com/api', '/api/../x']:
            with self.subTest(path=path), self.assertRaises(ValueError):
                c.call('GET', path)

    def test_login_captures_csrf_and_logout_clears_it(self):
        c = client.JavaApiClient('http://localhost:8086')
        with patch.object(c, 'call', return_value={'csrf':'opaque-csrf', 'user':{'id':1}}) as call:
            self.assertEqual(c.login('demo', 'test-password'), {'id':1})
            self.assertEqual(c.csrf, 'opaque-csrf')
            c.logout()
            call.assert_called_with('POST', '/api/logout', {})
            self.assertIsNone(c.csrf)

    def test_logout_clears_csrf_on_error(self):
        c = client.JavaApiClient('http://localhost:8086')
        c.csrf = 'opaque'
        with patch.object(c, 'call', side_effect=client.ApiError('failed')):
            with self.assertRaises(client.ApiError):
                c.logout()
        self.assertIsNone(c.csrf)

    def test_redirects_are_refused(self):
        with self.assertRaises(client.ApiError):
            client.NoRedirect().redirect_request(None, None, 302, '', {}, 'http://example.com')

if __name__ == '__main__':
    unittest.main()
