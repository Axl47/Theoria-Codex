#!/usr/bin/env python3
import functools
import ipaddress
import json
import os
import re
import sys
import xml.etree.ElementTree as ElementTree
from collections.abc import Callable
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_comments  # noqa: E402

FORBIDDEN_APP_LOGIC_DEPENDENCIES = [
    'project(":app")',
    'project(":core-sources")',
    "com.android",
    "androidx.room",
    "androidx.media3",
    "androidx.compose",
    "coil",
]

APP_LOGIC_OWNERS = [
    "SearchContract.kt",
    "SearchDraftReducer.kt",
    "SearchStateReducer.kt",
    "SearchExecutionContract.kt",
    "SearchScopedInputPolicy.kt",
    "SearchVisibilityFilters.kt",
    "FeedPlaybackPolicy.kt",
    "DurationFilterReadiness.kt",
    "PostMediaPolicy.kt",
    "TrainingTags.kt",
]

SCOPED_POLICY_DECLARATIONS = [
    "data class SearchScopePrefix",
    "data class ParsedScopedInput",
    "fun parseScopedInput",
    "fun resolveSupportedScope",
    "SEARCH_SCOPE_PREFIXES = mapOf",
    "const val UNIFIED_SCOPED_INPUT_BLOCKED_MESSAGE",
    "const val UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE",
    "const val UNSUPPORTED_SEARCH_SCOPE_MESSAGE",
]


RULES: list[Callable[[], list[str]]] = []


def rule(check: Callable[[], list[str]]) -> Callable[[], list[str]]:
    RULES.append(check)
    return check


def read(relative: str) -> str:
    return (ROOT / relative).read_text(encoding="utf-8")


def files_under(directory: Path):
    return (path for path in directory.rglob("*") if path.is_file())


TEST_SOURCE_SETS = ("test", "androidTest", "sharedTest")


def relative(path: Path) -> str:
    return path.as_posix().removeprefix(f"{ROOT.as_posix()}/")


def is_shipped(path: Path) -> bool:
    return not relative(path).split("/")[2].startswith(TEST_SOURCE_SETS)


def shipped_files(*patterns: str) -> list[Path]:
    return sorted({path for pattern in patterns for path in ROOT.glob(pattern) if path.is_file() and is_shipped(path)})


@functools.cache
def without_strings_and_comments(text: str, kotlin: bool = True) -> str:
    return check_comments.mask_source(text, kotlin=kotlin, mask_literals=True)


def active_properties_text(text: str) -> str:
    logical: list[str] = []
    current = ""
    continuing = False
    for raw in text.splitlines():
        if not continuing:
            stripped = raw.lstrip(" \t\f")
            if not stripped or stripped[0] in "#!":
                continue
            piece = raw
        else:
            piece = raw.lstrip(" \t\f")
        trailing_backslashes = len(piece) - len(piece.rstrip("\\"))
        if trailing_backslashes % 2 == 1:
            current += piece[:-1]
            continuing = True
        else:
            logical.append(current + piece)
            current = ""
            continuing = False
    if continuing:
        logical.append(current)
    return "\n".join(logical)


def function_body(code: str, signature: str) -> tuple[int, int]:
    start = code.find(signature)
    if start < 0:
        return 0, 0
    end = re.compile(r"\n(?=[^\s)])").search(code, start)
    return start, end.start() if end else len(code)


def shipped_sources() -> tuple[tuple[str, str], ...]:
    return shipped_sources_under(ROOT)


# Keyed on the root so a test's temporary ROOT never reads another root's sources; one run reads each file once.
@functools.cache
def shipped_sources_under(root: Path) -> tuple[tuple[str, str], ...]:
    return tuple(
        (path.relative_to(root).as_posix(), without_strings_and_comments(path.read_text(encoding="utf-8"), kotlin=path.suffix == ".kt"))
        for path in shipped_files("*/src/*/**/*")
        if path.suffix in (".kt", ".java")
    )


def confined(pattern: re.Pattern[str], owners: dict[str, int | None], breach: str) -> list[str]:
    """Shipped sources that match [pattern] outside [owners], or an owner whose match count differs from its own
    (None: any count)."""
    failures = []
    for relative, text in shipped_sources():
        found = len(pattern.findall(text))
        allowed = owners.get(relative, 0)
        if allowed is not None and found != allowed:
            failures.append(f"{relative} {breach}" + (f" ({found} found where its owner entry says {allowed})" if allowed else ""))
    return failures


@rule
def app_logic_stays_platform_free() -> list[str]:
    build = read("app-logic/build.gradle.kts")
    failures = [
        f"app-logic/build.gradle.kts must declare implementation(project(\":{module}\"))"
        for module in ("core-domain", "core-data")
        if f'implementation(project(":{module}"))' not in build
    ]
    failures += [
        f"app-logic/build.gradle.kts has a forbidden dependency: {forbidden}"
        for forbidden in FORBIDDEN_APP_LOGIC_DEPENDENCIES
        if forbidden in build
    ]
    pixiv_adapter = read("core-sources/src/main/kotlin/com/theoriacodex/sources/pixiv/PixivSourceAdapter.kt")
    if "com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME" not in pixiv_adapter:
        failures.append("PixivSourceAdapter's ugoira MIME symbol must delegate to com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME")
    return failures


