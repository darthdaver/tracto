# The runner before the large run Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `tools/gen/generate.py run` ready for the large run of the ISSTA 2027 datasets: Java-file fingerprints,
zstd outputs, a retry pass of the timeouts with doubled limits, a manifest, the order of the repositories, and the
dependencies with their declared licences.

**Architecture:** Small functions added to `generate.py` (stdlib only, as now) and called from `Runner.generate` /
`Runner.process`; a separate `tools/gen/run_order.py` turns the split into the `--repos` file. The datasets the module
writes do not change: after decompression they are byte-identical to an uncompressed run.

**Tech Stack:** Python 3.9+ standard library, the `zstd` command (`/opt/homebrew/bin/zstd`), `unittest`.

**Spec:** `docs/data-collection-issta2027.md` (steps 2, 9 and step 8's check 3; decisions F.1 and F.4 of
`docs/mac-generation.md`).

## Global Constraints

- zstd level 3 (`zstd -3`), applied to every `.json` file of a repository's outputs once its status is `done`.
- Default limits unchanged: oracles 2 h, tokens 12 h; the retry pass doubles them (4 h, 24 h).
- Seed of the order of the fine-tuning repositories: `20261128`.
- Fingerprint of a Java file: sha256 of its text with comments removed (`//`, `/* */`, outside string, char and text
  block literals) and every whitespace character removed; taken right after the clone, before anything writes into
  it; every `*.java` file except those under `target/` or `.git/`.
- Tests: `cd scripts/symbolic-module && python3 -m unittest tools/gen/test_generate.py tools/gen/test_run_order.py`.
- The rules of section 0 of `docs/mac-generation.md`: byte-identical outputs for the same inputs, nothing lost
  silently, no module change.
- Decided by the author on 2026-11-30: record the coordinates and the declared licences of each repository's
  dependencies (third-party content in the contextual information), Task 7.

## Review Focus

- A `.json` output that zstd fails to compress or verify: kept uncompressed, the status says which file and why; the
  status is not `done` with a missing output (Task 2).
- A run stopped during the compression: the repository has no status (run again), never a half-compressed output
  with a `done` status (Task 2).
- A Java string or text block containing `//` or `/*`: not treated as a comment (Task 1).
- A file that is not valid UTF-8: fingerprinted from its bytes decoded with `errors='replace'`, not skipped (Task 1).
- `--retry-timeouts` on a repository whose previous status is not `timeout`: not run again (Task 3).

---

### Task 1: Fingerprints of the Java files

**Files:**
- Modify: `tools/gen/generate.py` (new functions; `Runner.generate` right after the `clone` check)
- Test: `tools/gen/test_generate.py` (new class `FingerprintTest`)

**Interfaces:**
- Produces:
  - `normalize_java(text: str) -> str`
  - `java_fingerprints(repo: str) -> list[tuple[str, str, int]]` — `(relative path, sha256 hex, lines)` sorted by path.
  - `Runner.generate` writes `<run>/fingerprints/<id>.tsv` (header `path\tsha256\tlines`) after a successful clone;
    the status gets `'javaFiles': <count>`.

- [ ] **Step 1: Write the failing tests**

```python
class FingerprintTest(TempDirTest):
    def test_comments_and_whitespace_do_not_count(self):
        self.assertEqual(g.normalize_java('int a = 1; // x\n/* y */ int b;'), g.normalize_java('int a=1;\n\tint b;'))
    def test_literals_keep_their_content(self):
        self.assertIn('"http://x/*y*/"', g.normalize_java('String s = "http://x/*y*/";'))
        self.assertIn("'/'", g.normalize_java("char c = '/'; // c"))
        self.assertIn('//kept', g.normalize_java('String t = """\n  //kept\n  """;'))  # text block kept as is
    def test_files_sorted_target_and_git_left_out(self):
    def test_invalid_utf8_is_fingerprinted(self):
    def test_written_after_the_clone(self):   # Runner.generate with clone mocked to create two files -> tsv with 2 rows
```

- [ ] **Step 2: Run to verify they fail** — Expected: `AttributeError: ... 'normalize_java'`.
- [ ] **Step 3: Implement** (a single left-to-right scan with states code / string / char / text block / line
  comment / block comment; whitespace removed only in code).
- [ ] **Step 4: Run the tests** — Expected: OK.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: a fingerprint of every Java file of a repository`.

### Task 2: zstd outputs

**Files:**
- Modify: `tools/gen/generate.py` (`Runner.process`, after `generate` returned `done`, before the status is written)
- Test: `tools/gen/test_generate.py` (new class `CompressionTest`, skipped when `zstd` is not on the PATH)

**Interfaces:**
- Produces: `compress_outputs(output: str, repo_id: str, log_path: str) -> dict` — `{'files': n, 'bytes': before,
  'compressedBytes': after}` or raises `CompressionError(path, reason)`; each `<output>/<kind>/<id>/**/*.json`
  becomes `*.json.zst` (`zstd -3 -q`, then `zstd -t`, then the `.json` removed).
- `Runner.process`: on `CompressionError` the status is `failed`, reason `compression <path>: <reason>`, outputs
  removed as for any failure; otherwise the status gets `compression`.

- [ ] **Step 1: Write the failing tests**

```python
class CompressionTest(TempDirTest):
    def test_every_json_compressed_and_round_trips(self):   # two kinds, nested folder; zstd -d gives the same bytes
    def test_other_repositories_untouched(self):
    def test_a_failure_keeps_the_file_and_raises(self):    # run_process mocked to exit 1 on `zstd -t`
    def test_status_failed_on_compression_error(self):     # Runner.process -> 'failed', 'compression ...', outputs removed
```

- [ ] **Step 2: Run to verify they fail.**
- [ ] **Step 3: Implement**; `report` sums `compression.compressedBytes`.
- [ ] **Step 4: Run the tests** — Expected: OK.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: the outputs of a repository compressed with zstd once done`.

### Task 3: Retry pass of the timeouts with doubled limits

**Files:**
- Modify: `tools/gen/generate.py` (`main`: option `--retry-timeouts`; `Runner.to_run`; the limits passed to `stage`)
- Test: `tools/gen/test_generate.py`

**Interfaces:**
- Produces: `run --retry-timeouts`: runs only the repositories whose status is `timeout`, with
  `--oracles-timeout` and `--tokens-timeout` doubled; the new status has `'retry': {'previous': <old status>,
  'limits': [o, t]}`.

- [ ] **Step 1: Write the failing tests** — `test_retry_timeouts_selects_timeouts_only` (statuses done, failed,
  timeout, none → only the timeout), `test_retry_timeouts_doubles_the_limits` (`stage` receives 14400 and 86400 with
  the default options), `test_retry_keeps_the_previous_status`.
