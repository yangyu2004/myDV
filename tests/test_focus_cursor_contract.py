"""Static gates for the v2 focus cursor patch; on-device rendering still needs testing."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FOCUS_INTERACTION = 'Lc0/d;'  # androidx.compose.foundation.interaction.FocusInteraction$Focus


def method_body(path, signature):
    source = (ROOT / path).read_text()
    return source.split(signature, 1)[1].split('.end method', 1)[0]


def split_blocks(body):
    """Map each smali label to the instructions that follow it."""
    blocks, current = {}, '__entry__'
    for line in body.splitlines():
        line = line.strip()
        if line.startswith(':'):
            current = line[1:]
            blocks.setdefault(current, [])
        elif line and not line.startswith('.line'):
            blocks.setdefault(current, []).append(line)
    return blocks


class FocusCursorContractTests(unittest.TestCase):
    def setUp(self):
        self.ripple = method_body('smali/a1/a.smali', '.method public final draw(Lc2/c;)V')

    def test_ripple_focus_uses_real_focus_interaction_not_alpha(self):
        self.assertIn('iget-object v3, v2, La1/k;->e:Ljava/lang/Object;', self.ripple)
        self.assertIn(f'instance-of v3, v3, {FOCUS_INTERACTION}', self.ripple)
        self.assertNotIn('0x3d4ccccd', self.ripple)  # old 0.05f alpha heuristic

    def test_ripple_zero_size_branch_never_restores_without_save(self):
        blocks = split_blocks(self.ripple)
        unscaled = blocks['cond_foc_unscaled']
        self.assertIn('return-void', unscaled)
        self.assertFalse(any('La2/w;->p()V' in line for line in unscaled))

    def test_save_and_restore_are_balanced_in_both_indications(self):
        for path in ('smali/a1/a.smali', 'smali/y/x.smali'):
            with self.subTest(path=path):
                body = method_body(path, '.method public final draw(Lc2/c;)V')
                # 原版水波纹分支用 withTransform(save + restoreToCount),只校验焦点光标段
                focus = body.split(':cond_normal', 1)[0]
                self.assertEqual(focus.count('La2/w;->g()V'), focus.count('La2/w;->p()V'))

    def test_border_and_radius_are_density_scaled(self):
        for path in ('smali/a1/a.smali', 'smali/y/x.smali'):
            with self.subTest(path=path):
                body = method_body(path, '.method public final draw(Lc2/c;)V')
                self.assertNotIn('0x41200000    # 10.0f', body)
                self.assertNotIn('0x4140000041400000L', body)
                self.assertGreaterEqual(body.count('Ls2/h0;->L(F)F'), 2)

    def test_focus_border_uses_palette_white(self):
        for path in ('smali/a1/a.smali', 'smali/y/x.smali'):
            with self.subTest(path=path):
                body = method_body(path, '.method public final draw(Lc2/c;)V')
                self.assertIn('sget-wide v2, La2/y;->d:J', body)
                self.assertIsNone(re.search(r'const-wide(/16)? v2, -0x1', body))


class ProbeCleanupContractTests(unittest.TestCase):
    def test_debug_probes_removed(self):
        for path, needle in (('smali/n5/i2.smali', '"CardTrace"'),
                             ('smali/k/j.smali', '"KeyDispatch"'),
                             ('smali/k/j.smali', 'MOD-TRACE')):
            with self.subTest(path=path, needle=needle):
                self.assertNotIn(needle, (ROOT / path).read_text())

    def test_dead_collects_cache_removed(self):
        source = (ROOT / 'smali/com/github/mytv/dv/MyLog.smali').read_text()
        self.assertNotIn('cacheCollectsId', source)
        self.assertNotIn('getCachedCollectsId', source)
        self.assertNotIn('7449355443580852031', source)
        hits = [p for p in ROOT.joinpath('smali').rglob('*.smali')
                if 'CachedCollectsId' in p.read_text(errors='ignore')
                or 'cacheCollectsId' in p.read_text(errors='ignore')]
        self.assertEqual(hits, [])

    def test_preload_logs_do_not_include_urls(self):
        source = (ROOT / 'smali/com/github/mytv/dv/helper/VideoPreloadHelper$1.smali').read_text()
        for marker in ('Preload START: ', 'Preload SUCCESS: '):
            with self.subTest(marker=marker):
                self.assertNotIn(marker, source)
        self.assertNotIn('Ljava/lang/String;->substring(II)', source)

    def test_redundant_patch_removed(self):
        self.assertFalse((ROOT / 'docs/v2.0-focus-cursor.patch').exists())


if __name__ == '__main__':
    unittest.main()