@rule
def moved_owners_stay_in_app_logic() -> list[str]:
    app_roots = [
        module / "src/main"
        for module in ROOT.iterdir()
        if module.is_dir() and (module.name.endswith("-kit") or module.name.startswith("feature-"))
    ] + [ROOT / "app/src/main/java"]
    app_names = {path.name for directory in app_roots for path in files_under(directory)}
    app_logic_names = {path.name for path in files_under(ROOT / "app-logic/src/main")}
    failures = []
    for owner in APP_LOGIC_OWNERS:
        if owner not in app_logic_names:
            failures.append(f"{owner} must exist in app-logic")
        if owner in app_names:
            failures.append(f"{owner} reappeared in :app, a kit or a feature; it belongs in app-logic")
    scoped_policy = read("app-logic/src/main/kotlin/com/theoriacodex/app/search/SearchScopedInputPolicy.kt")
    former_owners = [
        "feed-kit/src/main/kotlin/com/theoriacodex/app/search/SearchCoordinator.kt",
        "app-logic/src/main/kotlin/com/theoriacodex/app/search/state/SearchDraftReducer.kt",
    ]
    for declaration in SCOPED_POLICY_DECLARATIONS:
        if declaration not in scoped_policy:
            failures.append(f"SearchScopedInputPolicy.kt must own {declaration}")
        failures += [
            f"{Path(owner).name} duplicates {declaration}, which SearchScopedInputPolicy.kt owns"
            for owner in former_owners
            if declaration in read(owner)
        ]
    return failures


@rule
def quality_gates_cover_app_logic() -> list[str]:
    check = read("scripts/check.sh")
    included_modules = json.loads(read("config/quality/coverage-boundaries.json")).get("includeModules", [])
    expectations = [
        ('include(":app-logic")' in read("settings.gradle.kts"), "settings.gradle.kts must include :app-logic"),
        ('kover(project(":app-logic"))' in read("build.gradle.kts"), "build.gradle.kts must include :app-logic in coverage"),
        (":app-logic:detektMain" in check, "scripts/check.sh must run :app-logic:detektMain"),
        ("--boundaries config/quality/coverage-boundaries.json" in check, "scripts/check.sh must check coverage boundaries"),
        ("app-logic" in included_modules, "config/quality/coverage-boundaries.json must include app-logic"),
        ("*/build/reports/detekt/" in map(str.strip, read(".github/workflows/verify.yml").splitlines()), "verify.yml must upload every module's Detekt report"),
    ]
    return [message for passed, message in expectations if not passed]


PIXIV_MEDIUM_FIRST_EXCEPTION = "if (post.id.source == SourceKey.PIXIV && full != null) {"
GELBOORU_URL_REWRITE_EXCEPTIONS = (
    "if (source == SourceKey.GELBOORU) normalizeGelbooruMediaUrl(location) else location",
    "if (post.id.source != SourceKey.GELBOORU) return ref",
)
SOURCE_DECISION = re.compile(r"source\.id\b|isCustomSite|isExtensionSource|source\s*[!=]=")


@rule
def delivery_plans_ignore_source_names() -> list[str]:
    post_media = read("media-kit/src/main/kotlin/com/theoriacodex/app/media/PostMedia.kt")
    masked = without_strings_and_comments(post_media, kotlin=True)
    decided = post_media
    for exception in (PIXIV_MEDIUM_FIRST_EXCEPTION, *GELBOORU_URL_REWRITE_EXCEPTIONS):
        decided = decided.replace(exception, "", 1)
    expectations = [
        ("hasLighterRenditions()" in masked[slice(*function_body(masked, "private fun mediaDeliveryPlan("))],
         "PostMedia.kt's mediaDeliveryPlan must upgrade quality from hasLighterRenditions()"),
        ("SourceKey." not in decided, "PostMedia.kt's delivery plans must decide from the media, not from SourceKey"),
        (not SOURCE_DECISION.search(decided),
         "PostMedia.kt's delivery plans must not decide from a source id or kind"),
        (not re.search(r"setOf\(\s*SourceKey", post_media), "PostMedia.kt must not keep a set of SourceKeys"),
    ]
    return [message for passed, message in expectations if not passed]


