from __future__ import annotations

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import check_architecture  # noqa: E402
from test_check_architecture import main_sources  # noqa: E402


class ScreenExitRulesTest(unittest.TestCase):
    adr = "(docs/adr/0220-screens-leave-as-one-opaque-unit.md)"

    def test_reports_a_second_screen_host_and_another_navigation_library_adr_0350(self) -> None:
        host = "app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt"
        display = "import androidx.navigation3.ui.NavDisplay\nfun Host() {\n    NavDisplay(\n        backStack = entries,\n    ) { }\n}\n"
        files = {
            host: display,
            "app/src/main/java/com/theoriacodex/app/ui/SubPages.kt": display,
            "app/src/main/java/com/theoriacodex/app/ui/Old.kt": "import androidx.navigation.NavController\n",
            "app/src/main/java/com/theoriacodex/app/ui/Saved.kt": "fun Saved() { rememberNavBackStack(Home) }\n",
            "app/src/main/java/com/theoriacodex/app/ui/Stores.kt": "val stores = rememberViewModelStoreProvider()\n",
            "app/src/main/java/com/theoriacodex/app/ui/Fine.kt": "// rememberNavBackStack()\nimport androidx.navigation3.runtime.NavEntry\n",
        }
        breach = "uses Navigation 2 or a library-owned back stack or store; AppBackStack and TheoriaScreenHost own both"
        with main_sources(files):
            self.assertIn(check_architecture.one_host_draws_every_screen, check_architecture.RULES)
            failures = check_architecture.one_host_draws_every_screen()
            self.assertEqual(
                [f"app/src/main/java/com/theoriacodex/app/ui/SubPages.kt shows screens with NavDisplay; only TheoriaScreenHost does, "
                 f"which draws the opaque frame {self.adr}"]
                + [f"app/src/main/java/com/theoriacodex/app/ui/{name}.kt {breach} {check_architecture.BACK_STACK_ADR}"
                   for name in ("Old", "Saved", "Stores")],
                failures,
            )

    def test_reports_a_viewer_launch_that_skips_launch_viewer_adr_0220(self) -> None:
        owner = check_architecture.VIEWER_LAUNCH_OWNER
        files = {
            owner: (
                "internal suspend fun TheoriaShell.launchViewer(\n    session: ViewerSession,\n): Boolean {\n"
                "    viewerReturn.launching(session.posts.map { it.id }, target)\n"
                "    backStack.push(AppScreen.Viewer, reuseTop = singleTop)\n"
                "    return true\n"
                "}\n"
                "internal fun TheoriaShell.reopenViewer() {\n"
                "    backStack.push(AppScreen.Viewer)\n"
                "}\n"
            ),
            "app/src/main/java/com/theoriacodex/app/series/SeriesDestinations.kt": (
                "fun open() {\n"
                "    shell.backStack.push(\n"
                "        screen = AppScreen.Viewer,\n"
                "    )\n"
                "    if (backStack.current.screen == AppScreen.Viewer) backStack.push(AppScreen.ViewerSettings)\n"
                "    // backStack.push(AppScreen.Viewer)\n"
                "}\n"
            ),
            "app/src/main/java/com/theoriacodex/app/ui/Reopen.kt": "fun reopen() = push(/* card */AppScreen.Viewer)\nfun back() {\n    return/* card */push(AppScreen.Viewer)\n}\n",
            "app/src/test/java/com/theoriacodex/app/ui/ViewerReturnOriginLifetimeTest.kt": "navigation.push(AppScreen.Viewer)\n",
        }
        with main_sources(files):
            self.assertIn(check_architecture.viewers_launch_through_launch_viewer, check_architecture.RULES)
            self.assertEqual(
                [f"{relative}:{line} opens AppScreen.Viewer outside launchViewer, which hands the launch its card origin {self.adr}"
                 for relative, line in [
                     ("app/src/main/java/com/theoriacodex/app/series/SeriesDestinations.kt", 2),
                     ("app/src/main/java/com/theoriacodex/app/ui/Reopen.kt", 1),
                     ("app/src/main/java/com/theoriacodex/app/ui/Reopen.kt", 3),
                     (owner, 9),
                 ]],
                check_architecture.viewers_launch_through_launch_viewer(),
            )


if __name__ == "__main__":
    unittest.main()
