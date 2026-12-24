from __future__ import annotations

import contextlib
import json
import pathlib
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

import check_architecture  # noqa: E402


class BareComposeWaitTest(unittest.TestCase):
    def test_flags_every_spelling_of_a_bare_wait_adr_0210(self) -> None:
        spellings = [
            "compose.waitUntil(10_000) { ready }",
            "        waitUntil { ready }",
            "with(compose) { waitUntil { ready } }",
            "val done = waitUntil(timeoutMillis = 1_000) { ready }",
            "runComposeUiTest { waitUntil { ready } }",
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            tests = root / "feature/src/test/kotlin"
            tests.mkdir(parents=True)
            (tests / "BareTest.kt").write_text("\n".join(spellings) + "\n", encoding="utf-8")
            (tests / "SettledTest.kt").write_text("compose.waitUntilSettled { ready }\n", encoding="utf-8")
            self.assertIn(check_architecture.host_tests_wait_settled, check_architecture.RULES)
            with mock.patch.object(check_architecture, "ROOT", root):
                self.assertEqual(
                    [f"feature/src/test/kotlin/BareTest.kt:{number} uses a bare waitUntil; use waitUntilSettled (docs/adr/0210-host-test-compose-waits.md)"
                     for number in range(1, len(spellings) + 1)],
                    check_architecture.host_tests_wait_settled(),
                )

    def test_flags_bare_waits_in_debug_and_fixture_test_sources_adr_0210(self) -> None:
        with main_sources({
            "app/src/testDebug/java/com/theoriacodex/app/DebugScreenTest.kt": "compose.waitUntil { ready }\n",
            "feed-kit/src/testFixtures/kotlin/com/theoriacodex/app/FeedFixture.kt": "compose.waitUntil { ready }\n",
            "media-kit/src/testFixtures/kotlin/com/theoriacodex/app/Parked.kt": "compose.waitUntilWithoutIdling(5_000) { parked }\n",
            "core-data-android/src/sharedTest/kotlin/com/theoriacodex/data/SharedScreenTest.kt": "compose.waitUntil { ready }\n",
            check_architecture.WAIT_HELPERS: "fun ComposeTestRule.waitUntilSettled() {\n    waitUntil(timeoutMillis = 1) { true }\n}\n",
            "app/src/androidTest/java/com/theoriacodex/app/DeviceTest.kt": "compose.waitUntil { ready }\n",
        }):
            self.assertEqual(
                [
                    "app/src/testDebug/java/com/theoriacodex/app/DebugScreenTest.kt:1",
                    "feed-kit/src/testFixtures/kotlin/com/theoriacodex/app/FeedFixture.kt:1",
                    "media-kit/src/testFixtures/kotlin/com/theoriacodex/app/Parked.kt:1",
                    "core-data-android/src/sharedTest/kotlin/com/theoriacodex/data/SharedScreenTest.kt:1",
                ],
                [failure.split(" ", 1)[0] for failure in check_architecture.host_tests_wait_settled()],
            )
            self.assertIn(
                "SharedScreenTest.kt:1 uses a bare waitUntil; move the wait into the host or device test",
                check_architecture.host_tests_wait_settled()[-1],
            )

    def test_a_bare_wait_in_a_device_test_is_reported_adr_0286(self) -> None:
        device_tests = "app/src/androidTest/java/com/theoriacodex/app"
        self.assertIn(check_architecture.device_tests_name_their_waits, check_architecture.RULES)
        with main_sources({
            f"{device_tests}/DeviceTest.kt": "compose.waitFor(\"it is ready\") { ready }\ncompose.waitUntil(5_000) { ready }\n",
            "media-kit/src/androidTest/kotlin/com/theoriacodex/app/PlayerTest.kt": "composeRule.waitUntil { ready }\n",
            check_architecture.DEVICE_WAITS: "waitUntil(conditionDescription = what) { condition() }\n",
            "app/src/test/java/com/theoriacodex/app/HostTest.kt": "compose.waitUntil { ready }\n",
        }):
            self.assertEqual(
                [f"{place} uses a bare waitUntil; name the wait with waitFor or waitForValue (docs/adr/0286-emulator-lane-reports-what-it-ran.md)"
                 for place in [
                     f"{device_tests}/DeviceTest.kt:2",
                     "media-kit/src/androidTest/kotlin/com/theoriacodex/app/PlayerTest.kt:1",
                 ]],
                check_architecture.device_tests_name_their_waits(),
            )

    def test_allows_the_settled_helpers_and_declarations(self) -> None:
        for line in [
            "compose.waitUntilSettled { ready }",
            "compose.waitUntilWithoutIdling(5_000) { parked }",
            "compose.waitUntilAtLeastOneExists(hasText(\"A\"))",
            "private fun waitUntil(condition: () -> Boolean) = Unit",
        ]:
            self.assertFalse(check_architecture.is_bare_compose_wait(line), line)


class DeliveryPlanTest(unittest.TestCase):
    def test_reports_a_delivery_plan_that_decides_from_a_source_adr_0074_adr_0105(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            post_media = root / "media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt"
            post_media.parent.mkdir(parents=True)
            post_media.write_text(
                "fun previewMediaDeliveryPlan() = Unit\n"
                "private fun mediaDeliveryPlan(post: Post) = post.source == SourceKey.Pixiv || hasLighterRenditions()\n"
                "private fun ImageRef.hasLighterRenditions() = true\n",
                encoding="utf-8",
            )
            self.assertIn(check_architecture.delivery_plans_ignore_source_names, check_architecture.RULES)
            with mock.patch.object(check_architecture, "ROOT", root):
                self.assertEqual(
                    [
                        "PostMedia.kt's delivery plans must decide from the media, not from SourceKey",
                        "PostMedia.kt's delivery plans must not decide from a source id or kind",
                    ],
                    check_architecture.delivery_plans_ignore_source_names(),
                )


    def test_reports_a_preview_candidate_that_decides_from_a_source_id_adr_0074(self) -> None:
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": (
            "fun postPreviewImageCandidate(post: Post): Candidate? {\n"
            "    if (post.id.source.id == \"danbooru\") return null\n"
            "}\n"
            "fun postPlaybackMediaCandidate() = Unit\n"
            "fun previewMediaDeliveryPlan() = Unit\n"
            "private fun mediaDeliveryPlan() = hasLighterRenditions()\n"
            "private fun ImageRef.hasLighterRenditions() = true\n"
        )}):
            self.assertEqual(
                ["PostMedia.kt's delivery plans must not decide from a source id or kind"],
                check_architecture.delivery_plans_ignore_source_names(),
            )

    def test_allows_only_the_named_pixiv_medium_first_exception_adr_0074(self) -> None:
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": (
            "fun postPreviewImageCandidate(post: Post): Candidate? {\n"
            "    if (post.id.source == SourceKey.PIXIV && full != null) {\n"
            "    }\n"
            "}\n"
            "fun postPlaybackMediaCandidate() = Unit\n"
            "fun previewMediaDeliveryPlan() = Unit\n"
            "private fun mediaDeliveryPlan() = hasLighterRenditions()\n"
            "private fun ImageRef.hasLighterRenditions() = true\n"
        )}):
            self.assertEqual([], check_architecture.delivery_plans_ignore_source_names())


    def test_reports_a_source_decision_anywhere_in_post_media_adr_0074(self) -> None:
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": (
            "private fun mediaDeliveryPlan() = hasLighterRenditions()\n"
            "private fun ImageRef.hasLighterRenditions() = true\n"
            "private fun Post.retryRefs() = if (id.source == SourceKey.DANBOORU) media else emptyList()\n"
        )}):
            self.assertEqual(
                [
                    "PostMedia.kt's delivery plans must decide from the media, not from SourceKey",
                    "PostMedia.kt's delivery plans must not decide from a source id or kind",
                ],
                check_architecture.delivery_plans_ignore_source_names(),
            )

    def test_allows_only_the_named_gelbooru_url_rewrite_adr_0048(self) -> None:
        rewrite = (
            "private fun mediaDeliveryPlan() = hasLighterRenditions()\n"
            "fun normalizeMediaUrl(source: SourceKey, location: String?): String? =\n"
            "    if (source == SourceKey.GELBOORU) normalizeGelbooruMediaUrl(location) else location\n"
            "private fun normalizedMediaRef(post: Post, ref: ImageRef): ImageRef {\n"
            "    if (post.id.source != SourceKey.GELBOORU) return ref\n"
            "}\n"
        )
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": rewrite}):
            self.assertEqual([], check_architecture.delivery_plans_ignore_source_names())
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": rewrite + "fun cardRef(post: Post, ref: ImageRef) {\n    if (post.id.source != SourceKey.GELBOORU) return ref\n}\n"}):
            self.assertIn(
                "PostMedia.kt's delivery plans must decide from the media, not from SourceKey",
                check_architecture.delivery_plans_ignore_source_names(),
            )

    def test_requires_the_lighter_rendition_call_inside_media_delivery_plan_adr_0074(self) -> None:
        with main_sources({"media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt": (
            "private fun mediaDeliveryPlanCandidates() = hasLighterRenditions()\n"
            "private fun mediaDeliveryPlan(ref: ImageRef) = Plan(ref)\n"
            "private fun upgrade(ref: ImageRef): Plan {\n    return ref.hasLighterRenditions()\n}\n"
            "private fun ImageRef.hasLighterRenditions() = true\n"
        )}):
            self.assertEqual(
                ["PostMedia.kt's mediaDeliveryPlan must upgrade quality from hasLighterRenditions()"],
                check_architecture.delivery_plans_ignore_source_names(),
            )