SOURCE_NAME = re.compile(r"\bSourceKey\s*\.\s*[A-Z][A-Z0-9_]*\b|\bisCustomSite\b|\bisExtensionSource\b")
SOURCE_NAME_MODULES = {
    "app-logic", "feature-discover", "feature-library", "feature-search", "feature-series", "feature-viewer", "feed-kit", "media-kit",
}
SOURCE_NAME_INVENTORY = "config/quality/source-name-inventory.json"
SOURCE_NAME_ADR = "(docs/adr/0294-shared-modules-source-name-inventory.md)"


def in_source_name_scope(relative: str) -> bool:
    module, _, source_set = relative.split("/")[:3]
    return module in SOURCE_NAME_MODULES and source_set == "main"


@rule
def shared_code_names_only_inventoried_sources() -> list[str]:
    inventory: dict[str, dict] = json.loads(read(SOURCE_NAME_INVENTORY))
    records = {path.name[:4] for path in (ROOT / "docs/adr").glob("[0-9][0-9][0-9][0-9]-*.md")}
    found = {relative: len(SOURCE_NAME.findall(text)) for relative, text in shipped_sources() if in_source_name_scope(relative)}
    failures = []
    for relative, entry in inventory.items():
        if relative not in found:
            failures.append(f"{SOURCE_NAME_INVENTORY} lists {relative}, which is not a shared source file; remove or rename its entry {SOURCE_NAME_ADR}")
        if entry["adr"] not in records:
            failures.append(f"{SOURCE_NAME_INVENTORY} explains {relative} with ADR {entry['adr']}, which docs/adr does not hold {SOURCE_NAME_ADR}")
    for relative, count in found.items():
        allowed = inventory.get(relative, {"count": 0})["count"]
        if count > allowed:
            failures.append(
                f"{relative} names sources {count} times where {SOURCE_NAME_INVENTORY} allows {allowed}; decide from what the post, "
                f"its media or its adapter offers, or list the name with the ADR that explains it {SOURCE_NAME_ADR}"
            )
        elif count < allowed:
            failures.append(
                f"{relative} names sources {count} times where {SOURCE_NAME_INVENTORY} allows {allowed}; lower its count, "
                f"or remove the entry at zero {SOURCE_NAME_ADR}"
            )
    return failures


WAIT_HELPERS = "ui-kit/src/testFixtures/kotlin/com/theoriacodex/app/testing/ComposeWaitTestSupport.kt"
DEVICE_WAITS = "app/src/androidTest/java/com/theoriacodex/app/DeviceWaits.kt"
NON_IDLING_WAIT_FILES = {
    "feature-viewer/src/test/kotlin/com/theoriacodex/app/viewer/ViewerUgoiraReadyTest.kt",
    "media-kit/src/test/kotlin/com/theoriacodex/app/ui/components/OffMainComputationTest.kt",
}

BARE_COMPOSE_WAIT = re.compile(r"(?<![A-Za-z0-9_])waitUntil\s*[({]")
WAIT_DECLARATION = re.compile(r"\bfun\s+waitUntil\s*\(")
NON_IDLING_WAIT = re.compile(r"\bwaitUntilWithoutIdling\b")


def is_bare_compose_wait(line: str) -> bool:
    return bool(BARE_COMPOSE_WAIT.search(line)) and not WAIT_DECLARATION.search(line)


def test_lines(pattern: str, helpers: str):
    """(file, line number, line) of every Kotlin test source matching [pattern], except the [helpers] file that wraps the waits."""
    for source in sorted(ROOT.glob(pattern)):
        if relative(source) != helpers:
            for number, line in enumerate(source.read_text(encoding="utf-8").splitlines(), start=1):
                yield relative(source), number, line


@rule
def host_tests_wait_settled() -> list[str]:
    failures = []
    for source, number, line in [*test_lines("*/src/test*/**/*.kt", WAIT_HELPERS), *test_lines("*/src/sharedTest/**/*.kt", WAIT_HELPERS)]:
        if is_bare_compose_wait(line):
            fix = "move the wait into the host or device test" if "/src/sharedTest/" in source else "use waitUntilSettled"
            failures.append(f"{source}:{number} uses a bare waitUntil; {fix} (docs/adr/0210-host-test-compose-waits.md)")
        if NON_IDLING_WAIT.search(line) and source not in NON_IDLING_WAIT_FILES:
            failures.append(
                f"{source}:{number} uses waitUntilWithoutIdling, which only the screens listed in "
                "docs/adr/0210-host-test-compose-waits.md and NON_IDLING_WAIT_FILES may use"
            )
    return failures


@rule
def device_tests_name_their_waits() -> list[str]:
    return [
        f"{source}:{number} uses a bare waitUntil; name the wait with waitFor or waitForValue (docs/adr/0286-emulator-lane-reports-what-it-ran.md)"
        for source, number, line in test_lines("*/src/androidTest/**/*.kt", DEVICE_WAITS)
        if is_bare_compose_wait(line)
    ]


