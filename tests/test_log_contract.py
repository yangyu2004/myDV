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

    def test_http_errors_and_danmaku_do_not_log_response_bodies(self):
        for path in ('smali/o5/g.smali', 'smali/o5/i.smali'):
            with self.subTest(path=path):
                source = (ROOT / path).read_text()
                self.assertNotIn('Lc7/m;->x0(ILjava/lang/String;)Ljava/lang/String;', source)

        a0_source = (ROOT / 'smali/o5/a0.smali').read_text()
        self.assertNotIn('Landroid/util/Log;->d(', a0_source)

        mylog_source = (ROOT / 'smali/com/github/mytv/dv/MyLog.smali').read_text()
        err_method = mylog_source.split('.method public static logError(', 1)[1].split('.end method', 1)[0]
        self.assertNotIn('append(Ljava/lang/Object;)', err_method)
        self.assertIn('getSimpleName()Ljava/lang/String;', err_method)

    def test_ttwid_connection_cleanup_and_in_memory_cookie_injection(self):
        source = (ROOT / 'smali/com/github/mytv/dv/MyLog.smali').read_text()
        self.assertIn('.field public static volatile sCachedTtwid:Ljava/lang/String;', source)
        self.assertIn('sLastTtwidFailMs:J', source)

        ensure_method = source.split('.method public static ensureCookie(', 1)[1].split('.end method', 1)[0]
        self.assertNotIn('SharedPreferences;->edit()', ensure_method)
        self.assertNotIn('SharedPreferences$Editor;->putString(', ensure_method)
        self.assertNotIn('"cookie_string"', ensure_method)

        fetch_method = source.split('.method public static fetchTtwidDirect()', 1)[1].split('.end method', 1)[0]
        self.assertIn('monitor-enter ', fetch_method)
        self.assertIn('disconnectQuietly(Ljava/net/HttpURLConnection;Ljava/io/OutputStream;)V', fetch_method)

        disc_method = source.split('.method private static disconnectQuietly(', 1)[1].split('.end method', 1)[0]
        self.assertIn('HttpURLConnection;->getInputStream()Ljava/io/InputStream;', disc_method)
        self.assertIn('HttpURLConnection;->getErrorStream()Ljava/io/InputStream;', disc_method)
        self.assertIn('HttpURLConnection;->disconnect()V', disc_method)

    def test_interceptor_uses_strict_douyin_domain_suffix(self):
        source = (ROOT / 'smali/o5/m.smali').read_text()
        self.assertNotIn('Lc7/m;->Y(', source)
        self.assertNotIn('douyinvod.com', source)
        self.assertIn('const-string v2, "douyin.com"', source)
        self.assertIn('Ljava/lang/String;->equals(Ljava/lang/Object;)Z', source)
        self.assertIn('const-string v2, ".douyin.com"', source)
        self.assertIn('Ljava/lang/String;->endsWith(Ljava/lang/String;)Z', source)


if __name__ == '__main__':
    unittest.main()
