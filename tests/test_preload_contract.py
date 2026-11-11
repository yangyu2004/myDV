"""Exercise the selector's actual smali branches with synthetic model objects.

This small instruction harness is not an Android runtime or DEX verifier.
Unknown instructions fail rather than silently skipping behavior.
"""
import ast
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'smali/com/github/mytv/dv/helper/VideoPreloadHelper.smali'


def select_url(aweme, resolution, source=None):
    source = SOURCE.read_text() if source is None else source
    method = source.split('.method private static selectUrlByQuality(', 1)[1].split('.end method', 1)[0]
    lines = [line.strip() for line in method.splitlines()[1:]
             if line.strip() and not line.strip().startswith(('.', '#'))]
    labels = {line: i for i, line in enumerate(lines) if line.startswith(':')}
    registers, result, pc = {'p0': aweme}, None, 0

    def call(signature, args):
        name = signature.split('->')[1].split('(')[0]
        if name == 'getVideoResolution':
            return resolution
        obj = args[0]
        if obj is None:
            raise AssertionError('Unexpected null dereference in selector')
        getters = {'getVideo': 'video', 'getBitRate': 'bitrates', 'getPlayAddr': 'address',
                   'getUrlList': 'urls', 'getGearName': 'gear'}
        if name in getters:
            return obj.get(getters[name])
        if name == 'isEmpty':
            return len(obj) == 0
        if name == 'size':
            return len(obj)
        if name == 'get':
            return obj[args[1]]
        if name == 'iterator':
            return {'items': obj, 'index': 0}
        if name == 'hasNext':
            return obj['index'] < len(obj['items'])
        if name == 'next':
            value = obj['items'][obj['index']]
            obj['index'] += 1
            return value
        if name == 'equals':
            return obj == args[1]
        if name == 'contains':
            return args[1] in obj
        raise AssertionError('Unsupported call: ' + signature)

    for _ in range(1000):
        line = lines[pc]
        pc += 1
        if line.startswith((':', 'check-cast ')):
            continue
        op, operands = line.split(' ', 1)
        parts = [part.strip() for part in operands.split(',')]
        if op == 'const/4':
            registers[parts[0]] = int(parts[1], 0)
        elif op == 'const-string':
            registers[parts[0]] = ast.literal_eval(operands.split(',', 1)[1].strip())
        elif op.startswith('invoke-'):
            match = re.fullmatch(r'\{([^}]*)\}, (.+)', operands)
            args = [registers[r.strip()] for r in match[1].split(',') if r.strip()]
            result = call(match[2], args)
        elif op in ('move-result', 'move-result-object'):
            registers[operands] = result
        elif op in ('if-eqz', 'if-nez'):
            zero = registers[parts[0]] is None or registers[parts[0]] == 0
            if zero == (op == 'if-eqz'):
                pc = labels[parts[1]]
        elif op == 'if-ge':
            if registers[parts[0]] >= registers[parts[1]]:
                pc = labels[parts[2]]
        elif op == 'goto':
            pc = labels[operands]
        elif op == 'add-int/lit8':
            registers[parts[0]] = registers[parts[1]] + int(parts[2], 0)
        elif op == 'return-object':
            value = registers[operands]
            return None if value == 0 else value
        else:
            raise AssertionError('Unsupported instruction: ' + line)
    raise AssertionError('Selector exceeded instruction limit')


def video(urls, bitrates=None):
    return {'video': {'address': {'urls': urls}, 'bitrates': bitrates}}


def bitrate(gear, urls):
    return {'gear': gear, 'address': {'urls': urls}}