VISION_COMMIT = re.compile(r"\bVisionCommit\b")
VISION_OPT_IN = re.compile(r"\bOptIn\s*\([^)]*\bVisionCommit\b")
VISION_WRITERS = (
    "vision-kit/src/main/kotlin/com/theoriacodex/app/vision/PictureTagger.kt",
    "vision-kit/src/main/kotlin/com/theoriacodex/app/vision/DescriptionIndex.kt",
)
VISION_WIDE_OPT_IN = re.compile(
    r"@file:OptIn\s*\([^)]*\bVisionCommit\b"
    r"|\bOptIn\s*\([^)]*\bVisionCommit\b[^)]*\)\s*(?:@[\w.]+(?:\([^)]*\))?\s*|(?:public|internal|private|open|abstract|data|sealed)\s+)*(?:class|object|interface)\b"
)
VISION_PROPAGATORS = (
    "core-data/src/main/kotlin/com/theoriacodex/data/repository/VisualSignatureRepository.kt",
    "core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomVisualSignatureRepository.kt",
    "core-data/src/main/kotlin/com/theoriacodex/data/repository/DescriptionVectorRepository.kt",
    "core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/RoomDescriptionVectorRepository.kt",
)


# Build output and third-party trees hold no build settings of ours, and walking them dominated the scan.
SKIPPED_DIRECTORIES = {"build", ".gradle", ".git", "node_modules"}


def gradle_files() -> list[Path]:
    """Build scripts and gradle.properties files under ROOT, outside SKIPPED_DIRECTORIES."""
    found = []
    for directory, subdirectories, names in os.walk(ROOT):
        subdirectories[:] = [name for name in subdirectories if name not in SKIPPED_DIRECTORIES]
        found += [Path(directory, name) for name in names if name.endswith((".gradle.kts", ".gradle")) or name == "gradle.properties"]
    return sorted(found)


def build_scripts() -> list[tuple[str, str]]:
    return [
        (path.relative_to(ROOT).as_posix(), path.read_text(encoding="utf-8"))
        for path in gradle_files()
        if path.name != "gradle.properties"
    ]


@rule
def vision_results_are_written_under_commits() -> list[str]:
    reason = (
        "only the model indexes (PictureTagger, DescriptionIndex) write vision results, each under its commits lock "
        "(docs/adr/0097-picture-tagger-session-and-commits.md, docs/adr/0261-search-by-description.md)"
    )
    failures = []
    for relative, text in [*shipped_sources(), *build_scripts()]:
        if relative in VISION_WRITERS:
            if VISION_WIDE_OPT_IN.search(text):
                failures.append(f"{relative} opts into VisionCommit for a whole class or file; opt in on each function that writes; {reason}")
            continue
        if relative in VISION_PROPAGATORS:
            if VISION_OPT_IN.search(text):
                failures.append(f"{relative} opts into VisionCommit; it may only pass the marker on; {reason}")
        elif VISION_COMMIT.search(text):
            failures.append(f"{relative} names VisionCommit; {reason}")
    return failures


READ_LOGS_REQUEST = re.compile(r"<uses-permission\b[^>]*>")
XML_COMMENT = re.compile(r"<!--.*?-->", re.DOTALL)
REMOVED_BY_MERGER = re.compile(r"""tools:node\s*=\s*["']remove["']""")


@rule
def no_manifest_reads_other_apps_logs() -> list[str]:
    return [
        f"{path.relative_to(ROOT).as_posix()} requests READ_LOGS; the diagnostic report reads only the app's own log "
        "(docs/adr/0103-diagnostics-log-and-usage.md)"
        for path in sorted(ROOT.glob("*/src/*/AndroidManifest.xml"))
        if any(
            "android.permission.READ_LOGS" in tag and not REMOVED_BY_MERGER.search(tag)
            for tag in READ_LOGS_REQUEST.findall(XML_COMMENT.sub("", path.read_text(encoding="utf-8")))
        )
    ]


DOWNLOAD_MANAGER = re.compile(r"\bDownloadManager\b|\bDOWNLOAD_SERVICE\b")
DOWNLOAD_MANAGER_OWNERS = re.compile(r"media-kit/src/main/kotlin/(?:.+/)?(?:PostDownloads|PostDownloadService|PostDownloadFiles)\.kt")


@rule
def only_post_downloads_use_download_manager() -> list[str]:
    return [
        f"{relative} uses Android's DownloadManager; only post downloads queue there, and animation export uses the "
        "app's own transport (docs/adr/0110-offline-media-jobs.md)"
        for relative, text in shipped_sources()
        if not DOWNLOAD_MANAGER_OWNERS.fullmatch(relative) and DOWNLOAD_MANAGER.search(text)
    ]


ANDROID_NAMESPACE = "{http://schemas.android.com/apk/res/android}"
TOOLS_NAMESPACE = "{http://schemas.android.com/tools}"
CLEARTEXT_ADR = "(docs/adr/0048-provider-media-urls.md)"