class CleartextTest(unittest.TestCase):
    def test_reports_cleartext_beyond_loopback_in_any_source_set_adr_0048(self) -> None:
        android = 'xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools"'
        applied = f'<manifest {android}><application android:networkSecurityConfig="@xml/network_security_config" /></manifest>'
        safe = (
            '<network-security-config><base-config cleartextTrafficPermitted="false" />'
            '<domain-config cleartextTrafficPermitted="true"><domain>localhost</domain></domain-config></network-security-config>'
        )
        files = {
            "app/src/main/AndroidManifest.xml": applied,
            "app/src/main/res/xml/network_security_config.xml": safe,
            "app/src/debug/AndroidManifest.xml": f'<manifest {android}><application android:networkSecurityConfig="@xml/debug_network" /></manifest>',
            "app/src/release/AndroidManifest.xml": f'<manifest {android}><application tools:remove="android:networkSecurityConfig" /></manifest>',
            "app/src/benchmarkRelease/AndroidManifest.xml": f'<manifest {android}><application tools:node="replace" android:usesCleartextTraffic="true" /></manifest>',
            "app/src/release/res/xml-v28/network_security_config.xml": (
                '<network-security-config><base-config cleartextTrafficPermitted="true" />'
                '<domain-config cleartextTrafficPermitted="true"><domain>localhost</domain><domain>cdn.example</domain>'
                "<domain-config><domain>media.example</domain></domain-config></domain-config></network-security-config>"
            ),
            "media-kit/src/main/AndroidManifest.xml": f'<manifest {android}><application tools:node="remove" android:usesCleartextTraffic="True" /></manifest>',
            "media-kit/src/main/res/xml/network_security_config.xml": (
                '<network-security-config><base-config cleartextTrafficPermitted="False" />'
                '<domain-config cleartextTrafficPermitted="false"><domain>quiet.example</domain>'
                '<domain-config cleartextTrafficPermitted="true"><domain>nested.example</domain></domain-config>'
                '<domain-config cleartextTrafficPermitted="yes"><domain>unparsed.example</domain></domain-config></domain-config>'
                '<domain-config cleartextTrafficPermitted="true"><domain>LocalHost</domain><domain>::1</domain>'
                "<domain>127.0.0.2</domain><domain>[::1]</domain></domain-config></network-security-config>"
            ),
            "media-kit/src/androidTest/AndroidManifest.xml": f'<manifest {android}><application android:usesCleartextTraffic="true" /></manifest>',
            "app/src/test/AndroidManifest.xml": f'<manifest {android}><application android:usesCleartextTraffic="true" /></manifest>',
            "app/src/test/res/xml/network_security_config.xml": '<network-security-config><domain-config cleartextTrafficPermitted="true"><domain>fixture.example</domain></domain-config></network-security-config>',
            "app/src/androidTestDebug/res/xml/network_security_config.xml": '<network-security-config><base-config cleartextTrafficPermitted="true" /></network-security-config>',
        }
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            for relative, text in files.items():
                (root / relative).parent.mkdir(parents=True, exist_ok=True)
                (root / relative).write_text(text, encoding="utf-8")
            self.assertIn(check_architecture.provider_media_never_loads_in_cleartext, check_architecture.RULES)
            adr = "(docs/adr/0048-provider-media-urls.md)"
            with mock.patch.object(check_architecture, "ROOT", root):
                self.assertEqual(
                    [
                        f"app/src/benchmarkRelease/AndroidManifest.xml must not set usesCleartextTraffic {adr}",
                        f"app/src/benchmarkRelease/AndroidManifest.xml must not drop the application's network security config {adr}",
                        f"app/src/debug/AndroidManifest.xml must apply @xml/network_security_config {adr}",
                        f"app/src/release/AndroidManifest.xml must not drop the application's network security config {adr}",
                        f"media-kit/src/main/AndroidManifest.xml must not set usesCleartextTraffic {adr}",
                        f"media-kit/src/main/AndroidManifest.xml must not drop the application's network security config {adr}",
                        f"app/src/release/res/xml-v28/network_security_config.xml must refuse cleartext in its base-config {adr}",
                        f"app/src/release/res/xml-v28/network_security_config.xml allows cleartext to cdn.example; only loopback may {adr}",
                        f"app/src/release/res/xml-v28/network_security_config.xml allows cleartext to media.example; only loopback may {adr}",
                        f'media-kit/src/main/res/xml/network_security_config.xml sets cleartextTrafficPermitted="False"; write true or false {adr}',
                        f'media-kit/src/main/res/xml/network_security_config.xml sets cleartextTrafficPermitted="yes"; write true or false {adr}',
                        f"media-kit/src/main/res/xml/network_security_config.xml must refuse cleartext in its base-config {adr}",
                        f"media-kit/src/main/res/xml/network_security_config.xml allows cleartext to nested.example; only loopback may {adr}",
                        f"media-kit/src/main/res/xml/network_security_config.xml allows cleartext to unparsed.example; only loopback may {adr}",
                    ],
                    check_architecture.provider_media_never_loads_in_cleartext(),
                )
                (root / "app/src/main/AndroidManifest.xml").write_text(f"<manifest {android}><application /></manifest>", encoding="utf-8")
                self.assertIn(
                    f"app/src/main/AndroidManifest.xml must apply @xml/network_security_config {adr}",
                    check_architecture.provider_media_never_loads_in_cleartext(),
                )