- [ ] **Step 2: Run to verify they fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the tests** — Expected: OK.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: a retry pass of the timeouts with doubled limits`.

### Task 4: Manifest of a run

**Files:**
- Modify: `tools/gen/generate.py` (`main` of `run`)
- Test: `tools/gen/test_generate.py`

**Interfaces:**
- Produces: `write_manifest(run_dir: str, args, argv: list[str]) -> str` — writes
  `<run>/manifests/<UTC timestamp>.json` at each start of `run` (a run restarted keeps every manifest):
  `argv`, sha256 of the jar, of the configuration and of the `--repos` file, `git rev-parse HEAD` of the repository
  and whether the working tree has changes under `scripts/symbolic-module/src`, the first line of `java -version` of the
  pipeline JDK, of `mvn -version` and of `zstd --version`, `platform.platform()`, `CUTOFF`, the seeds (walk
  `20261127`, order `20261128`), the sha256 of `resources/seart-github-repos-updated.csv` and
  `resources/issta2027-split.csv` when present.

- [ ] **Step 1: Write the failing tests** — `test_manifest_fields` (every key above present, hashes of the given
  files), `test_each_start_writes_a_new_manifest`.
- [ ] **Step 2–4:** fail, implement, pass.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: a manifest at each start of a run`.

### Task 5: Order of the repositories of the run

**Files:**
- Create: `tools/gen/run_order.py`
- Test: `tools/gen/test_run_order.py`

**Interfaces:**
- Consumes: `resources/issta2027-split.csv` (columns of the walk plan, Task 4).
- Produces: `order(rows: list[dict], seed: int = 20261128) -> list[dict]`; CLI `run_order.py --split ... --out
  tmp/gen/issta2027/run-repos.csv` with the columns `id,name,commit,codeLines` that `read_repos` reads.

- [ ] **Step 1: Write the failing tests** — `test_experiment_then_validation_then_fine_tuning`;
  `test_excluded_never_listed`; `test_fine_tuning_round_robin_over_sizes` (the first three fine-tuning rows are one
  small, one medium, one large, each group in its own seeded order); `test_same_input_same_bytes`.
- [ ] **Step 2–4:** fail, implement (experiment and validation sorted by numeric id), pass.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] The order of the repositories of the large run`.

### Task 7: Dependencies and their licences

**Files:**
- Modify: `tools/gen/generate.py` (after the dependency resolution in `Runner.generate`)
- Test: `tools/gen/test_generate.py` (new class `DependencyLicencesTest`)

**Interfaces:**
- Consumes: `<clone>/processed_libs/dependencies.json` (`artifacts`: `groupId`, `artifactId`, `version`,
  `classifier`, `provided`), the POM files of the local Maven repository (`~/.m2/repository/<g as path>/<a>/<v>/<a>-<v>.pom`).
- Produces: `dependency_licences(report: dict, m2: str) -> list[dict]` — one row per artifact: `groupId, artifactId,
  version, classifier, provided, licences` (the `<licenses><license><name>` of the artifact's POM, else of its
  nearest `<parent>` POM that declares one, up to 10 levels; names joined by `;`, sorted; empty when none is found),
  `licenceSource` (`pom`, `parent <g>:<a>:<v>`, `not found`); `Runner.generate` writes `<run>/dependencies/<id>.tsv`
  (rows sorted by coordinates) and puts the counts (`artifacts`, `with licence`, `not found`) in the status.

- [ ] **Step 1: Write the failing tests** — `test_licence_of_the_pom`, `test_licence_inherited_from_the_parent`
  (two levels), `test_no_licence_found`, `test_missing_pom_is_not_found_not_an_error`, `test_rows_sorted`.
- [ ] **Step 2–4:** fail, implement (`xml.etree`, namespaces stripped), pass.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: the dependencies of each repository and their declared licences`.

### Task 6: End-to-end check against phase C

- [ ] **Step 1:** `python3 tools/gen/generate.py run tmp/gen/runner-check --jar tmp/gen/ref9.jar --repos
  tmp/gen/e2e-repos.csv -j 3 --xmx 12g` (steve, uuid, ffmpeg).
- [ ] **Step 2:** decompress the outputs into a scratch folder and compare them with `tmp/gen/e2e/output` using the
  scratchpad `compare_runs.py` (the folder of the clone replaced by `<repo>`): every file identical. Check the
  fingerprints files (one row per Java file of the clone) and the manifest by hand.
- [ ] **Step 3:** row in `docs/resume.md`; numbers (compression ratio) in `docs/issta2027-dataset-numbers.md`
  section 8; commit, message `[SYMBOLIC MODULE] Runner checked end to end: outputs identical to phase C once
  decompressed`.

---

## Addendum (2026-12-01): Maven Central's rate limit

Maven Central refused our downloads with 429 Too Many Requests on 2026-11-30 (17:00). Decided by the author on
2026-12-01: the tools download what goes to Central from its copy on Google Cloud Storage (`tools/maven-settings.xml`,
mirror id `central`, EU bucket), and every file the copy gave is checked against the checksum Central publishes for it
("option 2 with the fingerprint check"). Done for the walk in 7c75c3e4 (`walk_build.settings_args()`,
`settings_record()`, `NETWORK_ERRORS` extended, `MIRROR_NOT_FOUND`); the inventory of `~/.m2` before the copy:
`tmp/gen/issta2027/m2-before-copy.tsv` (`verify_m2.py inventory`, 79,452 files, sha256 21293d42…).

Global constraints of Tasks 8–9:
- Same settings rule as the walk: `-s <tools/maven-settings.xml>` on every Maven call; `$TRACTO_MAVEN_SETTINGS`
  replaces the path, empty means no `-s` (Maven Central itself).
- Network failure (case ignored): a line with one of `Could not transfer artifact`, `Could not transfer metadata`,
  `Too Many Requests`, `status code: 429|502|503|504`, `Connection reset`, `Connect timed out`, `Read timed out`,
  `UnknownHostException`; or a line that names `storage-download.googleapis.com` and says `not found` / `could not
  find`, unless the artifact of that line has the classifier `sources` or `javadoc` (`g:a:jar:sources:v`: many
  artifacts publish none, a normal absence).
- HTTP requests name the client `tracto-dataset-generation` and nothing else that identifies anyone.
- Nothing is lost silently: a repository whose dependencies met a network failure is never `done` with fewer
  dependencies unless the operator asked for it (`--accept-incomplete-deps`), and then its status says so.

### Task 8: The resolver and the runner with the copy and network failures

**Files:**
- Modify: `tools/deps/resolve_maven.py` (`maven()`; the report; the cache write in `run()`)
- Modify: `tools/gen/generate.py` (`Runner.generate` after the dependencies; `write_manifest`; option
  `--accept-incomplete-deps`; docstring)