@rule
def provider_media_never_loads_in_cleartext() -> list[str]:
    failures = []
    for manifest_path in shipped_files("*/src/*/AndroidManifest.xml"):
        name = manifest_path.relative_to(ROOT).as_posix()
        application = ElementTree.fromstring(manifest_path.read_text(encoding="utf-8")).find("application")
        if application is None:
            continue
        config_name = application.get(f"{ANDROID_NAMESPACE}networkSecurityConfig")
        if config_name not in (None, "@xml/network_security_config") or (config_name is None and name == "app/src/main/AndroidManifest.xml"):
            failures.append(f"{name} must apply @xml/network_security_config {CLEARTEXT_ADR}")
        if application.get(f"{ANDROID_NAMESPACE}usesCleartextTraffic", "false") != "false":
            failures.append(f"{name} must not set usesCleartextTraffic {CLEARTEXT_ADR}")
        removed = application.get(f"{TOOLS_NAMESPACE}remove", "")
        if application.get(f"{TOOLS_NAMESPACE}node") in ("replace", "remove") or "networkSecurityConfig" in removed:
            failures.append(f"{name} must not drop the application's network security config {CLEARTEXT_ADR}")
    configs = shipped_files("*/src/*/res/xml*/network_security_config.xml")
    if not any(path.relative_to(ROOT).parts[0] == "app" for path in configs):
        failures.append(f"app has no network_security_config.xml {CLEARTEXT_ADR}")
    for config_path in configs:
        name = config_path.relative_to(ROOT).as_posix()
        config = ElementTree.fromstring(config_path.read_text(encoding="utf-8"))
        for element in config.iter():
            value = element.get("cleartextTrafficPermitted")
            if value not in (None, "true", "false"):
                failures.append(f'{name} sets cleartextTrafficPermitted="{value}"; write true or false {CLEARTEXT_ADR}')
        base = config.find("base-config")
        if base is None or base.get("cleartextTrafficPermitted") != "false":
            failures.append(f"{name} must refuse cleartext in its base-config {CLEARTEXT_ADR}")
        base_permits = base is None or base.get("cleartextTrafficPermitted", "true") != "false"
        for host in sorted(host for host in cleartext_hosts(config, base_permits) if not is_loopback(host)):
            failures.append(f"{name} allows cleartext to {host}; only loopback may {CLEARTEXT_ADR}")
    return failures


def is_loopback(host: str) -> bool:
    name = host.strip().strip("[]").lower()
    if name == "localhost":
        return True
    try:
        return ipaddress.ip_address(name).is_loopback
    except ValueError:
        return False


def cleartext_hosts(parent: ElementTree.Element, inherited: bool) -> set[str]:
    hosts: set[str] = set()
    for domain_config in parent.findall("domain-config"):
        permitted = domain_config.get("cleartextTrafficPermitted", "true" if inherited else "false") != "false"
        if permitted:
            hosts |= {(domain.text or "").strip() for domain in domain_config.findall("domain")}
        hosts |= cleartext_hosts(domain_config, permitted)
    return hosts



OKHTTP_CLIENT_CONSTRUCTION = re.compile(r"\bOkHttpClient\s*(?:\.\s*Builder\s*)?\(\s*\)")
OKHTTP_CLIENT_OWNERS: dict[str, int | None] = {
    "core-sources/src/main/kotlin/com/theoriacodex/sources/http/DefaultSourceHttpClient.kt": 1,
    "media-kit/src/main/kotlin/com/theoriacodex/app/network/AppHttpClients.kt": 1,
    "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/PixivUgoiraClient.kt": 1,
    "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoHttpDataSource.kt": 1,
    "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt": 1,
}


@rule
def http_clients_derive_from_the_shared_client() -> list[str]:
    return confined(
        OKHTTP_CLIENT_CONSTRUCTION,
        OKHTTP_CLIENT_OWNERS,
        "builds its own OkHttpClient; derive it from AppHttpClients' shared client with newBuilder() "
        "(docs/adr/0102-app-http-clients.md)",
    )


REQUEST_BODY = re.compile(r"\b(?:toRequestBody|asRequestBody|FormBody|MultipartBody)\b|\bRequestBody\s*\.\s*create\b|\.\s*method\s*\(")
REQUEST_BODY_OWNERS: dict[str, int | None] = {
    "core-sources/src/main/kotlin/com/theoriacodex/sources/http/DefaultSourceHttpClient.kt": None,
    "extension-host/src/main/kotlin/eu/kanade/tachiyomi/network/Requests.kt": None,
}
PROVIDER_POST = re.compile(r"\.\s*post(?:Form|Json)\s*\(")
PROVIDER_POST_OWNERS: dict[str, int | None] = {
    "core-sources/src/main/kotlin/com/theoriacodex/sources/pixiv/PixivAuthApi.kt": None,
    "core-sources/src/main/kotlin/com/theoriacodex/sources/nhentai/NhentaiSourceAdapter.kt": None,
    "core-sources/src/main/kotlin/com/theoriacodex/sources/health/ChallengeObservingHttpClient.kt": None,
    "app/src/fixtures/java/com/theoriacodex/app/fixtures/ProviderShapedSource.kt": None,
}
LOCAL_ACTIONS_ADR = "(docs/adr/0019-followed-and-saved-new-post-marks.md)"