@contextlib.contextmanager
def main_sources(files: dict[str, str]):
    with tempfile.TemporaryDirectory() as directory:
        root = pathlib.Path(directory)
        for relative, text in files.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        with mock.patch.object(check_architecture, "ROOT", root):
            yield


def rewrite(relative: str, text: str) -> None:
    """Replaces a file inside main_sources; shipped sources are read once per root, so the cache is dropped too."""
    (check_architecture.ROOT / relative).write_text(text, encoding="utf-8")
    check_architecture.shipped_sources_under.cache_clear()


class DiagnosticsRulesTest(unittest.TestCase):
    def test_reports_a_manifest_that_asks_to_read_other_apps_logs_adr_0103(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            manifests = {
                "app/src/debug": '<uses-permission android:name="android.permission.INTERNET" />\n'
                                 '<uses-permission\n    android:name="android.permission.READ_LOGS" />',
                "app/src/release": '<uses-permission-sdk-23 android:name="android.permission.READ_LOGS"/>',
                "media-kit/src/main": '<uses-permission android:name="android.permission.READ_LOGS" tools:node="remove" />',
                "feature-viewer/src/main": '<uses-permission android:name="android.permission.INTERNET" />',
                "feature-search/src/main": '<!-- <uses-permission android:name="android.permission.READ_LOGS" /> -->',
                "feature-settings/src/main": '<uses-permission android:name="android.permission.READ_LOGS" tools:node = "remove" />',
            }
            for source_set, text in manifests.items():
                manifest = root / source_set / "AndroidManifest.xml"
                manifest.parent.mkdir(parents=True)
                manifest.write_text(text + "\n", encoding="utf-8")
            self.assertIn(check_architecture.no_manifest_reads_other_apps_logs, check_architecture.RULES)
            with mock.patch.object(check_architecture, "ROOT", root):
                self.assertEqual(
                    [f"app/src/{source_set}/AndroidManifest.xml requests READ_LOGS; the diagnostic report reads only the app's own log "
                     "(docs/adr/0103-diagnostics-log-and-usage.md)" for source_set in ("debug", "release")],
                    check_architecture.no_manifest_reads_other_apps_logs(),
                )

class HttpClientRuleTest(unittest.TestCase):
    def test_reports_a_client_built_outside_the_shared_one_adr_0102(self) -> None:
        files = {
            "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Thumbnails.kt": "val client = OkHttpClient()\n",
            "app/src/personalRelease/java/com/theoriacodex/app/Probe.java": "OkHttpClient client = new OkHttpClient.Builder().build();\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/network/AppHttpClients.kt": "val shared = OkHttpClient.Builder().build()\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraClient.kt": "val download: OkHttpClient = OkHttpClient()\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/Covers.kt": "val covers = shared.newBuilder().build()\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoCache.kt": "val cache = OkHttpClient()\n",
            "feature-settings/src/main/kotlin/com/theoriacodex/app/settings/About.kt":
                'val label = "OkHttpClient()"\n// OkHttpClient.Builder() is not used here\n',
            "media-kit/src/test/kotlin/com/theoriacodex/app/network/ClientTest.kt": "val client = OkHttpClient()\n",
            "media-kit/src/sharedTest/kotlin/com/theoriacodex/app/viewer/Fixture.kt": "val client = OkHttpClient()\n",
        }
        with main_sources(files):
            self.assertIn(check_architecture.http_clients_derive_from_the_shared_client, check_architecture.RULES)
            self.assertEqual(
                [f"{path} builds its own OkHttpClient; derive it from AppHttpClients' shared client with newBuilder() "
                 "(docs/adr/0102-app-http-clients.md)"
                 for path in [
                     "app/src/personalRelease/java/com/theoriacodex/app/Probe.java",
                     "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Thumbnails.kt",
                     "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoCache.kt",
                 ]],
                check_architecture.http_clients_derive_from_the_shared_client(),
            )


    def test_an_owner_builds_exactly_its_counted_clients_adr_0102(self) -> None:
        owners = list(check_architecture.OKHTTP_CLIENT_OWNERS)
        with main_sources({
            owners[0]: "val a = OkHttpClient()\nval b = OkHttpClient.Builder().build()\n",
            owners[1]: "val shared = parent.newBuilder().build()\n",
            owners[2]: "val shared = OkHttpClient.Builder().build()\n",
        }):
            self.assertEqual(
                [
                    f"{owners[0]} builds its own OkHttpClient; derive it from AppHttpClients' shared client with newBuilder() "
                    "(docs/adr/0102-app-http-clients.md) (2 found where its owner entry says 1)",
                    f"{owners[1]} builds its own OkHttpClient; derive it from AppHttpClients' shared client with newBuilder() "
                    "(docs/adr/0102-app-http-clients.md) (0 found where its owner entry says 1)",
                ],
                check_architecture.http_clients_derive_from_the_shared_client(),
            )


class DownloadManagerRuleTest(unittest.TestCase):
    def test_reports_animation_export_through_download_manager_adr_0110(self) -> None:
        files = {
            "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/UgoiraMp4Export.kt":
                "val queue = context.getSystemService(DownloadManager::class.java)\n",
            "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Export.kt":
                "val queue = context.getSystemService(Context.DOWNLOAD_SERVICE)\n",
            "app/src/personalRelease/java/com/theoriacodex/app/Export.java":
                "DownloadManager queue = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloadService.kt":
                "import android.app.DownloadManager\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloadManagerHints.kt": "val hint = 1\n",
            "app/src/main/java/com/theoriacodex/app/update/Updater.kt": "val apk = ApkDownloadManager(context)\n",
            "app/src/androidTest/java/com/theoriacodex/app/DownloadsDeviceTest.kt": "val queue: DownloadManager? = null\n",
            "media-kit/src/test/kotlin/com/theoriacodex/app/media/QueueTest.kt": "val queue: DownloadManager? = null\n",
            "media-kit/src/sharedTest/kotlin/com/theoriacodex/app/viewer/Fixture.kt": "val queue: DownloadManager? = null\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloadAnimationExport.kt":
                "val queue = context.getSystemService(DownloadManager::class.java)\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/downloads/PostDownloads.kt":
                "val queue = context.getSystemService(DownloadManager::class.java)\n",
            "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Quotes.kt":
                'val quotes = text.count { it == \'"\' } + DOWNLOAD_SERVICE.length + "".length\n',
            "feature-settings/src/main/kotlin/com/theoriacodex/app/settings/About.kt":
                'val label = "Android DownloadManager"\n// DownloadManager is not used here\n',
        }
        with main_sources(files):
            self.assertIn(check_architecture.only_post_downloads_use_download_manager, check_architecture.RULES)
            self.assertEqual(
                [f"{path} uses Android's DownloadManager; only post downloads queue there, and animation export uses the "
                 "app's own transport (docs/adr/0110-offline-media-jobs.md)"
                 for path in [
                     "app/src/personalRelease/java/com/theoriacodex/app/Export.java",
                     "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Export.kt",
                     "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/Quotes.kt",
                     "media-kit/src/main/kotlin/com/theoriacodex/app/media/PostDownloadAnimationExport.kt",
                     "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/UgoiraMp4Export.kt",
                 ]],
                check_architecture.only_post_downloads_use_download_manager(),
            )


class VisionCommitRuleTest(unittest.TestCase):
    def test_reports_vision_results_written_outside_the_tagger_adr_0097(self) -> None:
        self.assertIn(check_architecture.vision_results_are_written_under_commits, check_architecture.RULES)
        opt_in = "@OptIn(VisionCommit::class)\nfun writeAround() = Unit\n"
        with main_sources({
            check_architecture.VISION_WRITERS[0]: (
                "@OptIn(ExperimentalCoroutinesApi::class)\nclass PictureTagger {\n    @OptIn(VisionCommit::class)\n    suspend fun forget() = Unit\n}\n"
            ),
            check_architecture.VISION_WRITERS[1]: "class DescriptionIndex {\n    @OptIn(VisionCommit::class)\n    suspend fun forget() = Unit\n}\n",
            check_architecture.VISION_PROPAGATORS[0]: "annotation class VisionCommit\n@VisionCommit suspend fun clearVision()\n",
            check_architecture.VISION_PROPAGATORS[1]: "@VisionCommit override suspend fun clearVision() = Unit\n",
            "app/src/main/java/com/theoriacodex/app/vision/AppPictures.kt": opt_in,
            "app/src/debug/java/com/theoriacodex/app/DebugTools.kt": opt_in,
            "app/src/main/java/com/theoriacodex/app/Writer.java": "@kotlin.OptIn(markerClass = VisionCommit.class) class Writer {}\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/media/Backfill.kt": "@file:OptIn(com.theoriacodex.data.repository.VisionCommit::class)\n",
            "vision-kit/src/main/kotlin/com/theoriacodex/app/vision/Sibling.kt": opt_in,
            "core-data/src/main/kotlin/com/theoriacodex/data/repository/Other.kt": "@VisionCommit fun passOn() = Unit\n",
            "vision-kit/build.gradle.kts": "kotlin { compilerOptions { optIn.add(\"com.theoriacodex.data.repository.VisionCommit\") } }\n",
            "media-kit/build.gradle": "kotlinOptions { freeCompilerArgs += '-opt-in=com.theoriacodex.data.repository.VisionCommit' }\n",
            "app/src/main/java/com/theoriacodex/app/Message.kt": "val why = \"VisionCommit is held by the tagger\"\n",
            "app/src/test/java/com/theoriacodex/app/FakeTest.kt": opt_in,
            "app/src/androidTest/java/com/theoriacodex/app/DeviceTest.kt": opt_in,
            "core-data-android/src/sharedTest/kotlin/Scenario.kt": opt_in,
            "vision-kit/build/generated/Stale.gradle.kts": "VisionCommit\n",
        }):
            failures = check_architecture.vision_results_are_written_under_commits()
            self.assertEqual(
                [
                    "app/src/debug/java/com/theoriacodex/app/DebugTools.kt",
                    "app/src/main/java/com/theoriacodex/app/Writer.java",
                    "app/src/main/java/com/theoriacodex/app/vision/AppPictures.kt",
                    "core-data/src/main/kotlin/com/theoriacodex/data/repository/Other.kt",
                    "media-kit/src/main/kotlin/com/theoriacodex/app/media/Backfill.kt",
                    "vision-kit/src/main/kotlin/com/theoriacodex/app/vision/Sibling.kt",
                    "media-kit/build.gradle",
                    "vision-kit/build.gradle.kts",
                ],
                [failure.split(" ", 1)[0] for failure in failures],
            )
            rewrite(check_architecture.VISION_PROPAGATORS[1], "@OptIn(VisionCommit::class)\nclass RoomVisualSignatureRepository\n")
            self.assertIn(
                check_architecture.VISION_PROPAGATORS[1],
                [failure.split(" ", 1)[0] for failure in check_architecture.vision_results_are_written_under_commits()],
            )
            for wide in (
                "@OptIn(ExperimentalCoroutinesApi::class, VisionCommit::class)\nclass PictureTagger\n",
                "@OptIn(VisionCommit::class)\n@Suppress(\"x\")\ninternal class PictureTagger\n",
                "@file:OptIn(com.theoriacodex.data.repository.VisionCommit::class)\npackage x\n",
            ):
                rewrite(check_architecture.VISION_WRITERS[0], wide)
                self.assertIn(
                    check_architecture.VISION_WRITERS[0],
                    [failure.split(" ", 1)[0] for failure in check_architecture.vision_results_are_written_under_commits()],
                    wide,
                )


def flagged(failures: list[str]) -> list[str]:
    return [failure.split(" ", 1)[0] for failure in failures]


class ShippedSourcesTest(unittest.TestCase):
    def test_every_test_source_set_is_left_out_of_shipped_code(self) -> None:
        files = {
            f"app/src/{source_set}/java/Probe.kt": "val a = 1\n"
            for source_set in ("main", "debug", "fixtures", "benchmarkRelease", "test", "testDebug", "androidTest",
                               "androidTestDebug", "sharedTest", "testFixtures")
        }
        files["app/src/sharedTest/AndroidManifest.xml"] = '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:usesCleartextTraffic="true" /></manifest>'
        with main_sources(files):
            self.assertEqual(
                ["app/src/benchmarkRelease/java/Probe.kt", "app/src/debug/java/Probe.kt", "app/src/fixtures/java/Probe.kt",
                 "app/src/main/java/Probe.kt"],
                [relative for relative, _ in check_architecture.shipped_sources()],
            )
            self.assertEqual([], check_architecture.shipped_files("*/src/*/AndroidManifest.xml"))


class CoverageBoundariesTest(unittest.TestCase):
    def test_reads_the_included_modules_as_json(self) -> None:
        gates = {
            "settings.gradle.kts": 'include(":app-logic")\n',
            "build.gradle.kts": 'kover(project(":app-logic"))\n',
            "scripts/check.sh": ":app-logic:detektMain --boundaries config/quality/coverage-boundaries.json\n",
            ".github/workflows/verify.yml": "*/build/reports/detekt/\n",
        }
        message = "config/quality/coverage-boundaries.json must include app-logic"
        with main_sources({**gates, "config/quality/coverage-boundaries.json": '{"includeModules":["core-data","app-logic"]}'}):
            self.assertEqual([], check_architecture.quality_gates_cover_app_logic())
        with main_sources({**gates, "config/quality/coverage-boundaries.json": '{"includeModules": ["core-data"], "includePaths": ["app-logic"]}'}):
            self.assertEqual([message], check_architecture.quality_gates_cover_app_logic())


class LocalActionsRuleTest(unittest.TestCase):
    def test_reports_a_request_body_or_post_outside_the_named_senders_adr_0019(self) -> None:
        self.assertIn(check_architecture.likes_and_follows_send_nothing, check_architecture.RULES)
        transport = "core-sources/src/main/kotlin/com/theoriacodex/sources/http/DefaultSourceHttpClient.kt"
        pixiv = "core-sources/src/main/kotlin/com/theoriacodex/sources/pixiv/PixivAuthApi.kt"
        with main_sources({
            transport: "builder.method(method, body?.toRequestBody()).build()\n",
            pixiv: "httpClient.postForm(url, form)\n",
            "core-data-android/src/main/kotlin/com/theoriacodex/data/LikeSync.kt": "val body = json.toRequestBody(JSON)\n",
            "feature-discover/src/main/kotlin/com/theoriacodex/app/creator/FollowSync.kt": "httpClient.postJson(url = followUrl, body = \"{}\")\n",
            "app/src/debug/java/com/theoriacodex/app/Probe.java": "Request r = new Request.Builder().post(new FormBody.Builder().build()).build();\n",
            "feature-library/src/main/kotlin/com/theoriacodex/app/codex/Upload.kt": "val upload = MultipartBody.Builder().build()\n",
            "feature-settings/src/main/kotlin/com/theoriacodex/app/settings/About.kt": 'val label = "toRequestBody .postForm("\n',
            "core-sources/src/test/kotlin/com/theoriacodex/sources/FakeClient.kt": "delegate.postForm(url, form)\nval b = \"\".toRequestBody()\n",
        }):
            self.assertEqual(
                [
                    "app/src/debug/java/com/theoriacodex/app/Probe.java",
                    "core-data-android/src/main/kotlin/com/theoriacodex/data/LikeSync.kt",
                    "feature-library/src/main/kotlin/com/theoriacodex/app/codex/Upload.kt",
                    "feature-discover/src/main/kotlin/com/theoriacodex/app/creator/FollowSync.kt",
                ],
                flagged(check_architecture.likes_and_follows_send_nothing()),
            )


class KeepScreenOnRuleTest(unittest.TestCase):
    def test_reports_keep_screen_on_outside_the_viewer_adr_0211(self) -> None:
        self.assertIn(check_architecture.viewer_owns_keep_screen_on, check_architecture.RULES)
        with main_sources({
            "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt": "Modifier.keepScreenOn()\n",
            "app/src/debug/java/com/theoriacodex/app/fixtures/JourneyTestActivity.kt": "window.addFlags(FLAG_KEEP_SCREEN_ON)\n",
            "feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedCard.kt": "Box(Modifier.keepScreenOn())\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PlayerViews.kt": "playerView.keepScreenOn = true\n",
            "app/src/main/java/com/theoriacodex/app/Shell.java": "view.setKeepScreenOn(true);\n",
            "media-kit/src/main/res/layout/player_view_texture.xml": '<PlayerView android:keepScreenOn="true" />\n',
            "media-kit/src/main/res/layout/player_view_surface.xml": "<!-- android:keepScreenOn stays off --><PlayerView />\n",
            "app/src/main/res/values/themes.xml": '<style name="Shell"><item name="android:keepScreenOn">true</item></style>\n',
            "app/src/main/res/values/strings.xml": '<string name="keepScreenOn_hint">Screen</string>\n',
            "media-kit/src/main/res/layout/player_preview.xml": '<PlayerView tools:keepScreenOn="true" />\n',
            "feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerKeepScreenOnTest.kt": "assertTrue(view.keepScreenOn)\n",
        }):
            self.assertEqual(
                [
                    "app/src/main/java/com/theoriacodex/app/Shell.java",
                    "feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/FeedCard.kt",
                    "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PlayerViews.kt",
                    "app/src/main/res/values/themes.xml",
                    "media-kit/src/main/res/layout/player_view_texture.xml",
                ],
                flagged(check_architecture.viewer_owns_keep_screen_on()),
            )


class WebViewRuleTest(unittest.TestCase):
    def test_reports_a_webview_that_is_not_locked_down_adr_0093(self) -> None:
        self.assertIn(check_architecture.webviews_stay_locked_down, check_architecture.RULES)
        browser, challenge = check_architecture.WEBVIEW_OWNERS
        locked = "WebView(context).apply {\n    settings.allowContentAccess = false\n    settings.allowFileAccess = false\n}\n"
        with main_sources({
            browser: "private fun createBrowserWebView(): WebView = " + locked,
            challenge: "WebView(context).apply {\n    settings.allowFileAccess = false\n}\n",
            "feature-settings/src/main/kotlin/com/theoriacodex/app/settings/Help.kt": "val help = android.webkit.WebView(context)\n",
            "media-kit/src/main/kotlin/com/theoriacodex/app/network/Bridge.kt": "view.addJavascriptInterface(bridge, \"app\")\n",
            "ui-kit/src/main/kotlin/com/theoriacodex/app/ui/Files.kt": "settings.allowFileAccessFromFileURLs = false\nsettings.setAllowUniversalAccessFromFileURLs(true)\n",
            "ui-kit/src/main/kotlin/com/theoriacodex/app/ui/Content.kt": "settings.allowFileAccess = false\nsettings.allowContentAccess = true\n",
            "app/src/release/java/com/theoriacodex/app/Debugging.kt": "WebView.setWebContentsDebuggingEnabled(true)\n",
            "app/src/debug/java/com/theoriacodex/app/Debugging.kt": "WebView.setWebContentsDebuggingEnabled(true)\n",
            "app/src/main/java/com/theoriacodex/app/NoDebugging.kt": "WebView.setWebContentsDebuggingEnabled( false )\nWebView.setWebContentsDebuggingEnabled(\n    false,\n)\n",
            "ui-kit/src/test/kotlin/com/theoriacodex/app/ui/BrowserTest.kt": "val view = WebView(context)\nview.addJavascriptInterface(probe, \"t\")\n",
        }):
            self.assertEqual(
                [
                    ["feature-settings/src/main/kotlin/com/theoriacodex/app/settings/Help.kt", "creates"],
                    ["app/src/release/java/com/theoriacodex/app/Debugging.kt", "enables"],
                    ["media-kit/src/main/kotlin/com/theoriacodex/app/network/Bridge.kt", "opens"],
                    [challenge, "must"],
                    ["ui-kit/src/main/kotlin/com/theoriacodex/app/ui/Content.kt", "opens"],
                    ["ui-kit/src/main/kotlin/com/theoriacodex/app/ui/Files.kt", "opens"],
                ],
                [failure.split(" ", 2)[:2] for failure in check_architecture.webviews_stay_locked_down()],
            )


class SingleOwnerBuilderTest(unittest.TestCase):
    def builders_flagged(self, files: dict[str, str]) -> list[str]:
        self.assertIn(check_architecture.players_image_loaders_and_jobs_have_one_builder, check_architecture.RULES)
        with main_sources(files):
            return flagged(check_architecture.players_image_loaders_and_jobs_have_one_builder())

    def test_reports_an_exoplayer_built_outside_the_pool_and_scrub_preview_adr_0119_adr_0176(self) -> None:
        pool = "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt"
        scrub = "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ScrubPreviewPlayer.kt"
        self.assertEqual(
            [
                "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/EpisodePlayer.kt",
                scrub,
            ],
            self.builders_flagged({
                pool: "return ExoPlayer.Builder(appContext, renderers)\n",
                scrub: "val a = ExoPlayer.Builder(context)\nval b = ExoPlayer.Builder(context)\n",
                "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/EpisodePlayer.kt": "val player = ExoPlayer.Builder(context).build()\n",
                "feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ScrubTest.kt": "ExoPlayer.Builder(context).build()\n",
            }),
        )

    def test_reports_an_image_loader_built_outside_the_application_adr_0183(self) -> None:
        self.assertEqual(
            ["feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/Thumbs.kt"],
            self.builders_flagged({
                "app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt": "return ImageLoader.Builder(this)\n",
                "feed-kit/src/main/kotlin/com/theoriacodex/app/ui/components/Thumbs.kt": "val loader = ImageLoader.Builder(context).build()\n",
                "feed-kit/src/test/kotlin/com/theoriacodex/app/ui/components/ThumbsTest.kt": "ImageLoader.Builder(context).build()\n",
            }),
        )

    def test_reports_a_job_built_outside_app_job_adr_0182(self) -> None:
        self.assertEqual(
            ["feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesJobs.kt"],
            self.builders_flagged({
                "app/src/main/java/com/theoriacodex/app/AppJob.kt": "fun builder(context: Context) = JobInfo.Builder(id, ComponentName(context, service))\n",
                "feature-series/src/main/kotlin/com/theoriacodex/app/series/SeriesJobs.kt": "val job = JobInfo.Builder(7, component).build()\n",
            }),
        )


class SourceNameInventoryRuleTest(unittest.TestCase):
    shared = "feed-kit/src/main/kotlin/com/theoriacodex/app/feed/FeedPolicy.kt"
    named = (
        "import com.theoriacodex.domain.series.isExtensionSource\n"
        "fun skips(post: Post) = post.id.source == SourceKey.PIXIV || post.id.source.isCustomSite\n"
        "// SourceKey.HITOMI\n"
        "val label = \"SourceKey.HITOMI\"\n"
        "val sources = SourceKey.builtIns\n"
    )

    def failures(self, inventory: dict, text: str = named) -> list[str]:
        self.assertIn(check_architecture.shared_code_names_only_inventoried_sources, check_architecture.RULES)
        with main_sources({
            check_architecture.SOURCE_NAME_INVENTORY: json.dumps(inventory),
            "docs/adr/0074-media-quality-and-kind.md": "",
            self.shared: text,
            "feed-kit/src/test/kotlin/com/theoriacodex/app/feed/FeedPolicyTest.kt": self.named,
            "core-sources/src/main/kotlin/com/theoriacodex/sources/PixivAdapter.kt": self.named,
        }):
            return check_architecture.shared_code_names_only_inventoried_sources()

    def test_reports_shared_code_that_names_a_source_more_often_than_listed_adr_0294(self) -> None:
        self.assertEqual([], self.failures({self.shared: {"count": 3, "adr": "0074"}}))
        for inventory, allowed in (({self.shared: {"count": 2, "adr": "0074"}}, 2), ({}, 0)):
            [failure] = self.failures(inventory)
            self.assertIn(f"{self.shared} names sources 3 times where", failure)
            self.assertIn(f"allows {allowed}; decide from what the post", failure)

    def test_reports_an_inventory_count_above_what_the_file_names_adr_0294(self) -> None:
        for text, count in ((self.named, 3), ("val offered = post.media\n", 0)):
            [failure] = self.failures({self.shared: {"count": 4, "adr": "0074"}}, text)
            self.assertIn(f"{self.shared} names sources {count} times where", failure)
            self.assertIn("allows 4; lower its count", failure)

    def test_reports_an_inventoried_file_that_is_gone_adr_0294(self) -> None:
        gone = "feed-kit/src/main/kotlin/com/theoriacodex/app/feed/Gone.kt"
        [failure] = self.failures({self.shared: {"count": 3, "adr": "0074"}, gone: {"count": 1, "adr": "0074"}})
        self.assertIn(f"lists {gone}, which is not a shared source file", failure)

    def test_reports_an_inventory_entry_without_its_record_adr_0294(self) -> None:
        [failure] = self.failures({self.shared: {"count": 3, "adr": "9999"}})
        self.assertIn(f"explains {self.shared} with ADR 9999, which docs/adr does not hold", failure)


class FeedComputationContextRuleTest(unittest.TestCase):
    def test_reports_post_rows_written_outside_shared_posts_adr_0296(self) -> None:
        self.assertIn(check_architecture.post_rows_are_written_through_shared_posts, check_architecture.RULES)
        room = "core-data-android/src/main/kotlin/com/theoriacodex/data/android/room"
        shared = "dao.insertPost(row)\ndao.updatePostPayload(source, id, json)\ndao.deleteOrphanPost(source, id)\n"
        files = {
            f"{room}/SharedPosts.kt": shared,
            f"{room}/RoomRecentsRepository.kt": "contentDao\n    .updatePostPayload(source, id, json)\n",
            "core-data-android/src/main/java/com/theoriacodex/data/android/room/CodexLikesDao.java":
                "long insertPost(PostEntity entity);\nint updatePostPayload(String source);\nint deleteOrphanPost(String source);\n",
            "app/src/main/java/com/theoriacodex/app/ui/routes/ViewerRouteWorkflow.kt": "codexRepository.updatePost(post)\n",
            "app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/ReleaseDataAcceptanceActivity.kt":
                "database.codexLikesDao().insertPost(row)\n",
        }
        with main_sources(files):
            self.assertEqual([f"{room}/RoomRecentsRepository.kt"], flagged(check_architecture.post_rows_are_written_through_shared_posts()))
            rewrite(f"{room}/SharedPosts.kt", shared + "dao.insertPost(other)\n")
            self.assertIn(f"{room}/SharedPosts.kt", flagged(check_architecture.post_rows_are_written_through_shared_posts()))

    def test_reports_production_code_providing_the_feed_computation_context_adr_0106(self) -> None:
        self.assertIn(check_architecture.only_tests_replace_the_feed_computation_context, check_architecture.RULES)
        with main_sources({
            "media-kit/src/main/kotlin/com/theoriacodex/app/ui/components/OffMainComputation.kt":
                "val LocalFeedComputationContext = staticCompositionLocalOf<CoroutineContext> { Dispatchers.Default }\n"
                "val background = LocalFeedComputationContext.current\n",
            "feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchFeed.kt":
                "CompositionLocalProvider(LocalFeedComputationContext provides Dispatchers.IO) {}\n",
            "feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchGrid.kt":
                "CompositionLocalProvider(LocalFeedComputationContext.provides(Dispatchers.Main)) {}\n",
            "feature-search/src/test/kotlin/com/theoriacodex/app/search/FramesTest.kt":
                "CompositionLocalProvider(LocalFeedComputationContext provides background) {}\n",
        }):
            self.assertEqual(
                ["feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchFeed.kt",
                 "feature-search/src/main/kotlin/com/theoriacodex/app/search/SearchGrid.kt"],
                flagged(check_architecture.only_tests_replace_the_feed_computation_context()),
            )


class BuildSettingsRuleTest(unittest.TestCase):
    def test_reports_kotlin_backend_threads_in_build_files(self) -> None:
        self.assertIn(check_architecture.kotlin_backend_threads_stay_unset, check_architecture.RULES)
        with main_sources({
            "gradle.properties": "kotlin.compiler.execution.strategy=daemon\n",
            "app/build.gradle.kts": 'kotlin { compilerOptions { freeCompilerArgs.add("-Xbackend-threads=0") } }\n',
            "media-kit/gradle.properties": "# Leave -Xbackend-threads unset\n! Leave -Xbackend-threads unset\nkotlin.daemon.jvmargs=-Xmx2g\n",
            "feed-kit/build.gradle.kts": "val a = 1 // Leave -Xbackend-threads unset (AGENTS.md)\n/* outer /* inner */ -Xbackend-threads=2 */\n",
            "core-data/build.gradle.kts": '/* jvm */ freeCompilerArgs.add("-Xbackend-threads=2")\n',
            "ui-kit/build.gradle.kts": 'val flag = """\n    #-Xbackend-threads=2\n""".trimMargin("#")\n',
            "vision-kit/build.gradle": "/* example: /* */\nfreeCompilerArgs += '-Xbackend-threads=2'\n",
            "feed-kit/gradle.properties": "kotlin.compiler.args=https://example.invalid/-Xbackend-threads=4\n",
            "core-domain/gradle.properties": "kotlin.args=-Xbackend-\\\n    threads=2\n",
            "app/build/tmp/gradle.properties": "-Xbackend-threads=4\n",
        }):
            self.assertEqual(
                [
                    "app/build.gradle.kts",
                    "core-data/build.gradle.kts",
                    "ui-kit/build.gradle.kts",
                    "vision-kit/build.gradle",
                    "core-domain/gradle.properties",
                    "feed-kit/gradle.properties",
                ],
                flagged(check_architecture.kotlin_backend_threads_stay_unset()),
            )

    def test_reports_a_robolectric_sdk_the_pinned_runtime_cannot_serve(self) -> None:
        self.assertIn(check_architecture.robolectric_runtime_matches_its_sdk, check_architecture.RULES)
        catalog = 'robolectric = "4.17"\nrobolectricAndroidAll = "16-robolectric-13921718-i7"\n'
        with main_sources({
            "gradle/libs.versions.toml": catalog,
            "app/src/test/resources/robolectric.properties": "sdk=36\n",
            "media-kit/src/test/resources/robolectric.properties": "sdk=37\n",
            "feed-kit/src/test/resources/robolectric.properties": "sdk=36, 35\n",
            "vision-kit/src/test/resources/robolectric.properties": "graphicsMode=NATIVE\n",
            "ui-kit/src/test/resources/robolectric.properties": "sdk: 37\n",
            "core-data-android/src/test/resources/robolectric.properties": "sdk 35\n",
            "extension-host/src/test/resources/robolectric.properties": "sdk : 36\n",
            "feature-viewer/src/test/resources/robolectric.properties": "# sdk=35\nsdk\ngraphicsMode=NATIVE\n",
            "feature-series/src/test/resources/robolectric.properties": "  sdk=\\\n    35\n",
        }):
            self.assertEqual(
                [
                    "core-data-android/src/test/resources/robolectric.properties",
                    "feature-series/src/test/resources/robolectric.properties",
                    "feed-kit/src/test/resources/robolectric.properties",
                    "media-kit/src/test/resources/robolectric.properties",
                    "ui-kit/src/test/resources/robolectric.properties",
                ],
                flagged(check_architecture.robolectric_runtime_matches_its_sdk()),
            )
            (check_architecture.ROOT / "gradle/libs.versions.toml").write_text('robolectric = "4.17"\n', encoding="utf-8")
            self.assertEqual(
                ["gradle/libs.versions.toml must pin robolectricAndroidAll to an Android release (AGENTS.md)"],
                check_architecture.robolectric_runtime_matches_its_sdk(),
            )


class DecimalDigitsRuleTest(unittest.TestCase):
    def test_reports_a_decimal_parsed_from_digits_of_any_script_adr_0312(self) -> None:
        with main_sources({
            "core-domain/src/main/kotlin/Gaps.kt": 'val n = Regex("""(\\d+)""").find(name)!!.groupValues[1].toFloat()\n',
            "app/src/main/java/Names.kt": "val n = NUMBER.findAll(name.filter(Char::isDigit)).map { it.value.toDouble() }\n",
            "core-domain/src/main/kotlin/Ascii.kt": 'val n = Regex("[0-9]+").find(name)!!.value.toFloat()\n',
            "core-domain/src/main/kotlin/Whole.kt": 'val n = Regex("\\\\d+").find(name)!!.value.toInt()\n',
        }):
            self.assertEqual(
                ["app/src/main/java/Names.kt", "core-domain/src/main/kotlin/Gaps.kt"],
                [failure.split(" ", 1)[0] for failure in check_architecture.decimals_match_ascii_digits()],
            )


class SuppressionRuleTest(unittest.TestCase):
    DETEKT = check_architecture.DETEKT_CONFIG
    ACTIVE = "potential-bugs:\n  active: true\n  ImplicitDefaultLocale:\n    active: true\n    excludes: []\n  TooManyFunctions:\n    active: false\n"

    def test_names_each_suppressed_id_missing_from_the_allowed_list(self) -> None:
        self.assertIn(check_architecture.suppressions_name_active_rules, check_architecture.RULES)
        with main_sources({
            self.DETEKT: self.ACTIVE,
            "app/src/main/java/Allowed.kt": '@file:Suppress("DEPRECATION", "unused")\n\n@Suppress("ImplicitDefaultLocale")\nclass Allowed\n',
            "app/src/main/java/Large.kt": '@Suppress("LargeClass")\nclass Large\n\n@SuppressWarnings("LargeClass")\nclass Larger\n',
            "app/src/benchmarkRelease/java/Split.kt": 'package app\n\n@Suppress(\n    "UNCHECKED_CAST",\n    "MagicNumber",\n)\nclass Split\n',
            "app/src/releaseAcceptance/java/Constant.kt": "@Suppress(HIDDEN_ID)\nclass Constant\n",
            "extension-host/src/main/kotlin/Shim.kt": '@file:Suppress("PropertyName", "VariableNaming")\n',
            "app/src/test/java/ProbeTest.kt": '@Suppress("TooManyFunctions")\nclass ProbeTest\n',
        }):
            self.assertEqual(
                [
                    f"{place} suppresses {name}, which is not in ALLOWED_SUPPRESSIONS in scripts/check_architecture.py; "
                    "add it to the list if its rule is active, or remove it"
                    for place, name in (
                        ("app/src/benchmarkRelease/java/Split.kt:3", "MagicNumber"),
                        ("app/src/main/java/Large.kt:1", "LargeClass"),
                        ("app/src/main/java/Large.kt:4", "LargeClass"),
                        ("app/src/releaseAcceptance/java/Constant.kt:1", "HIDDEN_ID"),
                        ("extension-host/src/main/kotlin/Shim.kt:1", "VariableNaming"),
                    )
                ],
                check_architecture.suppressions_name_active_rules(),
            )

    def test_reports_an_allowed_id_that_detekt_switches_off(self) -> None:
        with main_sources({self.DETEKT: self.ACTIVE}):
            self.assertEqual([], check_architecture.suppressions_name_active_rules())
            rewrite(self.DETEKT, "potential-bugs:\n  active: true\n  ImplicitDefaultLocale:\n    excludes: []\n\n    active: false\n")
            self.assertEqual(
                ["config/detekt/detekt.yml switches ImplicitDefaultLocale off, so remove it from ALLOWED_SUPPRESSIONS in "
                 "scripts/check_architecture.py and from every @Suppress"],
                check_architecture.suppressions_name_active_rules(),
            )


if __name__ == "__main__":
    unittest.main()
