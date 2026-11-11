"""Static contract gates for UI/focus/routing/key/update fixes."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FOCUS_INTERACTION = 'Lc0/d;'  # androidx.compose.foundation.interaction.FocusInteraction$Focus


def method_body(path, signature):
    source = (ROOT / path).read_text()
    return source.split(signature, 1)[1].split('.end method', 1)[0]


class FocusCursorContractTests(unittest.TestCase):
    def test_global_indications_restored_without_focus_pollution(self):
        ripple_draw = method_body('smali/a1/a.smali', '.method public final draw(Lc2/c;)V')
        default_draw = method_body('smali/y/x.smali', '.method public final draw(Lc2/c;)V')

        for name, body in (('a1/a.smali', ripple_draw), ('y/x.smali', default_draw)):
            with self.subTest(indication=name):
                self.assertNotIn(FOCUS_INTERACTION, body)
                self.assertNotIn('0x3f8ccccd', body)
                self.assertNotIn('La2/s0;->r(', body)

        # Original ripple save/restore try-finally and hover 0.1f overlay preserved
        self.assertIn(':catchall_0', ripple_draw)
        self.assertIn('Lokhttp3/internal/connection/a;->N(Landroidx/recyclerview/widget/c;J)V', ripple_draw)
        self.assertIn('iget-boolean v1, p0, Ly/x;->g:Z', default_draw)
        self.assertIn('0x3dcccccd', default_draw)

    def test_profile_grid_card_has_scoped_focus_zindex_scale_and_palette_white_border(self):
        b1_source = (ROOT / 'smali/b1/e.smali').read_text()
        # Regression gate: R8 Function3 class must never also implement Lu6/l (Function1),
        # otherwise TypeIntrinsics.getFunctionArity returns 1 and throws ClassCastException!
        self.assertNotIn('.implements Lu6/l;', b1_source)
        self.assertIn('Lb1/e;->attachRowFocusZIndex(Lt1/p;Lf1/u;)Lt1/p;', b1_source)
        self.assertIn('Lb1/e;->attachCardFocus(Lt1/p;La2/y0;Lf1/u;)Lt1/p;', b1_source)

        card_focus = method_body(
            'smali/b1/e.smali',
            '.method private static attachCardFocus(Lt1/p;La2/y0;Lf1/u;)Lt1/p;',
        )
        measure_zindex = method_body(
            'smali/b1/e.smali',
            '.method private static measureZIndex(Lb1/e;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Lq2/u0;',
        )
        row_focus = method_body(
            'smali/b1/e.smali',
            '.method private static attachRowFocusZIndex(Lt1/p;Lf1/u;)Lt1/p;',
        )
        zindex_place = method_body(
            'smali/com/github/mytv/dv/helper/FocusZIndexCallback.smali',
            '.method public final invoke(Ljava/lang/Object;)Ljava/lang/Object;',
        )

        # Regression gate for Crash #2: both 1-arg Function1 (Lu6/l) callbacks (0x61 focus & 0x64 layout placement)
        # MUST instantiate FocusZIndexCallback, never Lb1/e (which implements Lu6/q, not Lu6/l).
        self.assertIn('new-instance v4, Lcom/github/mytv/dv/helper/FocusZIndexCallback;', measure_zindex)
        self.assertNotIn('new-instance v4, Lb1/e;', measure_zindex)
        self.assertIn('new-instance v2, Lcom/github/mytv/dv/helper/FocusZIndexCallback;', row_focus)
        self.assertNotIn('new-instance v2, Lb1/e;', row_focus)

        # Scoped zIndex(1.0f / 0.0f) via Placeable.e0(J, F, Function1)
        self.assertIn('invoke-static {p0, v3}, Lb1/e;->zIndex(Lt1/p;F)Lt1/p;', card_focus)
        self.assertIn('invoke-virtual {v0, v2, v3, v1, v4}, Lq2/h1;->e0(JFLu6/l;)V', zindex_place)
        # Scoped scale(1.10f) and FocusChanged modifier
        self.assertIn('0x3f8ccccd', card_focus)
        self.assertIn('invoke-static {p0, v4}, Lx1/f;->g(Lt1/p;F)Lt1/p;', card_focus)
        self.assertIn('invoke-static {p0, v3}, Ly1/d;->t(Lt1/p;Lu6/l;)Lt1/p;', card_focus)
        # Pure white dp rounded border using palette constant La2/y;->d:J (never raw -0x1)
        self.assertIn('sget-wide v4, La2/y;->d:J', card_focus)
        self.assertIn('invoke-static {p0, v3, v4, v5, p1}, Ly/l;->i(Lt1/p;FJLa2/y0;)Lt1/p;', card_focus)
        self.assertIsNone(re.search(r'const-wide(/16)?\s+v\d+,\s*-0x1\b', card_focus))

    def test_back_navigation_null_guard_and_decoupled_feed_source(self):
        h_source = (ROOT / 'smali/q5/h.smali').read_text()
        g_f_body = method_body('smali/q5/g.smali', '.method public final f(Lcom/github/mytv/dv/model/Aweme;)V')
        m_body = method_body('smali/n5/m.smali', '.method public final invoke()Ljava/lang/Object;')
        j_body = method_body('smali/n5/j.smali', '.method public final invoke()Ljava/lang/Object;')

        self.assertIn('.field public prevTabBeforeFeed:Lq5/l;', h_source)
        # g.f() records prevTabBeforeFeed even when current tab is PROFILE (Lq5/l;->h)
        self.assertIn('iput-object v1, v0, Lq5/h;->prevTabBeforeFeed:Lq5/l;', g_f_body)
        self.assertNotIn('sget-object v2, Lq5/l;->h:Lq5/l;', g_f_body)

        # Both back handlers null-guard h.d with fallback to PROFILE (Lq5/l;->h)
        for name, body in (('n5/m.smali', m_body), ('n5/j.smali', j_body)):
            with self.subTest(handler=name):
                self.assertNotIn('iget-object v0, v0, Lq5/h;->d:Lq5/l;\n    invoke-virtual {v1, v0}, Li7/g0;->h(', body)
                self.assertIn('sget-object v2, Lq5/l;->h:Lq5/l;', body)
                self.assertIn('invoke-virtual {v1, v2}, Li7/g0;->h(Ljava/lang/Object;)V', body)

        # FEED back consumes prevTabBeforeFeed
        self.assertIn('iget-object v3, v0, Lq5/h;->prevTabBeforeFeed:Lq5/l;', m_body)

    def test_other_user_profile_isolates_collections_and_drops_k_cef_touches(self):
        g_source = (ROOT / 'smali/q5/g.smali').read_text()
        for forbidden_field in ('Lq5/k;->C:', 'Lq5/k;->E:', 'Lq5/k;->F:'):
            with self.subTest(field=forbidden_field):
                self.assertNotIn(forbidden_field, g_source)

        t1_source = (ROOT / 'smali/a0/t1.smali').read_text()
        self.assertNotIn('Lq5/k;->f(Z)V', t1_source)

        b_source = (ROOT / 'smali/n5/b.smali').read_text()
        self.assertIn(':cond_keep_other_subtab', b_source)
        other_branch = b_source.split(':cond_keep_other_subtab', 1)[0].rsplit('if-eqz v1, :cond_7', 1)[1]
        self.assertIn('new-array v0, v0, [Ln5/i1;', other_branch)
        self.assertIn('sget-object v3, Ln5/i1;->g:Ln5/i1;', other_branch)
        self.assertIn('sget-object v3, Ln5/i1;->i:Ln5/i1;', other_branch)
        self.assertNotIn('aput-object v15, v0,', other_branch)

    def test_key_interception_scoped_to_explicit_menu_and_mainactivity_leak_cleared(self):
        dispatch = method_body('smali/k/j.smali', '.method public final dispatchKeyEvent(Landroid/view/KeyEvent;)Z')
        self.assertIn('Lq5/h;->menuFocused:Z', dispatch)
        self.assertIn('hasWindowFocus()Z', dispatch)
        self.assertIn('invoke-static {}, Lq5/l;->values()[Lq5/l;', dispatch)
        self.assertIn('array-length v3, v2', dispatch)
        self.assertNotIn('sget-object v2, Lq5/l;->j:[Lq5/l;', dispatch)

        main_destroy = method_body('smali/com/github/mytv/dv/MainActivity.smali', '.method public final onDestroy()V')
        self.assertIn('invoke-super {p0}, Lk/j;->onDestroy()V', main_destroy)
        self.assertIn('sput-object v0, Lcom/github/mytv/dv/MainActivity;->F:Lq5/g;', main_destroy)

    def test_update_check_returns_kotlin_unit_and_cleans_dead_code(self):
        k0_body = method_body(
            'smali/o5/k0.smali',
            '.method public static a(Landroid/content/Context;ZLl6/i;)Ljava/lang/Object;',
        )
        i0_body = method_body(
            'smali/o5/i0.smali',
            '.method public final invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;',
        )
        for name, body in (('o5/k0.smali', k0_body), ('o5/i0.smali', i0_body)):
            with self.subTest(file=name):
                self.assertIn('sget-object v0, Lf6/x;->a:Lf6/x;', body)
                self.assertIsNone(re.search(r'const/4 v0, 0x0\s+return-object v0', body))
        self.assertLess(len((ROOT / 'smali/o5/i0.smali').read_text().splitlines()), 120)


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