@rule
def likes_and_follows_send_nothing() -> list[str]:
    return confined(
        REQUEST_BODY, REQUEST_BODY_OWNERS,
        f"builds a request body; only the source HTTP transports do, and likes and follows stay local {LOCAL_ACTIONS_ADR}",
    ) + confined(
        PROVIDER_POST, PROVIDER_POST_OWNERS,
        f"posts to a provider; only Pixiv login and nhentai's lookups do, and likes and follows stay local {LOCAL_ACTIONS_ADR}",
    )


KEEP_SCREEN_ON = re.compile(r"\b(?:keepScreenOn|setKeepScreenOn|FLAG_KEEP_SCREEN_ON)\b")
KEEP_SCREEN_ON_OWNERS: dict[str, int | None] = {
    "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ViewerScreen.kt": None,
    "app/src/benchmarkRelease/java/com/theoriacodex/app/benchmark/BenchmarkFixtureActivity.kt": None,
    "app/src/debug/java/com/theoriacodex/app/fixtures/JourneyTestActivity.kt": None,
}
KEEP_SCREEN_ON_ADR = "(docs/adr/0211-viewer-owns-keep-screen-on.md)"
XML_KEEP_SCREEN_ON = re.compile(r"\bandroid:keepScreenOn\b")


@rule
def viewer_owns_keep_screen_on() -> list[str]:
    return confined(
        KEEP_SCREEN_ON, KEEP_SCREEN_ON_OWNERS, f"keeps the screen on; only the Viewer decides that {KEEP_SCREEN_ON_ADR}",
    ) + [
        f"{path.relative_to(ROOT).as_posix()} sets keepScreenOn; only the Viewer decides that {KEEP_SCREEN_ON_ADR}"
        for path in shipped_files("*/src/*/res/layout*/*.xml", "*/src/*/res/values*/*.xml")
        if XML_KEEP_SCREEN_ON.search(XML_COMMENT.sub("", path.read_text(encoding="utf-8")))
    ]


SCREENS_ADR = "(docs/adr/0220-screens-leave-as-one-opaque-unit.md)"
DESTINATION = re.compile(r"\bcomposable\s*(?:<(?P<type>[^>]*)>|\(\s*(?:route\s*=\s*)?(?P<route>[^,)]*)|(?=\{))")
OPAQUE_SCREEN_OWNER = "app/src/main/java/com/theoriacodex/app/ui/AppNavigation.kt"
OPAQUE_SCREEN = "fun NavGraphBuilder.opaqueScreen("
SEE_THROUGH_DESTINATIONS = {"AppRoute.Viewer", "AppRoute.CodexDetail"}
VIEWER_NAVIGATION = re.compile(r"\bnavigate\s*\(\s*(?:route\s*=\s*)?AppRoute\s*\.\s*Viewer\b")
VIEWER_LAUNCH_OWNER = "app/src/main/java/com/theoriacodex/app/ui/TheoriaViewerLaunch.kt"
VIEWER_LAUNCH = "fun TheoriaShell.launchViewer("


def line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


@rule
def full_screens_are_opaque() -> list[str]:
    failures = []
    for relative, code in shipped_sources():
        start, end = function_body(code, OPAQUE_SCREEN) if relative == OPAQUE_SCREEN_OWNER else (0, 0)
        for match in DESTINATION.finditer(code):
            route = (match["type"] or match["route"] or "").strip()
            if route not in SEE_THROUGH_DESTINATIONS and not start <= match.start() < end:
                failures.append(
                    f"{relative}:{line_of(code, match.start())} declares {route or 'a destination'} with composable; "
                    f"declare full screens with opaqueScreen {SCREENS_ADR}"
                )
    return failures


@rule
def viewers_launch_through_launch_viewer() -> list[str]:
    failures = []
    for relative, code in shipped_sources():
        start, end = function_body(code, VIEWER_LAUNCH) if relative == VIEWER_LAUNCH_OWNER else (0, 0)
        failures += [
            f"{relative}:{line_of(code, match.start())} navigates to AppRoute.Viewer outside launchViewer, "
            f"which hands the launch its card origin {SCREENS_ADR}"
            for match in VIEWER_NAVIGATION.finditer(code)
            if not start <= match.start() < end
        ]
    return failures


