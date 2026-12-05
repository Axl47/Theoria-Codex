from __future__ import annotations

import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import check_architecture  # noqa: E402
from test_check_architecture import main_sources  # noqa: E402


class ScreenExitRulesTest(unittest.TestCase):
    adr = "(docs/adr/0220-screens-leave-as-one-opaque-unit.md)"

    def test_reports_a_full_screen_declared_without_opaque_screen_adr_0220(self) -> None:
        destinations = "app/src/main/java/com/theoriacodex/app/ui/TheoriaNavDestinations.kt"
        files = {
            destinations: (
                "fun NavGraphBuilder.theoriaDestinations() {\n"
                "    opaqueScreen(AppRoute.Home) { Home() }\n"
                "    composable(\n"
                "        route = AppRoute.CodexDetail,\n"
                "        arguments = codexArguments,\n"
                "    ) { CodexDetail() }\n"
                "    composable(AppRoute.Viewer) { Viewer() }\n"
                "    composable(AppRoute.Settings) { Settings() }\n"
                "    composable(\n"
                "        route = AppRoute.Series,\n"
                "    ) { Series() }\n"
                "    composable<CreatorRoute> { Creator() }\n"
                "    composable(\"viewer\") { Viewer() }\n"
                "    /* composable(AppRoute.Triage) { Triage() } */\n"
                "}\n"
            ),
            "app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt": (
                "fun NavGraphBuilder.opaqueScreen(\n    route: String,\n) {\n"
                '    val note = """\n'
                "        opaque\n"
                '    """.trimIndent()\n'
                "    composable(route, arguments) { }\n"
                "}\n"
                "fun NavGraphBuilder.sheet(route: String) { composable(route) { } }\n"
                "fun NavGraphBuilder.dialog(route: String) = composable(route) { }\n"
            ),
            "app/src/main/java/com/theoriacodex/app/series/SeriesGraph.kt": (
                "// composable(route) is declared by opaqueScreen\n"
                "fun NavGraphBuilder.series() { composable(route) { } }\n"
            ),
            "app/src/test/java/com/theoriacodex/app/ui/ScreenExitFramesTest.kt": "composable(AppRoute.Settings) { }\n",
        }
        with main_sources(files):
            self.assertIn(check_architecture.full_screens_are_opaque, check_architecture.RULES)
            self.assertEqual(
                [f"{relative}:{line} declares {route} with composable; declare full screens with opaqueScreen {self.adr}"
                 for relative, line, route in [
                     ("app/src/main/java/com/theoriacodex/app/series/SeriesGraph.kt", 2, "route"),
                     ("app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt", 9, "route"),
                     ("app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt", 10, "route"),
                     (destinations, 8, "AppRoute.Settings"),
                     (destinations, 9, "AppRoute.Series"),
                     (destinations, 12, "CreatorRoute"),
                     (destinations, 13, '""'),
                 ]],
                check_architecture.full_screens_are_opaque(),
            )

    def test_reports_a_viewer_launch_that_skips_launch_viewer_adr_0220(self) -> None:
        owner = check_architecture.VIEWER_LAUNCH_OWNER
        files = {
            owner: (
                "internal suspend fun TheoriaShell.launchViewer(\n    session: ViewerSession,\n): Boolean {\n"
                "    viewerReturn.launching(session.posts.map { it.id }, target)\n"
                "    navController.navigate(AppRoute.Viewer) { launchSingleTop = singleTop }\n"
                "    return true\n"
                "}\n"
                "internal fun TheoriaShell.reopenViewer() {\n"
                "    navController.navigate(AppRoute.Viewer)\n"
                "}\n"
            ),
            "app/src/main/java/com/theoriacodex/app/series/SeriesDestinations.kt": (
                "fun open() {\n"
                "    shell.navController.navigate(\n"
                "        route = AppRoute.Viewer,\n"
                "    )\n"
                "    if (navigation.currentRoute == AppRoute.Viewer) navController.navigate(AppRoute.ViewerSettings)\n"
                "    // navController.navigate(AppRoute.Viewer)\n"
                "}\n"
            ),
            "app/src/main/java/com/theoriacodex/app/ui/Reopen.kt": "fun reopen() = navigate(/* card */AppRoute.Viewer)\nfun back() {\n    return/* card */navigate(AppRoute.Viewer)\n}\n",
            "app/src/test/java/com/theoriacodex/app/ui/ViewerReturnOriginLifetimeTest.kt": "navigation.navigate(AppRoute.Viewer)\n",
        }
        with main_sources(files):
            self.assertIn(check_architecture.viewers_launch_through_launch_viewer, check_architecture.RULES)
            self.assertEqual(
                [f"{relative}:{line} navigates to AppRoute.Viewer outside launchViewer, which hands the launch its card origin {self.adr}"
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