class PreloadContractTests(unittest.TestCase):
    def test_null_input_and_missing_video(self):
        for aweme in (None, {}, {'video': None}):
            with self.subTest(aweme=aweme):
                self.assertIsNone(select_url(aweme, '720p'))

    def test_auto_uses_default_instead_of_first_bitrate(self):
        aweme = video(['default-url'], [bitrate('h264_720', ['720-url'])])
        for setting in ('auto', 'unknown'):
            with self.subTest(setting=setting):
                self.assertEqual(select_url(aweme, setting), 'default-url')

    def test_explicit_quality_selects_matching_bitrate(self):
        rates = [bitrate('h264_' + q, [q + '-url']) for q in ('480', '720', '1080')]
        for quality in ('480', '720', '1080'):
            with self.subTest(quality=quality):
                self.assertEqual(select_url(video(['default-url'], rates), quality + 'p'), quality + '-url')

    def test_missing_or_unusable_bitrate_falls_back_to_default(self):
        cases = (None, [], [None, {'gear': None}], [bitrate('h264_480', ['480-url'])],
                 [{'gear': 'h264_720', 'address': None}], [bitrate('h264_720', None)],
                 [bitrate('h264_720', []), bitrate('h265_720', ['later-url'])])
        for rates in cases:
            with self.subTest(rates=rates):
                self.assertEqual(select_url(video(['default-url'], rates), '720p'), 'default-url')

    def test_url_preference_and_first_entry_fallback(self):
        cases = ((['first-cdn', 'https://douyin.com/play'], 'https://douyin.com/play'),
                 (['first-cdn', 'https://douyin.com/douyinvod'], 'first-cdn'),
                 ([None, 'https://douyin.com/play'], 'https://douyin.com/play'),
                 ([None, 'second-cdn'], 'second-cdn'),
                 (['first-cdn', 'second-cdn'], 'first-cdn'), ([], None), (None, None))
        for urls, expected in cases:
            with self.subTest(urls=urls):
                self.assertEqual(select_url(video(urls), 'auto'), expected)
                self.assertEqual(select_url(video(['default-url'], [bitrate('720', urls)]), '720p'),
                                 expected if urls else 'default-url')
        self.assertIsNone(select_url(video([None, None]), 'auto'))

    def test_public_entry_delegates_inside_exception_handler(self):
        method = SOURCE.read_text().split('.method public static getPlayUrl(', 1)[1].split('.end method', 1)[0]
        self.assertEqual(method.count('->selectUrlByQuality('), 1)
        self.assertNotIn('->getPlayAddr(', method)
        self.assertIn('.catch Ljava/lang/Exception; {:try_start_0 .. :try_end_0}', method)

    def test_set_preload_count_uses_editor_descriptor_and_updates_state_flow(self):
        d0_source = (ROOT / 'smali/o5/d0.smali').read_text()
        method = d0_source.split('.method public static setPreloadCount(I)V', 1)[1].split('.end method', 1)[0]
        self.assertNotIn('SharedPreferences;->edit()Landroid/content/SharedPreferences;', method)
        self.assertNotIn('SharedPreferences;->putInt(', method)
        self.assertNotIn('SharedPreferences;->apply()V', method)
        self.assertIn('SharedPreferences;->edit()Landroid/content/SharedPreferences$Editor;', method)
        self.assertIn('SharedPreferences$Editor;->putInt(Ljava/lang/String;I)Landroid/content/SharedPreferences$Editor;', method)
        self.assertIn('SharedPreferences$Editor;->apply()V', method)
        self.assertIn('Lo5/d0;->d:Li7/g0;', method)

        u1_source = (ROOT / 'smali/n5/u1.smali').read_text()
        self.assertNotIn('sget-object v4, Lq5/s;->j:[Lq5/s;', u1_source)
        self.assertIn('invoke-static {}, Lq5/s;->values()[Lq5/s;', u1_source)
        self.assertIn('Lo5/d0;->d:Li7/g0;', u1_source)
        self.assertIn('Lf1/v;->m(Li7/e0;Lf1/p;)Lf1/f1;', u1_source)

    def test_preload_window_cancellation_and_cache_resilience(self):
        helper_source = SOURCE.read_text()
        task_source = (ROOT / 'smali/com/github/mytv/dv/helper/VideoPreloadHelper$1.smali').read_text()
        factory_method = helper_source.split(
            '.method public static getCacheDataSourceFactory(Landroidx/media3/datasource/DataSource$Factory;)', 1
        )[1].split('.end method', 1)[0]
        self.assertIn('const/4 v2, 0x3', factory_method)
        self.assertIn('setFlags(I)', factory_method)
        self.assertIn('sPendingList:Ljava/util/List;', factory_method)
        self.assertIn('cancelOutOfWindowTasks(', helper_source)
        self.assertIn('CacheWriter;->cancel()V', task_source)
        self.assertIn('Future;->cancel(Z)Z', task_source)


if __name__ == '__main__':
    unittest.main()