WEBVIEW_CONSTRUCTION = re.compile(r"\bWebView\s*\(")
WEBVIEW_OWNERS: dict[str, int | None] = {
    "ui-kit/src/main/kotlin/com/theoriacodex/app/ui/components/BrowserPage.kt": 1,
    "media-kit/src/main/kotlin/com/theoriacodex/app/network/WebViewChallengeBrowser.kt": 1,
}
WEBVIEW_LOCKS = (re.compile(r"\ballowFileAccess\s*=\s*false\b"), re.compile(r"\ballowContentAccess\s*=\s*false\b"))
WEBVIEW_OPENINGS = re.compile(
    r"\baddJavascriptInterface\b|\b(?:allow|setAllow)(?:File|Content|Universal)Access(?:FromFileURLs)?\s*[=(]\s*true\b"
)
WEBVIEW_DEBUGGING = re.compile(r"\bsetWebContentsDebuggingEnabled\s*\((?!\s*false\s*,?\s*\))")
WEBVIEW_ADR = "(docs/adr/0093-in-app-browser-webview.md)"


@rule
def webviews_stay_locked_down() -> list[str]:
    failures = confined(WEBVIEW_CONSTRUCTION, WEBVIEW_OWNERS, f"creates a WebView; only the in-app browsers do {WEBVIEW_ADR}")
    for relative, text in shipped_sources():
        if relative in WEBVIEW_OWNERS and not all(lock.search(text) for lock in WEBVIEW_LOCKS):
            failures.append(f"{relative} must set allowFileAccess and allowContentAccess to false {WEBVIEW_ADR}")
        if WEBVIEW_OPENINGS.search(text):
            failures.append(f"{relative} opens a WebView to a script bridge, files or content providers {WEBVIEW_ADR}")
        if WEBVIEW_DEBUGGING.search(text) and Path(relative).parts[2] != "debug":
            failures.append(f"{relative} enables WebView debugging outside debug builds {WEBVIEW_ADR}")
    return failures


SINGLE_OWNER_BUILDERS: tuple[tuple[re.Pattern[str], dict[str, int | None], str], ...] = (
    (
        re.compile(r"\bExoPlayer\s*\.\s*Builder\s*\("),
        {
            "media-kit/src/main/kotlin/com/theoriacodex/app/viewer/VideoPlaybackInfrastructure.kt": 1,
            "feature-viewer/src/main/kotlin/com/theoriacodex/app/viewer/ScrubPreviewPlayer.kt": 1,
        },
        "builds an ExoPlayer; players come from the player pool's playerBuilder or the scrub preview player "
        "(docs/adr/0119-video-player-tuning.md, docs/adr/0176-viewer-scrub-preview-player.md)",
    ),
    (
        re.compile(r"\bImageLoader\s*\.\s*Builder\s*\("),
        {"app/src/main/java/com/theoriacodex/app/TheoriaApplication.kt": 1},
        "builds an ImageLoader; TheoriaApplication.newImageLoader is the only one "
        "(docs/adr/0183-application-image-loader-and-memory.md)",
    ),
    (
        re.compile(r"\bJobInfo\s*\.\s*Builder\s*\("),
        {"app/src/main/java/com/theoriacodex/app/AppJob.kt": 1},
        "builds a JobInfo; schedule jobs through AppJob.builder so their IDs stay unique (docs/adr/0182-app-job-ids.md)",
    ),
)


@rule
def players_image_loaders_and_jobs_have_one_builder() -> list[str]:
    return [failure for pattern, owners, breach in SINGLE_OWNER_BUILDERS for failure in confined(pattern, owners, breach)]


POST_ROW_WRITE = re.compile(r"\.\s*(?:insertPost|updatePostPayload|deleteOrphanPost)\s*\(")
POST_ROW_WRITERS: dict[str, int | None] = {
    "core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/SharedPosts.kt": 3,
    # Seeds a legacy payload into a throwaway database no Library snapshot reads.
    "app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/ReleaseDataAcceptanceActivity.kt": 1,
}


@rule
def post_rows_are_written_through_shared_posts() -> list[str]:
    return confined(
        POST_ROW_WRITE, POST_ROW_WRITERS,
        "writes post rows past SharedPosts, so the Library snapshot misses the change "
        "(docs/adr/0296-the-library-is-one-incremental-snapshot.md)",
    )


LIKE_ROW_WRITE = re.compile(r"(?:\bdao|codexLikesDao\(\))\s*\.\s*(?:insertLike|updateLikeTags)\s*\(")
LIKE_ROW_WRITERS: dict[str, int | None] = {
    "core-data-android/src/main/kotlin/com/theoriacodex/data/android/room/SharedPosts.kt": 2,
    # Seeds a legacy Like into a throwaway database no Library snapshot reads.
    "app/src/releaseAcceptance/java/com/theoriacodex/app/acceptance/ReleaseDataAcceptanceActivity.kt": 1,
}


@rule
def like_rows_are_written_through_shared_posts() -> list[str]:
    return confined(
        LIKE_ROW_WRITE, LIKE_ROW_WRITERS,
        "writes Like rows past SharedPosts, so a Like can miss its stored post's tags "
        "(docs/adr/0349-like-rows-hold-their-posts-tags.md)",
    )


