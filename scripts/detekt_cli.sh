# Detekt without type resolution, shared by scripts/detekt_changed.sh (the pre-push hook) and scripts/check.sh
# (Verify), so both run the same analysis. Source it from the repository root.

# Production Kotlin in the modules Detekt applies to, test source sets excluded. Usage: detekt_production_source <path>
detekt_production_source() {
  [[ "$1" =~ ^(app|app-logic|core-[a-z-]+|[a-z-]+-kit|feature-[a-z-]+|extension-host)/src/ && ! "$1" =~ /src/[A-Za-z]*[Tt]est[A-Za-z]*/ ]]
}

detekt_cli_classpath=build/detekt-cli/classpath.txt

# Stale when dependency versions, the root build file that declares the CLI's dependencies, or the custom rules
# changed since it was resolved, or a jar it names is gone.
detekt_cli_classpath_stale() {
  [[ -s "$detekt_cli_classpath" && gradle/libs.versions.toml -ot "$detekt_cli_classpath" && build.gradle.kts -ot "$detekt_cli_classpath" ]] || return 0
  [[ -z "$(find detekt-rules/src detekt-rules/build.gradle.kts -newer "$detekt_cli_classpath" -print -quit)" ]] || return 0
  local entry
  while IFS= read -r entry || [[ -n "$entry" ]]; do [[ -e "$entry" ]] || return 0; done < <(tr ':' '\n' < "$detekt_cli_classpath")
  return 1
}

# Analyses the files with the repository's Detekt config. Prints only findings and a one-line summary naming
# <label>; fails on findings. Usage: detekt_light <label> <absolute path>...
detekt_light() {
  local label="$1" out status=0
  shift
  if detekt_cli_classpath_stale; then
    ./gradlew --quiet writeDetektCliClasspath >/dev/null
    touch "$detekt_cli_classpath"
  fi
  out="$("${JAVA_HOME:+$JAVA_HOME/bin/}java" --add-opens java.base/java.lang=ALL-UNNAMED -cp "$(< "$detekt_cli_classpath")" dev.detekt.cli.Main \
    --input "$(IFS=:; echo "$*")" \
    --config config/detekt/detekt.yml \
    --build-upon-default-config \
    --base-path "$PWD" \
    --jvm-target 17 2>&1)" || status=$?
  if (( status == 0 )); then
    echo "Detekt ($label): no findings in $# file(s)."
    return 0
  fi
  # Drop the CLI's own trailer; keep findings and any error output.
  grep -v -e '^$' -e '^Analysis failed' <<< "$out" || true
  echo "Detekt ($label): $(grep -c '^[ew]: ' <<< "$out" || true) finding(s) in $# file(s)."
  return "$status"
}
