"""Optional standard-library client. Java owns authentication, business logic and MySQL."""
import argparse
import getpass
import http.cookiejar
import json
import os
import urllib.error
import urllib.parse
import urllib.request


class ApiError(Exception):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ApiError("Redirect refused; check JAVA_BASE_URL")


class JavaApiClient:
    def __init__(self, base_url):
        url = urllib.parse.urlsplit(base_url)
        if (url.scheme != 'http' or url.hostname not in ('127.0.0.1', 'localhost')
                or url.username or url.password or url.path not in ('', '/')
                or url.query or url.fragment or url.port is None):
            raise ValueError('Use a local Java URL such as http://127.0.0.1:8086')
        self.base_url = base_url.rstrip('/')
        self.csrf = None
        self.opener = urllib.request.build_opener(
            urllib.request.ProxyHandler({}), NoRedirect(),
            urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def call(self, method, path, payload=None):
        if not path.startswith('/api/') or any(x in path for x in ('://', '..', '#')):
            raise ValueError('Only relative /api/ paths are allowed')
        body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode('utf-8')
        headers = {'Content-Type': 'application/json', 'Origin': self.base_url}
        if self.csrf:
            headers['X-CSRF-Token'] = self.csrf
        req = urllib.request.Request(self.base_url + path, data=body, headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=15) as response:
                return json.load(response)
        except urllib.error.HTTPError as exc:
            # Do not dump headers, cookies, passwords or contract bodies.
            code = 'HTTP_ERROR'
            try:
                code = json.load(exc).get('error', {}).get('code', code)
            except (ValueError, AttributeError):
                pass
            raise ApiError(f'Java API returned HTTP {exc.code} ({code})') from None
        except urllib.error.URLError:
            raise ApiError('Cannot connect to Java service; check its port and startup log') from None

    def login(self, username, password):
        result = self.call('POST', '/api/login', {'username': username, 'password': password})
        self.csrf = result['csrf']
        return result['user']

    def logout(self):
        try:
            self.call('POST', '/api/logout', {})
        finally:
            self.csrf = None


def main():
    parser = argparse.ArgumentParser(description='Optional Python client for the Java website')
    parser.add_argument('command', choices=['summary', 'create-sample'])
    parser.add_argument('--base-url', default=os.getenv('JAVA_BASE_URL', 'http://127.0.0.1:8086'))
    parser.add_argument('--username', default=os.getenv('JAVA_USERNAME', 'demo'))
    parser.add_argument('--sample', choices=list('ABCDEFGH'), default='A')
    args = parser.parse_args()
    try:
        client = JavaApiClient(args.base_url)
        password = os.getenv('JAVA_PASSWORD') or getpass.getpass('Java account password: ')
        client.login(args.username, password)
        try:
            data = client.call('GET', '/api/bootstrap')
            if args.command == 'summary':
                print(json.dumps({k: len(data[k]) for k in ('projects', 'contracts', 'tasks', 'reports')}, ensure_ascii=False))
            else:
                sample = next(t for t in data['templates'] if t['id'] == args.sample)
                result = client.call('POST', '/api/contracts', {
                    'title': 'Python接口调用 · 虚构样例' + args.sample,
                    'category': '网站开发', 'content': sample['content']})
                print(json.dumps({'created_contract_id': result['id']}, ensure_ascii=False))
        finally:
            client.logout()
    except (ApiError, ValueError) as exc:
        parser.exit(1, str(exc) + '\n')


if __name__ == '__main__':
    main()