FEED_COMPUTATION_OVERRIDE = re.compile(r"\bLocalFeedComputationContext\s*(?:\.\s*)?provides")


@rule
def only_tests_replace_the_feed_computation_context() -> list[str]:
    return confined(
        FEED_COMPUTATION_OVERRIDE, {},
        "provides LocalFeedComputationContext; only tests replace it (docs/adr/0106-feed-state-retained-across-viewer.md)",
    )


@rule
def kotlin_backend_threads_stay_unset() -> list[str]:
    properties = [
        (path.relative_to(ROOT).as_posix(), active_properties_text(path.read_text(encoding="utf-8")))
        for path in gradle_files()
        if path.name == "gradle.properties"
    ]
    scripts = [
        (relative, check_comments.strip_comments(text, kotlin=relative.endswith(".kts")))
        for relative, text in build_scripts()
    ]
    return [
        f"{relative} sets -Xbackend-threads; Kotlin's parallel code generation races and fails compiles (AGENTS.md)"
        for relative, stripped in scripts + properties
        if "Xbackend-threads" in stripped
    ]


ROBOLECTRIC_RUNTIME = re.compile(r'^robolectricAndroidAll\s*=\s*"(\d+)-', re.MULTILINE)
ROBOLECTRIC_SDK = re.compile(r"^[ \t\f]*sdk(?:[ \t\f]*[=:][ \t\f]*|[ \t\f]+)(.+)$", re.MULTILINE)
# An API level is its Android release plus 20 from Android 13 (API 33) on, which covers the support window.
ANDROID_RELEASE_TO_API = 20


@rule
def robolectric_runtime_matches_its_sdk() -> list[str]:
    runtime = ROBOLECTRIC_RUNTIME.search(read("gradle/libs.versions.toml"))
    if runtime is None:
        return ["gradle/libs.versions.toml must pin robolectricAndroidAll to an Android release (AGENTS.md)"]
    api = int(runtime.group(1)) + ANDROID_RELEASE_TO_API
    return [
        f"{path.relative_to(ROOT).as_posix()} runs sdk {sdk}, but robolectricAndroidAll is Android {runtime.group(1)} "
        f"(API {api}); Robolectric can only load the runtime Gradle resolved (AGENTS.md)"
        for path in sorted(ROOT.glob("*/src/*/resources/robolectric.properties"))
        for line in ROBOLECTRIC_SDK.findall(active_properties_text(path.read_text(encoding="utf-8")))
        for sdk in (part.strip() for part in line.split(","))
        if sdk != str(api)
    ]


SUPPRESSION = re.compile(r"\bSuppress(?:Warnings)?\s*\(([^)]*)\)")
DETEKT_CONFIG = "config/detekt/detekt.yml"
DETEKT_RULE_SWITCHED_OFF = re.compile(r"^  (\w+):[^\n]*\n(?:(?: {4}[^\n]*)?\n)*? {4}active:\s*false\b", re.MULTILINE)
# Every id shipped code may suppress. Detekt's naming rules are off as a set, which DETEKT_RULE_SWITCHED_OFF cannot
# see, so their ids stay off this list.
ALLOWED_SUPPRESSIONS = {
    # Kotlin compiler and IDE inspections.
    "DEPRECATION",
    "FunctionName",
    "PropertyName",
    "UNCHECKED_CAST",
    "UNUSED_PARAMETER",
    "unused",
    # Detekt rules.
    "IgnoredReturnValue",
    "ImplicitDefaultLocale",
    "StoredJsonUsesDurableJsonRule",
    "SuspendFunSwallowedCancellation",
    "SwallowedException",
}


@rule
def suppressions_name_active_rules() -> list[str]:
    failures = [
        f"{DETEKT_CONFIG} switches {name} off, so remove it from ALLOWED_SUPPRESSIONS in scripts/check_architecture.py "
        "and from every @Suppress"
        for name in DETEKT_RULE_SWITCHED_OFF.findall(read(DETEKT_CONFIG))
        if name in ALLOWED_SUPPRESSIONS
    ]
    for relative, masked in shipped_sources():
        if not SUPPRESSION.search(masked):
            continue
        source = check_comments.strip_comments(read(relative), kotlin=relative.endswith(".kt"))
        for suppression in SUPPRESSION.finditer(source):
            names = [name.strip().strip('"') for name in suppression.group(1).split(",")]
            failures += [
                f"{relative}:{line_of(source, suppression.start())} suppresses {name}, which is not in ALLOWED_SUPPRESSIONS "
                "in scripts/check_architecture.py; add it to the list if its rule is active, or remove it"
                for name in names
                if name and name not in ALLOWED_SUPPRESSIONS
            ]
    return failures


def main() -> int:
    failures = [failure for rule in RULES for failure in rule()]
    for failure in failures:
        print(failure, file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