- Modify: `tools/gen/walk_build.py` (`_network_failure` uses the resolver's function, one definition)
- Test: `tools/deps/test_resolve_maven.py`, `tools/gen/test_generate.py`, `tools/gen/test_walk_build.py`

**Interfaces:**
- Produces:
  - `resolve_maven.settings_args() -> list[str]`, `resolve_maven.MAVEN_SETTINGS` (absolute path of
    `tools/maven-settings.xml`); `maven()` puts `settings_args()` right after `-B -ntp`.
  - `resolve_maven.network_lines(text: str) -> list[str]` — the lines of a Maven output that show a network failure
    (the rule above), in order, stripped.
  - The report (`dependencies.json`) gets `networkErrors`: the first 20 such lines of `maven.log` of this resolution
    (`[]` when none, also for a cached resolution); a resolution with network lines is not written to the cache.
  - `walk_build._network_failure` = `bool(resolve_maven.network_lines(text))` (walk_build imports resolve_maven
    from `tools/deps`); its tests keep passing, plus a `sources` not-found line is not a network failure.
  - `Runner.generate`: when the report has `networkErrors`, the status is `failed`, reason `dependencies network`,
    the lines in `deps.networkErrors`, no stage runs, outputs removed as for any failure (so `--retry-failed` runs it
    again). With `--accept-incomplete-deps` the generation goes on and `deps.networkErrors` stays in the status.
  - `write_manifest` adds `mavenSettings`: `{'path', 'sha256'}` or `None` (empty `$TRACTO_MAVEN_SETTINGS`).

- [ ] **Step 1: Write the failing tests** — `test_settings_args` (default, empty, other path),
  `test_network_lines` (each pattern of the rule; a `sources`/`javadoc` not-found on the copy is not one; a
  `Downloaded from central: https://maven-central-eu.storage-download…` line is not one),
  `test_network_resolution_not_cached` (maven mocked to write a 429 line: no file in `resolutions/`, report
  `networkErrors` non-empty), `test_clean_resolution_cached`; in test_generate
  `test_dependencies_network_fails_the_repository`, `test_accept_network_deps_goes_on`, `test_manifest_maven_settings`.
- [ ] **Step 2: Run to verify they fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `python3 -m unittest tools/deps/test_resolve_maven.py tools/gen/test_generate.py
  tools/gen/test_walk_build.py tools/gen/test_walk.py` — Expected: OK.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: dependencies through the copy of Maven Central; a network
  failure of the dependencies fails the repository (retried), never cached`.

### Task 9: The check of the copy against Maven Central

**Files:**
- Modify: `tools/gen/verify_m2.py` (subcommand `check`), `tools/gen/test_verify_m2.py`

**Interfaces:**
- Consumes: `read_inventory(path)`, `inventory(m2)` (7c75c3e4).
- Produces: `candidates(m2: str, before: dict) -> list[str]` — the relative paths to check, sorted: every file of `m2`
  now that is not a checksum (`.sha1 .md5 .sha256 .sha512 .asc`), not `maven-metadata*`, not `_remote.repositories`,
  not `*.lastUpdated`, not `resolver-status.properties`, whose folder's `_remote.repositories` records it from
  `central` or `google-central` (the trial of 2026-12-01), and that is absent from `before`, has another sha1, or is
  recorded from `google-central`.
  `check(m2, before_path, results_path, fetch, per_second=1.0, limit=None) -> dict` — for each candidate not already
  in `results_path` (append-only TSV `path\tlocalSha1\tcentralSha1\tverdict`, header once; resumable): GET
  `https://repo.maven.apache.org/maven2/<path>.sha1`; its first whitespace-separated token, lower case, against the
  sha1 of the local file → verdict `same` / `different`; a 404 → GET the file itself and compare its sha1 (`same` /
  `different`), a 404 again → `not on Central`; any other status → `error <code>` (written, checked again by
  `--again-errors`); a 429 → stop at once (nothing written for that path), return with `stopped: 429`. `fetch(url) ->
  (status: int, body: bytes)` is injected (tests: a fake; CLI: urllib with the client name above, 60 s timeout, an
  exception → status 0). At most `per_second` requests per second. Returns the counts per verdict.
  CLI: `check --m2 DIR --before FILE --results FILE [--per-second 1] [--limit N] [--again-errors]`; exit 3 on 429.
- Also `missing(m2, before) -> list[str]`: the `*.lastUpdated` files new since `before` whose
  `…storage-download.googleapis.com…/.error=` entry is empty (the copy said not found), as artifact paths; `check`
  asks Central for each (GET) and writes verdict `missing on the copy, on Central` (sha1 of Central's file in
  `centralSha1`) or `missing on both`.

- [ ] **Step 1: Write the failing tests** — `test_candidates` (new, changed, unchanged, checksum/metadata files,
  another repository id, `google-central`), `test_same_and_different`, `test_sha1_file_with_file_name`,
  `test_no_checksum_then_file`, `test_not_on_central`, `test_stops_at_429_and_resumes`, `test_errors_checked_again`,
  `test_pace` (a fake clock: N requests take ≥ (N-1)/per_second), `test_missing_on_the_copy`.
- [ ] **Step 2–4:** fail, implement, pass (`python3 -m unittest tools/gen/test_verify_m2.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] verify_m2 check: every file the copy of Maven Central gave,
  against Central's checksum`.

---

## Addendum (2026-12-03): the copy first, Central for what it lacks; git without background maintenance

Decided by the author on 2026-12-03: Maven asks the copy first and Maven Central only for the files the copy does not
give ("use the Google copy as first option, and when an error occurs rely on the Maven Central repository to download
the files that failed"). Verified on Maven 3.9.4 with two local fake repositories (scratchpad harness
`copy-first-test/fake_repo.py`, nothing sent outside):
- Order: the copy (settings profile repository `google-central`), then the project's own repositories, then `central`.
  A file the copy answers 404 **or 429** for is asked from Central; one request per file, Maven does not retry.
- With a working copy, Central receives only the files the copy lacks and the `maven-metadata.xml` lists (Maven asks
  every repository for those: version ranges, snapshots, plugins without a version).
- Files already in `~/.m2` recorded from `central` are reused, not downloaded again.
- Copy 429 + Central 404: the error is `Could not transfer artifact … from/to google-central (…): status code: 429`;
  copy 404 + Central 429: `Could not transfer artifact … from/to central (…): status code: 429` — both network
  failures under the rule. Copy 404 + Central 404: `Could not find artifact g:a:jar:v in google-central (<copy url>)` —
  a real absence (Central was asked too), so the clause of the rule that made a not-found on the copy a network
  failure goes.

The walk's 8 `clone` refusals: 4 failed in the DNS outage (`Could not resolve host: github.com`), 4 with
`fatal: shallow file has changed since we read it` (erupts/erupt, labsai/eddi, inception-project/inception,
arcadedata/arcadedb). Root cause, reproduced on erupts/erupt with `walk_git._fetch`: after each fetch, git 2.54 starts
`git maintenance run --auto --detach` (`git repack -d -l --cruft --write-midx`) in the background; it rewrites the
shallow file while the walk's next `--deepen` fetch runs (2 failures in 2 runs, at different deepenings). With
`maintenance.auto=false`: 3 successes in 3 runs, the same history (3,215 commits). The fetches that succeeded in the
walk are not affected: the walk checks HEAD and that no shallow commit is after T.

Global constraints of Tasks 10–11:
- Network failure (case ignored): a line with one of `Could not transfer artifact`, `Could not transfer metadata`,
  `Too Many Requests`, `status code: 429|502|503|504`, `Connection reset`, `Connect timed out`, `Read timed out`,
  `UnknownHostException`. Nothing else (no clause on `storage-download.googleapis.com` any more).
- Same settings rule as before: `-s <tools/maven-settings.xml>` on every Maven call; `$TRACTO_MAVEN_SETTINGS` replaces
  the path, empty means no `-s` (Maven Central only).
- Every git command of the tools that writes into a repository (`fetch`) runs with `-c maintenance.auto=false`.
- Nothing else changes: same flags, same outputs.

### Task 10: The copy first, Central for the files it lacks

**Files:**
- Modify: `tools/maven-settings.xml` — no `<mirrors>`; one profile `copy-first`, active through `<activeProfiles>`,
  with a `<repository>` and a `<pluginRepository>` id `google-central`, URL
  `https://maven-central-eu.storage-download.googleapis.com/maven2/`, releases enabled, snapshots disabled. Header
  comment: why (the 429 of 2026-11-30), the order (copy, the project's repositories, Central), what Central still
  receives, `$TRACTO_MAVEN_SETTINGS`, `verify_m2.py`.
- Modify: `tools/deps/resolve_maven.py` (`network_lines` without the copy-not-found clause; docstrings),
  `tools/gen/walk_build.py` (drop `MIRROR_NOT_FOUND` or any copy-not-found leftover if unused), docstrings of
  `tools/gen/walk.py` and `tools/gen/generate.py` that say "through its copy".
- Modify: `docs/issta2027-dataset-numbers.md` (the paragraph "Libraries from a copy of Maven Central": the copy first,
  Central for what it lacks, from 2026-12-03; before that the copy alone).
- Test: `tools/deps/test_resolve_maven.py`, `tools/gen/test_walk_build.py`; new `tools/gen/test_maven_settings.py`.

**Interfaces:**
- Consumes: `resolve_maven.network_lines(text) -> list[str]`, `settings_args()`, `settings_record()` (Task 8).
- Produces: the same functions; `network_lines` follows the rule above.

- [ ] **Step 1: Write the failing tests** — in test_resolve_maven / test_walk_build: `Could not find artifact
  com.example:absent:jar:9.9 in google-central (https://maven-central-eu.storage-download.googleapis.com/maven2/)` is
  not a network line; `Could not transfer artifact g:a:pom:1 from/to central (https://repo.maven.apache.org/maven2):
  status code: 429, reason phrase: Too Many Requests (429)` and the same `from/to google-central` are. In
  test_maven_settings: `test_settings_copy_first` (parse the XML: no mirror; the active profile lists `google-central`
  with the EU URL as first repository and plugin repository, snapshots disabled); `test_maven_copy_first` (real Maven
  against two local fake repositories on 127.0.0.1, skipped when `mvn` or a JDK 21 is missing or the environment
  variable `TRACTO_MAVEN_IT` is not `1`): copy 404 → the file comes from Central; copy 429 → from Central; healthy
  copy → Central gets only `maven-metadata.xml` requests for a version-range dependency; both 404 → Maven fails and
  `network_lines` of its output is empty; copy 404 + Central 429 → `network_lines` non-empty. The test points the
  settings' URLs at the fake servers (a copy of the settings file with the URL replaced, and a mirror of `central`
  to the second server), a scratch `-Dmaven.repo.local`, files served from a temporary folder it fills.
- [ ] **Step 2: Run to verify they fail.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `python3 -m unittest tools/deps/test_resolve_maven.py tools/gen/test_walk_build.py
  tools/gen/test_generate.py tools/gen/test_walk.py tools/gen/test_verify_m2.py tools/gen/test_maven_settings.py`,
  and once `TRACTO_MAVEN_IT=1 python3 -m unittest tools/gen/test_maven_settings.py` — Expected: OK.
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Maven: the copy of Central first, Central for the files it lacks;
  a not-found on the copy is no longer a network failure`.

### Task 11: git fetches without background maintenance

**Files:**
- Modify: `tools/gen/walk_git.py` (`_fetch`: every git command it runs gets `-c maintenance.auto=false` right after
  `git`; docstring: the cause above, in two sentences), `tools/gen/generate.py` (the clone's `git fetch --depth 1`)
- Test: `tools/gen/test_walk_git.py`, `tools/gen/test_generate.py`

- [ ] **Step 1: Write the failing tests** — `test_fetch_without_maintenance` (a fake `generate.run_process` records the
  commands of `_fetch`: every `git` command has `-c maintenance.auto=false` right after `git`); the same for the
  clone's fetch in test_generate.
- [ ] **Step 2–4:** fail, implement, pass (`python3 -m unittest tools/gen/test_walk_git.py tools/gen/test_generate.py
  tools/gen/test_walk.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] git fetches without background maintenance (it rewrote the
  shallow file during the walk's deepening)`.

After both: the walk retries the 24 `clone` and `does not build with any JDK (network)` refusals with
`--limit` equal to their exact number (rdf4j, #241 of the large group, comes after them and must not start).

### Task 12: Unreachable repositories that a project declares do not fail a complete resolution

Found on 2026-12-03 while the walk retried: `resolve_maven.py` on joserodpt/realscoreboard (an eligible project of the
walk) gives `status ok` (74 artifacts, 0 failed, 0 unresolvable) and 20 network lines, all of the form
`[WARNING] Could not transfer metadata com.sk89q.worldguard:worldguard-legacy:7.0.0-SNAPSHOT/maven-metadata.xml from/to
devmart-other (https://nexuslite.gcnt.net/repos/other/): status code: 500, …` (a repository the project declares,
answering 500 for the metadata of a snapshot): Task 8's rule fails it as `dependencies network`, and a retry cannot
help. In the walk, 6 of the 222 projects that built had such lines for repositories they declare (CodeMC,
devmart-other, nexus-releases, greengrass-common, maven-default-http-blocker, camunda-nexus, myrobotlab).

Rule (it keeps "never `done` with fewer dependencies for a reason that passes"): a repository fails with `dependencies
network` when its report has network lines **and** either the resolution is not `ok` (`partial`/`failed`: something
may be missing), or at least one network line is a **Central line**: a line naming the repository id `central` or
`google-central` (`from/to central (`, `from/to google-central (`), or the host `repo.maven.apache.org`,
`repo1.maven.org` or `storage-download.googleapis.com`, or naming no repository at all (no `from/to <id> (` and no
`http(s)://` URL: e.g. `Connection reset`, `UnknownHostException`) — such a line may stand for a sources jar that
failed for a reason that passes. Otherwise (resolution `ok`, every network line names another repository) the
generation goes on and the status keeps the evidence. `mavenTimeouts` unchanged. A resolution with network lines is
still never cached. `walk_build` is unchanged (the walk keeps its rule).

**Files:**
- Modify: `tools/deps/resolve_maven.py` (new `central_lines(lines: list[str]) -> list[str]`; the report gets
  `centralNetworkErrors`: the first 20 Central lines among **all** the network lines of this resolution's maven.log, not
  only the first 20; docstring), `tools/gen/generate.py` (`Runner.generate`: the decision above; with no report (the
  resolver killed) the resolution counts as not `ok`; the status gets `deps.centralNetworkErrors` and, when the
  generation goes on despite network lines, `deps.otherRepositoriesUnreachable: true`; docstring)
- Test: `tools/deps/test_resolve_maven.py`, `tools/gen/test_generate.py`

**Interfaces:**
- Consumes: `resolve_maven.network_lines(text)` (unchanged), the report fields `status`, `networkErrors`,
  `mavenTimeouts`.
- Produces: `resolve_maven.central_lines(lines) -> list[str]` (in order); report `centralNetworkErrors`;
  status `deps.centralNetworkErrors`, `deps.otherRepositoriesUnreachable`.

- [ ] **Step 1: Write the failing tests** — `test_central_lines` (each case: `from/to central (`, `from/to
  google-central (`, a line with `https://repo.maven.apache.org/…`, `https://repo1.maven.org/…`,
  `https://maven-central-eu.storage-download.googleapis.com/…`, `Connection reset` alone: Central lines; the
  realscoreboard line above, a `failed to transfer from https://nexuslite.gcnt.net/repos/other/ during a previous
  attempt … from/to devmart-other (…)` line, `from/to maven-default-http-blocker (http://0.0.0.0/)`, `from/to
  maven.yugabyte.repo (s3://repository.yugabyte.com/maven)`: not); `test_central_errors_over_all_lines` (25 network
  lines, the first 21 of other repositories, the 22nd `from/to google-central (…): status code: 429`: the report's
  `centralNetworkErrors` has it). In test_generate: `test_other_repository_lines_ok_resolution_goes_on` (status ok, only
  realscoreboard-like lines: the stages run, `deps.otherRepositoriesUnreachable` true, `deps.networkErrors` kept),
  `test_other_repository_lines_partial_fails` (status partial: failed `dependencies network`),
  `test_central_line_ok_resolution_fails` (status ok + one `from/to google-central` 429 line: failed),
  `test_no_report_counts_as_not_ok` (no dependencies.json, maven.log with only other-repository lines: failed).
- [ ] **Step 2–4:** fail, implement, pass (`python3 -m unittest tools/deps/test_resolve_maven.py
  tools/gen/test_generate.py tools/gen/test_walk_build.py tools/gen/test_walk.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: unreachable repositories a project declares do not fail a
  complete resolution; Central lines and incomplete resolutions still do`.

## Addendum (2026-12-03, evening): test selectors too long for the command line; re-evaluation with the stored mining

Found when the retry of 2026-12-03 ended: labsai/eddi (3267717, large #108) was refused with `fewer than 10 oracles in
new tests that pass (0)`, but its test run lasted 0.5 s: `mvn: line 195: …/bin/java: Argument list too long`. The
walk passes the new test methods as `-Dtest=Class#m1+m2,…` (`walk_build._test_selector`); `mvn` passes its arguments
twice (argv and the exported `MAVEN_CMD_LINE_ARGS`, bin/mvn:192-195), against `ARG_MAX` 1,048,576 bytes on macOS. In
every walk log, exactly 2 projects: labsai/eddi (24,006 targets, selector 986,986 bytes) and equinor/neqsim (4130444,
large #44, 11,891 targets, 609,789 bytes; refused on 2026-12-02 the same way). Both Jupiter. The largest selector
that ran is 390,656 bytes (atmosphere/atmosphere). The runner (generate.py) passes no test selector: not affected.

Checked on Maven 3.9.4 (scratchpad `mvnconfig-test`, `longsel`): `.mvn/maven.config` is read one argument per line,
spaces kept (`help:evaluate -Dexpression=test` prints the line as written); a 1,188,015-byte `-Dtest=` line there,
with Surefire 3.2.5 and JUnit Jupiter 5.10.2, runs exactly the two selected methods of the class (a third, failing,
is not run); the same selector on the command line fails with `argument list too long`. No parent folder of the walk's
clones has a `.mvn` folder.

Decided by the author on 2026-12-03 ("I follow your recommendation"): fix, then evaluate the two again with their
stored mining (deterministic; neqsim's mining took 47,876 s, eddi's 10,154 s), not mined again.

Global constraints of Tasks 13–14:
- A selector up to `SELECTOR_IN_CONFIG = 400_000` bytes (UTF-8) stays on the command line exactly as today: the
  commands of every project evaluated so far are unchanged.
- Nothing else changes: same flags, same reports, same evaluation record fields (no new field in evaluations.jsonl).
- `walk.py run --retest` never mines; a retested record equals a full evaluation's apart from `passed`, the build and
  test measures and `seconds`.

### Task 13: A test selector too long for the command line goes through `.mvn/maven.config`

**Files:**
- Modify: `tools/gen/walk_build.py` (`SELECTOR_IN_CONFIG = 400_000` with a comment: the cause above in two sentences;
  `build_and_test`: when the selector is longer, the test command has no `-Dtest=` argument and the line
  `-Dtest=<selector>` is written into `<repo>/.mvn/maven.config` for that run only: an existing file is kept and the
  line appended, after a `\n` when the file does not end with one; after the run, in a `finally`, the file is restored
  byte for byte, or removed together with `.mvn` when the walk created them; before the command the log gets the line
  `# .mvn/maven.config: -Dtest=<selector>`; docstring)
- Test: `tools/gen/test_walk_build.py`

- [ ] **Step 1: Write the failing tests** — `test_long_selector_in_maven_config` (`SELECTOR_IN_CONFIG` patched to 10;
  a fake `run_process` records the test command and reads `<repo>/.mvn/maven.config` while it runs: no argument starts
  with `-Dtest=`, the file is exactly `-Dtest=c.BarTest$Inner#d,c.FooTest#a+b\n`, the other arguments are those of
  `test_commands` in the same order; afterwards `<repo>/.mvn` does not exist; the log has the `# .mvn/maven.config:`
  line); `test_long_selector_keeps_existing_config` (an existing `.mvn/maven.config` `-T 1C` without a final newline:
  during the run `-T 1C\n-Dtest=…\n`, afterwards `-T 1C` byte for byte, also when the fake `run_process` raises for the
  test command); `test_commands` unchanged and passing; `test_maven_reads_selector_from_config` (real Maven, skipped
  unless `TRACTO_MAVEN_IT=1` and mvn and JDK 21 exist, like `test_maven_settings.py`): a scratch project with one
  Jupiter class of three methods (`one`, `two` pass, `notSelected` fails), Surefire 3.2.5, JUnit Jupiter 5.10.2,
  `build_and_test` with targets `one`, `two` and 12,000 more of absent classes (a selector over 1,000,000 bytes):
  results `one` and `two` passed, `notSelected` absent from the reports.
- [ ] **Step 2–4:** fail, implement, pass (`../../.venv/bin/python -m unittest tools/gen/test_walk_build.py
  tools/gen/test_walk.py`, and once with `TRACTO_MAVEN_IT=1`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Walk: a test selector too long for the command line goes through
  .mvn/maven.config (Argument list too long refused eddi and neqsim)`.

### Task 14: `walk.py run --retest IDS`: evaluated again with the stored mining

**Files:**
- Modify: `tools/gen/walk.py` (option `--retest IDS`, comma-separated ids; `run(..., retest=())`; `_retry(path,
  prefixes, ids=())` removes the records whose reason starts with a prefix **or** whose id is in `ids`, one backup
  for both; before anything is removed, every id of `--retest` must have a record whose `new_oracles` is not None
  (mined and counted), else `ValueError` naming the ids and nothing changes; `stored_mining(record) ->
  walk_git.Mined` rebuilds `Mined` from a record (`Target` fields from each target without `passed`; the tuple
  fields as tuples); `evaluate(repo, work, logs, mined=None)` and `_evaluate(..., mined=None)`: with `mined`, the same
  fetch at the pinned commit and `multiModule`, `walk_git.mine` not called, the rest unchanged; runs.json gets
  `retest` (the ids sorted by number; `[]` without the option); one log line `walk: --retest: <n> evaluations
  evaluated again with their stored mining (<ids>)`; module documentation: the option, and that `seconds` is then the
  time of the fetch, build and test run only)
- Test: `tools/gen/test_walk.py`

**Interfaces:**
- Consumes: `walk_git.Mined`, `walk_git.Target`, `walk_build.build_and_test` (Task 13).
- Produces: `walk.stored_mining(record) -> walk_git.Mined`; `walk.run(..., retest=())`; CLI `--retest`.

- [ ] **Step 1: Write the failing tests** — `test_retest` (FakeProjects: a first walk where the builds of two
  projects report no passing target (a new failure kind `nopass`); `--retest` of those two with a FakeProjects whose
  `mine` fails the test when called for them: `fetched` has their commits, the other lines of evaluations.jsonl
  unchanged and first, the backup equals the file before, runs.json `retest` sorted by number and `retried` the two;
  each retested record equals the record of a clean walk of the same projects apart from `seconds`; split and targets
  CSV equal to the clean walk's); `test_retest_refuses_unmined` (a `clone` refusal or an unknown id: `ValueError`, the
  evaluations file byte for byte as before, no backup); `test_stored_mining_round_trip` (`stored_mining` of a record
  made by `evaluate` gives a `Mined` equal to the one `mine` returned); `test_retest_option` (`--retest
  3267717,,4130444 ` → `retest=['3267717', '4130444']`; without it `[]`).
- [ ] **Step 2–4:** fail, implement, pass (`../../.venv/bin/python -m unittest tools/gen/test_walk.py
  tools/gen/test_walk_build.py tools/gen/test_walk_git.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Walk: run --retest evaluates projects again with their stored
  mining`.

After both: `walk.py run --dir tmp/gen/issta2027/walk -j 2 --limit 2 --retest 4130444,3267717` (the walk's start
empties `walk/work`; rdf4j, #241, is the only other candidate not evaluated and must not start).

## Addendum (2026-12-04): the run on an empty local Maven repository, clones with a neutral git configuration

Found on 2026-12-04 by the check of `~/.m2` against Maven Central (`verify_m2.py check`, stopped by hand at 9,039 of
64,748 candidates): 9,006 files as on Central, 9 missing on both, 1 without an answer, **23 different** — none a wrong
file of the copy. 17 `.pom` files have the bytes of a repository the project declares (`openmrs-repo`,
`adobe-public-releases`: the `<repositories>` or `<developers>` sections absent) although recorded for `central` too
(downloaded on 2026-12-01, when the copy was a mirror in the place of Central, after the project's repositories).
6 bucket4j 8.23.0 jars and the hutool-all 5.8.48 sources jar were overwritten by the selection walk: it builds each
project with `mvn clean install`, which writes the project's own artifacts into `~/.m2` under their coordinates.
`~/.m2/repository` (63 GB, 67,166 version folders) has 3,486 folders with such a local install (8,534 files, 1,804
of them not SNAPSHOT), 29 of them where a file recorded from Central sits next to one. A locally installed artifact
is visible to every Maven call: a project of the large run that depends on one of those versions would get our build
instead of the published library, so the datasets would depend on the history of this machine. (The resolver leaves
the modules of the repository itself out — their sources are in the clone — and the runner never installs.)

Also found: the user's git configuration has the git-lfs filters (`filter.lfs.smudge`, `required=true`): a clone of a
repository with LFS files downloads them at checkout, or fails when the LFS server refuses, and a machine without
git-lfs gets the pointer files — the clone depends on the machine's git configuration.

Decided by the author on 2026-12-04 ("Empty everything that can poison the generation and the replicability"): the
large run starts from an empty local Maven repository of its own, and nothing of the machine's configuration that can
change an output is left in.

Global constraints of Task 15:
- Without `$TRACTO_MAVEN_LOCAL_REPO` every Maven command is exactly as before (no `-Dmaven.repo.local`), and the
  licences are read from `~/.m2/repository`.
- Nothing else changes: same flags, same reports and outputs; the status fields are unchanged; the manifest gets one
  new field.
- The walk (`walk_build.py`) is not changed.

### Task 15: The local Maven repository of a run; clones that ignore the machine's git configuration

**Files:**
- Modify: `tools/deps/resolve_maven.py` (`local_repository() -> str`: the absolute path of `$TRACTO_MAVEN_LOCAL_REPO`
  when set and not empty, else of `~/.m2/repository`; `local_repository_args() -> list[str]`: `[]` when the variable
  is unset or empty, else `['-Dmaven.repo.local=<absolute path>']`; `maven()` adds them right after the settings
  arguments; module documentation)
- Modify: `tools/gen/generate.py` (`Runner`: `self.m2 = resolve_maven.local_repository()`, created with
  `os.makedirs(..., exist_ok=True)` at the start of a run when the variable is set; the resolver process gets
  `TRACTO_MAVEN_LOCAL_REPO` absolute in its environment when it is set, as it gets the settings path; the manifest gets
  `mavenLocalRepository` (the absolute path, also for the default); `clone`: the environment of its git commands also
  has `GIT_CONFIG_GLOBAL=os.devnull` and `GIT_CONFIG_NOSYSTEM='1'`; docstring: the variable, and that the clones
  ignore the user's and the system's git configuration — LFS files stay pointer files)
- Modify: `docs/mac-generation.md` (G.3: `export TRACTO_MAVEN_LOCAL_REPO=$M/tmp/gen/issta2027/m2` among the variables
  of the run, a new empty folder, why in two sentences; the check of the copy at the end is on that folder with an
  inventory of the empty folder), `docs/issta2027-dataset-numbers.md` (the paragraph "Libraries from a copy of Maven
  Central": replace `**(to fill: N files, all identical)**` by the result above in two sentences and the decision;
  the runner line of section 8: the empty local repository and the neutral git configuration)
- Test: `tools/deps/test_resolve_maven.py`, `tools/gen/test_generate.py`

**Interfaces:**
- Consumes: `resolve_maven.maven(arguments, cwd, log_path, traces=True)`, `settings_args()`; `generate.clone`.
- Produces: `resolve_maven.local_repository()`, `resolve_maven.local_repository_args()`; manifest
  `mavenLocalRepository`.

- [ ] **Step 1: Write the failing tests** — test_resolve_maven: `test_local_repository` (variable unset or empty:
  `local_repository()` is `os.path.expanduser('~/.m2/repository')`, `local_repository_args()` is `[]`, and the command
  `maven()` runs has no argument starting with `-Dmaven.repo.local`; set to a relative path `repo/m2`: the absolute
  path of it, `['-Dmaven.repo.local=<that>']`, and the command has it right after the `-s <settings>` pair — with
  `$TRACTO_MAVEN_SETTINGS` empty, right after `-ntp`). test_generate: `test_local_repository_of_a_run` (variable set
  to a folder that does not exist: the run creates it, the resolver's environment has it absolute, the manifest's
  `mavenLocalRepository` is it, and the licences of a dependency are read from a pom placed in it, not from
  `~/.m2`); `test_default_local_repository` (unset: the manifest has the expanded `~/.m2/repository`, the resolver's
  environment has no `TRACTO_MAVEN_LOCAL_REPO`); `test_clone_ignores_the_git_configuration` (a real `git` clone of a
  local repository whose `.gitattributes` gives `*.txt filter=upper`, with `HOME` set to a temporary folder whose
  `.gitconfig` defines `filter.upper.smudge` as `tr a-z A-Z`: the file checked out by `clone` has the committed
  lowercase bytes; and the environment the git commands get has `GIT_CONFIG_GLOBAL` = `os.devnull`,
  `GIT_CONFIG_NOSYSTEM` = `1`, `GIT_TERMINAL_PROMPT` = `0`).
- [ ] **Step 2–4:** fail, implement, pass (`../../.venv/bin/python -m unittest tools/deps/test_resolve_maven.py
  tools/gen/test_generate.py tools/gen/test_walk_build.py tools/gen/test_walk.py tools/gen/test_verify_m2.py
  tools/gen/test_maven_settings.py tools/gen/test_run_order.py`, and once `TRACTO_MAVEN_IT=1 … tools/gen/test_maven_settings.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Runner: a local Maven repository of the run
  ($TRACTO_MAVEN_LOCAL_REPO); clones ignore the machine's git configuration`.

After it: the worktree of the run moves to the new commit; steve, uuid and ffmpeg are generated from the worktree with
an empty local repository and an empty dependency cache and compared with `tmp/gen/ref9` (same bytes once
decompressed, as in Task 6), with `~/.m2/repository` unchanged by the run; then the large run, on another empty
folder.

---

## Addendum (2026-12-04, afternoon): a project that declares a repository id twice

Found by the look at the large run, 2.5 hours after its start. `jzy3d/jzy3d-api` (id 227600, an experiment project)
ended `done` with 588 datapoints and **none of its 27 dependencies**: `deps.status` `partial`, `counts.artifacts` 0,
`counts.failed` 27, no network line, the resolver done in 5 seconds.

Root cause (in `work/227600/processed_libs/maven.log`): Maven refused every POM the resolver wrote,
`'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 vs
https://repo1.maven.org/maven2`. One module of the project (`jzy3d-core/jzy3d-core/pom.xml`) declares a repository
with the id `central` and the URL `https://repo1.maven.org/maven2`; in its effective POM it replaces the `central` of
Maven's super POM, in the other modules `central` is `https://repo.maven.apache.org/maven2`.
`external_dependencies` collects the repositories of all the modules by URL, so the POM of the resolver had two
repositories with the id `central`, which Maven does not accept. Every Maven call of the resolution failed before any
download, the resolver took it for 27 dependencies that exist nowhere (`partial`), cached that resolution, and the
runner generated the project without them (a `partial` without a network line is a `done` by design: a dependency
that no longer exists anywhere is a fact of the project). The same happens to any project in which two modules give
the same repository id two URLs.

Decisions (mine, to be confirmed by the author with the report of the incident):
- The POM of the resolver gets unique repository ids; nothing changes for a project without a repeated id (the POM
  written for it has the same bytes as before, so its resolution and its datapoints are the same).
- A POM of the resolver that Maven refuses is a fault of the tool, never a fact of the project: the resolution is
  `failed` with an error that says so, is not cached, and the runner fails the repository (`dependencies resolver`)
  instead of generating it without its dependencies, with or without `--accept-incomplete-deps`.
- A cached resolution that is not `ok` and was written before this fix is not reused (it may be a product of the
  fault); the `ok` ones are (the fault cannot give an `ok`).
- The large run goes on from its worktree at 483edd66, untouched. How the affected repositories are generated again
  (a pass at the end from a worktree at the fixed commit, or a new start of the whole run) is the author's decision;
  the option of the runner for it is a later task.

### Task 16: Unique repository ids in the resolver's POM; a POM Maven refuses fails the repository

**Files:**
- Modify: `tools/deps/resolve_maven.py`
  - `synthetic_pom(artifact_id, dependencies, repositories, modules=())`: the repositories in the order of their URLs
    as today; the first URL of an id keeps the id; each later URL whose id is taken gets `<id>-2`, `<id>-3`, … — the
    first such name that is neither an id of `repositories` nor already given. Without a repeated id the returned
    string is the same as before the change.
  - `REFUSED_POM = 'Maven refused a POM of the resolver'` and `refused_pom(log_text) -> str | None`: the problem Maven
    reported for a POM of the resolver, None when it read them all. A POM of the resolver is refused when a line of
    the log has `The project tracto.deps:` (Maven's `The project <groupId>:<artifactId>:<version> (<path>) has N
    error(s)`, after `The build could not read N project(s)`); the problem is the next line that is not empty once
    `[ERROR]` and the spaces around it are removed.
  - `resolve_repository`: after `resolve(...)`, the part of `maven.log` written since `resolve` began is read; when
    `refused_pom` gives a problem the resolution returned is `{'status': 'failed', 'error': f'{REFUSED_POM}:
    {problem}', 'artifacts': [], 'failed': [], …}` with `modules`, `mode` and `unresolvable` as computed (a `failed`
    resolution is never cached: unchanged rule).
  - `RESOLUTION_VERSION = 2`: every resolution written to the cache has `'resolver': RESOLUTION_VERSION`; `run()`
    does not reuse a cached resolution whose `status` is not `ok` and whose `resolver` (1 when absent) is lower than
    2 — it resolves again and writes the new one over it (or leaves the old file when the new one is not cacheable).
  - module documentation: the three rules, two or three sentences each.
- Modify: `tools/gen/generate.py`: a report (or resolver output) whose `error` starts with
  `resolve_maven.REFUSED_POM` fails the repository: `{'status': 'failed', 'reason': 'dependencies resolver'}`, its
  outputs removed as for the other dependency failures, also with `--accept-incomplete-deps`; `deps.error` keeps the
  problem; `--retry-failed` runs it again as any failed repository. Docstring: the reason, next to `dependencies
  network` and `dependencies timeout`, in two sentences.
- Modify: `docs/mac-generation.md` (G.5: one sentence — a repository failed with `dependencies resolver` is a fault
  of the tools: fix the resolver, do not accept it incomplete).
- Test: `tools/deps/test_resolve_maven.py`, `tools/gen/test_generate.py`

**Interfaces:**
- Consumes: `resolve_maven.synthetic_pom`, `resolve`, `resolve_repository`, `run`; the runner's handling of the
  dependency report (`generate.py`, the block that sets `dependencies network` / `dependencies timeout`).
- Produces: `resolve_maven.REFUSED_POM`, `resolve_maven.refused_pom(log_text)`, `resolve_maven.RESOLUTION_VERSION`,
  the field `resolver` of a cached resolution; the runner's reason `dependencies resolver`.

- [ ] **Step 1: Write the failing tests** — test_resolve_maven:
  - `test_synthetic_pom_repository_ids_are_unique`: repositories `{'https://repo.maven.apache.org/maven2': 'central',
    'https://repo1.maven.org/maven2': 'central', 'https://a.example/r': 'central-2', 'https://b.example/r': 'x',
    'https://c.example/r': 'x'}` — the `<repository>` elements of the POM, in order, are (`central-2`,
    `https://a.example/r`), (`x`, `https://b.example/r`), (`x-2`, `https://c.example/r`), (`central`,
    `https://repo.maven.apache.org/maven2`), (`central-3`, `https://repo1.maven.org/maven2`).
  - `test_synthetic_pom_without_a_repeated_id_is_unchanged`: for one dependency (`g:a:1.0`, no exclusions) and the
    repositories `{'https://repo.maven.apache.org/maven2': 'central', 'https://r.example/m2': 'r'}` the returned
    string equals a literal written in the test — the string the function returns **before** the change (run it
    first, paste its output; the test must pass before and after the change).
  - `test_refused_pom`: `refused_pom` on the excerpt below gives `"'repositories.repository.id' must be unique:
    central -> https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706"`; on a
    log where Maven could not read a POM **of the project** (`The project org.example:app:1.0 (/x/pom.xml) has 1
    error`) and on a log with a missing artifact only, None. The excerpt (from the run):
    ```
    [ERROR] [ERROR] Some problems were encountered while processing the POMs:
    [ERROR] 'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706
     @ 
    [ERROR] The build could not read 1 project -> [Help 1]
    [ERROR]   
    [ERROR]   The project tracto.deps:whole:1 (/private/var/folders/T/tracto-deps-4z7vwnn0/whole/pom.xml) has 1 error
    [ERROR]     'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706
    [ERROR] 
    ```
  - `test_a_refused_pom_fails_the_resolution`: with the Maven calls replaced as the other tests of the file do, the
    effective POM call succeeds and the calls of `resolve` write that excerpt and fail: `run()` reports `status`
    `failed`, `error` starting with `REFUSED_POM` and containing `must be unique`, `artifacts` and `failed` empty,
    and writes no file under `<cache>/resolutions`. Lines of an earlier resolution already in `maven.log` (the
    excerpt written before the resolution starts) do not fail a resolution whose own calls succeed.
  - `test_cached_resolutions_of_the_older_resolver`: a cached `partial` resolution without `resolver` is resolved
    again (`cached` false) and the file then has `resolver` 2; a cached `ok` one without `resolver` is reused
    (`cached` true); a cached `partial` one with `resolver` 2 is reused; a resolution cached by `run()` has
    `resolver` 2.
  test_generate:
  - `test_a_pom_of_the_resolver_refused_fails_the_repository`: the resolver's report has `status` `failed` and
    `error` `Maven refused a POM of the resolver: 'repositories.repository.id' must be unique: …`, no network line:
    the status is `failed` with the reason `dependencies resolver`, `deps.error` has the problem, the outputs of the
    repository are removed, no oracles or tokens stage ran; the same with `--accept-incomplete-deps`; a report
    `failed` with another error (`help:effective-pom failed (see maven.log)`) is treated as before the change.
- [ ] **Step 2–4:** fail (the unchanged-POM test passes from the start), implement, pass
  (`../../.venv/bin/python -m unittest tools/deps/test_resolve_maven.py tools/gen/test_generate.py
  tools/gen/test_walk_build.py tools/gen/test_walk.py tools/gen/test_verify_m2.py tools/gen/test_maven_settings.py
  tools/gen/test_run_order.py`).
- [ ] **Step 5: Commit**, message `[SYMBOLIC MODULE] Resolver: unique repository ids in its POM; a POM Maven refuses
  fails the repository instead of a generation without dependencies`.

Never touch `/Users/usi/repositories/tracto-run` (the worktree of the large run) nor anything under
`tmp/gen/issta2027/` (the run reads and writes there); no Maven call that uses `tmp/gen/issta2027/m2`.

After it (by the controller): the fixed resolver on a copy of jzy3d-api at ecb6f87e in a scratch folder, with a local
repository and a dependency cache of its own — its 27 dependencies resolved; and the three reference projects'
resolver POMs unchanged.
