"""Static privacy gates for the request logger; device Logcat still needs testing."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class LogContractTests(unittest.TestCase):
    def test_raw_cookie_logger_and_caller_are_removed(self):
        for path in ('smali/com/github/mytv/dv/MyLog.smali', 'smali/o5/a0.smali'):
            with self.subTest(path=path):
                source = (ROOT / path).read_text()
                self.assertNotIn('logCookie(', source)

    def test_http_log_does_not_read_sensitive_arguments(self):
        source = (ROOT / 'smali/com/github/mytv/dv/MyLog.smali').read_text()
        method = source.split('.method public static logHttp(', 1)[1].split('.end method', 1)[0]
        self.assertIsNone(re.search(r'\bp[123]\b', method))
        self.assertIn('HTTP status: ', method)
        self.assertNotIn('Successfully injected ttwid into cookie: ', source)
        self.assertNotIn('fetchTtwidDirect success: ', source)


if __name__ == '__main__':
    unittest.main()
