import contextlib
import io
import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
import abogus
import test_douyin_api as api


class ApiContractTests(unittest.TestCase):
    def setUp(self):
        self.session = requests.Session()
        self.response = requests.Response()
        self.response.status_code = 200
        self.response._content = b'{"status_code":0,"aweme_list":[]}'
        self.session.send = Mock(return_value=self.response)

    def request(self, method='GET', extra=None):
        return api.sign_and_request(
            self.session, 'https://www.douyin.com',
            '/aweme/v1/web/aweme/listcollection/' if method == 'POST' else '/aweme/v1/web/aweme/favorite/',
            extra or {'cursor': '40', 'count': '20'},
            'https://www.douyin.com/user/self', method=method,
        )

    @patch.object(api, 'ABogus')
    def test_collection_posts_form_and_signs_query_as_post(self, signer):
        signer.return_value.generate_a_bogus.return_value = 'synthetic-signature'
        self.session.cookies.set('UIFID', 'synthetic-uifid', domain='.douyin.com')
        self.request('POST')
        request = self.session.send.call_args.args[0]
        query = parse_qs(urlsplit(request.url).query)
        body = parse_qs(request.body)
        self.assertEqual(request.method, 'POST')
        self.assertNotIn('cursor', query)
        self.assertEqual(query['a_bogus'], ['synthetic-signature'])
        self.assertEqual(body['cursor'], ['40'])
        self.assertEqual(body['count'], ['20'])
        self.assertEqual(body['aid'], ['6383'])
        self.assertNotIn('a_bogus', body)
        self.assertIn('application/x-www-form-urlencoded', request.headers['Content-Type'])
        self.assertEqual(request.headers['X-Secsdk-Csrf-Token'], 'DOWNGRADE')
        self.assertEqual(request.headers['Uifid'], 'synthetic-uifid')
        self.assertEqual(request.headers['x-tt-argus'], '1')
        signer.return_value.generate_a_bogus.assert_called_once_with(api.get_common_params(), method='POST')

    @patch.object(api, 'ABogus')
    def test_favorite_stays_get_with_signed_query(self, signer):
        signer.return_value.generate_a_bogus.return_value = 'synthetic-signature'
        self.request()
        request = self.session.send.call_args.args[0]
        self.assertEqual(request.method, 'GET')
        self.assertIsNone(request.body)
        self.assertEqual(parse_qs(urlsplit(request.url).query)['cursor'], ['40'])
        signer.return_value.generate_a_bogus.assert_called_once_with(
            {**api.get_common_params(), 'cursor': '40', 'count': '20'}, method='GET')

    def test_signature_method_is_part_of_actual_algorithm(self):
        signer = abogus.ABogus(api.UA)
        with patch.object(abogus, 'random', return_value=0.4), patch.object(abogus, 'randint', return_value=6), patch.object(abogus, 'time', return_value=1700000000):
            get = signer.generate_a_bogus({'aid': '6383'}, method='GET')
            post = signer.generate_a_bogus({'aid': '6383'}, method='POST')
            self.assertEqual(get, signer.generate_a_bogus({'aid': '6383'}))
            self.assertNotEqual(get, post)

    @patch.object(api, 'ABogus')
    def test_http_error_fails_without_echoing_sensitive_response(self, signer):
        signer.return_value.generate_a_bogus.return_value = 'synthetic-signature'
        self.response.status_code = 403
        self.response._content = b'sessionid=synthetic-private-response'
        with self.assertRaisesRegex(RuntimeError, '^HTTP 403$'):
            self.request('POST')

    def test_business_failure_is_not_success(self):
        with self.assertRaises(ValueError):
            api.checked_json({'text': '{"status_code":8,"aweme_list":[]}'})
        with self.assertRaises(ValueError):
            api.checked_json({'text': '<html>not JSON</html>'})
        self.assertEqual(api.checked_json({'text': '{"status_code":0,"aweme_list":[]}'})['aweme_list'], [])

    def test_missing_cookie_does_not_contact_service(self):
        with patch.object(api, 'get_douyin_ttwid') as register, patch.object(api.requests, 'Session', side_effect=AssertionError('must not create network session')), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(ValueError):
                api.test_douyin('')
        register.assert_not_called()

    def test_complete_flow_uses_post_for_collection(self):
        replies = [
            {'text': '{"status_code":0,"user":{"sec_uid":"synthetic-sec","uid":"1"}}', 'status_code': 200},
            {'text': '{"status_code":0,"aweme_list":[]}', 'status_code': 200},
            {'text': '{"status_code":0,"aweme_list":[]}', 'status_code': 200},
        ]
        with patch.object(api, 'get_douyin_ttwid', return_value='synthetic-ttwid'), patch.object(api, 'sign_and_request', side_effect=replies) as send, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(api.main(['sessionid=synthetic-cookie']), 0)
        self.assertEqual(send.call_args_list[-1].kwargs['method'], 'POST')
        self.assertEqual(send.call_args_list[-1].args[2], '/aweme/v1/web/aweme/listcollection/')

    def test_cli_failures_have_nonzero_status(self):
        with patch.object(api, 'test_douyin', side_effect=ValueError('invalid response')), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(api.main([]), 1)

    def test_profile_self_redacts_user_identifiers_from_stdout(self):
        replies = [
            {
                'text': '{"status_code":0,"user":{"nickname":"SensitiveNick","sec_uid":"MS4wLjABAAAA_SECRET","uid":"987654321"}}',
                'status_code': 200,
            },
            {'text': '{"status_code":0,"aweme_list":[]}', 'status_code': 200},
            {'text': '{"status_code":0,"aweme_list":[]}', 'status_code': 200},
        ]
        buf = io.StringIO()
        with patch.object(api, 'get_douyin_ttwid', return_value='synthetic-ttwid'), patch.object(api, 'sign_and_request', side_effect=replies), contextlib.redirect_stdout(buf):
            self.assertEqual(api.main(['sessionid=synthetic-cookie']), 0)
        out = buf.getvalue()
        self.assertNotIn('SensitiveNick', out)
        self.assertNotIn('MS4wLjABAAAA_SECRET', out)
        self.assertNotIn('987654321', out)

    def test_collection_pagination_uses_64bit_cursor_and_deserializes_cursor_field(self):
        root = Path(__file__).resolve().parents[1]
        serializer = (root / 'smali/com/github/mytv/dv/model/UserWorksResponse$$serializer.smali').read_text()
        self.assertIn('const-string v0, "cursor"', serializer)
        self.assertIn('Lr7/a;->c(Lkotlinx/serialization/descriptors/SerialDescriptor;I)J', serializer)

        k_source = (root / 'smali/q5/k.smali').read_text()
        self.assertIn('.field public E:J', k_source)
        self.assertNotIn('.field public E:I', k_source)
        k_exit = k_source.split('.method public final k()V', 1)[1].split('.end method', 1)[0]
        self.assertNotIn('Lq5/k;->C:Li7/g0;', k_exit)

        j_source = (root / 'smali/q5/j.smali').read_text()
        self.assertNotIn('long-to-int', j_source)
        self.assertIn('iput-wide v0, v8, Lq5/k;->E:J', j_source)

        a0_source = (root / 'smali/o5/a0.smali').read_text()
        u_method = a0_source.split('.method public final u(Ljava/lang/String;Ljava/lang/String;JIILl6/c;)Ljava/lang/Object;', 1)[1].split('.end method', 1)[0]
        self.assertIn('invoke-static {p3, p4}, Ljava/lang/String;->valueOf(J)Ljava/lang/String;', u_method)
        self.assertIn('invoke-static {p5}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;', u_method)
        self.assertIn('const-string v0, "cursor"', u_method)
        self.assertIn('const-string v0, "offset"', u_method)


if __name__ == '__main__':
    unittest.main()
