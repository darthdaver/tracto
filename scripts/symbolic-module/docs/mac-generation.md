# Generating the datasets on the MacBook (instructions for a new session)

**Written:** 2026-11-23, on the server, at commit `635a35a` (branch `22-test-processing-refactoring`), just before the
server was switched off.
**Target machine:** MacBook Pro M5 Pro (Apple Silicon, arm64), 64 GB of RAM, about 1.5 TB of free disk.
**Purpose:** a new Claude session on the Mac reads this document first, and only then works through phases A to G in
order. Each phase ends with a **checkpoint**. Do not start a phase before the checkpoint of the previous one passes. If
a checkpoint fails, stop and report to the author with the evidence: do not work around it.

Background documents (read them when a phase points to them):

- `docs/resume.md`: the state of the symbolic module, the author's decisions, the development loop, the regression
  corpus (sections 2–5).
- `docs/missing-candidate-tokens.md`: the history of the fixes (Steps 20–50), and the observations about missing
  candidate tokens (keep adding to it).
- `docs/contextual-information.md`: what the datasets store for the prompt, and the decisions still open (phase F).
- `tools/gen/generate.py` (its docstring): the generation runner.
- `README.md`, section "Generation of the training datasets (Maven repositories)".

## 0. Rules of the author (all still valid)

- **Maven projects only.** **No pilot on unseen repositories** (calibrate on the nine reference projects only).
- **Never lose a target token at inference** (losing candidates during dataset generation is acceptable); after that,
  as much context as possible. **Never prune candidates** on heuristics (decided 2026-11-21: the expected type is at
  most a hint; see `docs/contextual-information.md`).
- **Correctness first:** tests that fail before a fix; every corpus difference explained; mutation-check each part of a
  fix. Each module step: tests → `docs/fixes/step-NN-*.md` → corpus check (explain every difference, then
  `corpus.py accept`) → rows in `docs/resume.md` and `docs/missing-candidate-tokens.md` → commit and push.
- **Reproducibility:** the candidate order is deterministic (no shuffling in the dataset); the same inputs must give
  byte-identical outputs.
- **Never load a whole dataset in memory:** stream per file (jsoup's tokens file is a single 13 GB JSON array; use
  Jackson streaming in Java, or `ijson`-style streaming in Python).
- **One large run at a time.** Do not edit module files while a `corpus.py`, `ab.py`, `dev_tokens.py` or
  `generate.py run` is running (develop in a git worktree under `tmp/` instead).
- **Git:** commit with `git -c user.name=darthdaver -c user.email=davide.molinelli@usi.ch commit ...`; messages start
  with `[SYMBOLIC MODULE]` and end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. The author's
  standing authorization: commit and push when a step is done. Push with
  `GIT_ASKPASS= GIT_TERMINAL_PROMPT=0 git push`; if it fails for credentials, ask the author to run `! git push` once
  themselves. **A token must never appear in the chat or in a file.**
- **Privacy:** the author's email must not be sent to external services; HTTP requests use the generic User-Agent
  `tracto-dataset-generation`.
- **Ask the author before:** `generate.py select` (4,517 requests to GitHub), the large run, any change of the output
  format, any deletion of data.

## A. Machine setup

1. **A case-sensitive volume for everything.** The default macOS file system ignores case: a repository with
   `Foo.java` and `foo.java` would be checked out differently from Linux, and the datasets would differ. Ask the author
   to create one in Disk Utility (Add Volume → **APFS (Case-sensitive)**, for example `/Volumes/tracto`, no quota), and
   clone the repository there. Check it: `touch a A && ls | wc -l` must count 2 files.
2. **Tools:** Xcode command line tools (`git`), Python 3.9+, Maven (with SDKMAN: `sdk install maven`), `tmux`.
3. **The JDK that runs the module: Amazon Corretto 21.0.6, arm64** (`sdk install java 21.0.6-amzn`). The server used
   exactly `Corretto-21.0.6.7.1`; `java -version` must show it. Set `TRACTO_JAVA_HOME` and `JAVA_HOME` to its home (with
   SDKMAN: `~/.sdkman/candidates/java/21.0.6-amzn`), and put its `bin` and Maven's `bin` first on the `PATH`. The
   folder `scripts/utils/resources/` of the server (Linux x86 binaries, not in git) is not needed on the Mac.
   Only this one JDK has to be installed: the JDK **versions of the analysed projects** (8 to 27) are not run, their
   sources are read from `lib/` (next point).
4. **The JDK sources in `scripts/symbolic-module/lib/`:** `lib/java8` … `lib/java27` from the archive of
   `LIB_JDKS_LINK` (`bash/utils/local_variables.sh`), not `setup-jdk-sources.sh`. `lib/java_classpaths.json` is in git.
   The corpus compares them with the server's (file counts and bytes per folder, in
   `tools/ab/corpus/expected.json` → `environment.jdk_sources`). Do not open these folders in Finder (it writes
   `.DS_Store` files, which change the counts); `find lib -name .DS_Store -delete` if it happened.
5. **Limits for long runs:** `ulimit -n 65536` in the shell that runs the jobs (macOS defaults to 256); run in `tmux`;
   `caffeinate -dims` in another pane for the whole run; power adapter connected; Spotlight and Time Machine excluded
   from the volume (System Settings), so they don't read terabytes of JSON.
6. **The nine reference projects:** `python3 tools/ab/fetch_inputs.py` (into `input/github-repos/`, at their pinned
   commits; every project must print `OK`).
7. **Build and tests** (from `scripts/symbolic-module`): `mvn package -DskipTests`, then `mvn test`.

**Checkpoint A:** the volume is case-sensitive; `java -version` shows Corretto 21.0.6 for aarch64; `mvn test` passes
with no failures (report the count; `grep -r @Test src/test/java | wc -l` gave 559 on the server at `635a35a`);
`python3 -m unittest tools/gen/test_generate.py` passes (13 tests; on macOS `test_admission` and the memory tests may
fail until phase C, note which).

## B. Same results as the server (the regression corpus)

The datasets are the product: the Mac must produce **exactly** what the server produces, before anything else.

1. `python3 tools/ab/corpus.py prepare --jar target/tracto-jar-with-dependencies.jar -j 2` (the oracles stage of the
   corpus projects, `-Xmx6g` per JVM).
2. `python3 tools/ab/corpus.py check --jar target/tracto-jar-with-dependencies.jar -j 4` (about 12 minutes on the
   server with `-j 9`).

**Checkpoint B:** it prints `IDENTICAL to the expected results` and no `WARNING: the environment differs`. Record the
duration (it is the first speed calibration).

If it is not identical: do **not** accept. Possible platform causes to investigate, in this order: the environment
warning (JDK build, JDK sources, inputs); directory listing order (APFS and ext4 list directories in different orders:
look for `File.listFiles`, `Files.list`, `Files.walk`, `DirectoryStream` without sorting in the module); line
separators or file encoding (`file.encoding`, `Charset.defaultCharset()`); case sensitivity (point A.1). A difference
caused by the platform is a **reproducibility defect of the module**: fix it as a normal step (tests, doc, corpus) so
that Linux and macOS give the same results, and ask the author before accepting anything.

Done on 2026-11-23: 8 projects identical, uuid 32 oracles with another candidate order. The cause was the folder of
the module, not macOS: **Step 51** (`docs/fixes/step-51-imported-package-order.md`). The durations: `prepare` 224 s
(`-j 2`), `check` 316 s (`-j 4`, 1,853 s CPU). Step 51 accepted with the author's OK on 2026-11-24:
the expected results are those of its check on the Mac.

Two checks on the jar, to run after every build of the jar that is used for a run, and again when a corrected copy of
a JavaParser class is added under `src/main/java/com/github/javaparser`:

- `python3 tools/gen/jar_copies_check.py target/tracto-jar-with-dependencies.jar` (from the module, after
  `mvn clean package`): every class file of the copies is in the jar once, with the bytes of the build, no class
  file of the original is left next to it, and no class file under `target/classes/com/github/javaparser` lacks its
  source (a stale class of a removed copy would be packaged). It must print only PASS.
- `tools/gen/two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]`: runs one project twice, with the
  constant identity hash (`-XX:hashCode=2`, label `<label>-h2`) and with the JVM options of the variable
  `TWO_HASH_OTHER` (label `<label>-other`; by default `-XX:+UnlockExperimentalVMOptions -XX:hashCode=0`), and compares
  the census, the datasets, `test-normalize` and `test-split` with `cmp`. It needs a kept clone of the project
  (`tmp/gen/corpus-clones/<id>`, or the folder in `CLONES`), and each label can be used once: the folders
  `tmp/gen/ab/<label>-h2` and `-other` are left for inspection and must not exist (the script exits 2 before any run
  otherwise). It ends with `PASS` only when the census was compared and every file compared is equal; a tokens dataset
  empty on both sides passes only when the oracles dataset is empty on both sides too. A difference shows that the two
  runs are not the same; the identity hash is the likely cause, not the only one.

Why the second side is not the JVM's default identity hash (design item A6): the default has a fixed seed and gives the
same hashes at every start, so one run under it is one other order and running the check again shows nothing new.
With `-XX:hashCode=0` the hashes come from a random number generator and differ at each start, so every new run of the
check (with a new label) tries new orders. Checked on 2026-12-17 with JDK 21.0.6: the first five identity hashes of a
new JVM were the same in three starts with the default, all different with `-XX:hashCode=0`, all 1 with
`-XX:hashCode=2`. The options of both sides are printed on the first line of the output, for the record.

The program also checks itself, before anything else and for every command (`star.tracto.StartupChecks`, called first
in `SymbolicModule.main`; design item A4): it stops, with one sentence per problem on the standard error and an
`IllegalStateException`, when the loaded `ResolvedReferenceType` or `FunctionalInterfaceLogic` is not the module's copy
(each copy declares a field that JavaParser's class lacks), when JavaParser is not 3.28.2 (read at run time), or when
the line separator of the platform is not `\n` (the printed texts of the datasets take it). So a jar with JavaParser's
original classes, the mistake of 2026-12-17 that every test missed, does not run; `jar_copies_check.py` remains the
check of the whole jar (every class file of the copies, with the bytes of the build).

The jar is assembled with `src/assembly/jar-with-dependencies.xml`, which differs from Maven's built-in descriptor in two
ways: the module's own artifact is unpacked first (the archiver keeps the first entry when a path appears twice, so the
copies win by order alone), and the dependencies are unpacked without the class files of the copies (so that the jar does
not depend on that rule of the archiver). A new copy needs its exclude lines there; without them the jar would usually
still be right, but only by the archiver's rule; `jar_copies_check.py` judges the jar either way.

## C. Make the runner work on macOS

`tools/gen/generate.py` reads Linux-only files for its memory control: `memory_limit()` and `memory_used()` use the
cgroup files and `/proc/meminfo`. On macOS:

- limit: `sysctl -n hw.memsize`;
- memory in use that cannot be reclaimed: from `vm_stat` (pages *wired* + *active* + *occupied by compressor*, times
  the page size it prints); `memory_pressure` or `sysctl kern.memorystatus_level` (percentage of free memory) is an
  acceptable second signal.

Keep the Linux path unchanged; add tests with recorded `sysctl`/`vm_stat` outputs (tests first, failing before the
change). `max_rss_mb` already handles macOS (`ru_maxrss` is in bytes there). Check also that nothing else in
`generate.py` and `tools/deps/resolve_maven.py` assumes Linux (`/proc`, GNU-only options of `find`, `sed`, `date`, `du`).

**Checkpoint C:** all tests of `tools/gen/test_generate.py` pass on macOS (and still on Linux paths, with the recorded
files); a short end-to-end run on three reference projects works:

```shell
python3 tools/gen/generate.py run tmp/gen/e2e --jar target/tracto-jar-with-dependencies.jar --repos tmp/gen/e2e-repos.csv -j 3 --xmx 12g
python3 tools/gen/generate.py report tmp/gen/e2e
```

with `tmp/gen/e2e-repos.csv` (not in git, write it):

```csv
id,name,commit,codeLines
steve,steve-community/steve,ea62fe17daa2d3bafe236e131d9e68b828a17b1a,1
uuid,cowtowncoder/java-uuid-generator,3f2109438765a4e196b69bff6d14234e5bf33075,2
ffmpeg,bramp/ffmpeg-cli-wrapper,a6655138d7cc1b2c62a57a5e95798695e060de6e,3
```

Server results for this run (commit `ca4020b`, jar of dataset v4): steve 163 datapoints in 277 s, ffmpeg 586 in
2,272 s, uuid 369 in 2,771 s, all `done`.

Done on 2026-11-24. On macOS the limit is `sysctl -n hw.memsize` and the memory in use is Activity Monitor's "Memory
Used" from `vm_stat`: anonymous pages − purgeable + wired + occupied by compressor. Not `Pages active` as suggested
above: it counts the page cache too, which the Linux measure leaves out. Reading 5.4 GB twice moved 5.4 GiB from free
to file-backed pages and left the measure unchanged. A measurement that fails (`vm_stat` is a process) is logged and
skipped: no repository starts or is stopped, and the watcher goes on. 25 tests (12 new: recorded `vm_stat`/`sysctl`
outputs, the Linux files in their formats, the machine itself, the watcher); the scheduling tests no longer depend on
the memory in use of the machine (they waited forever above 80%). Each part was mutation-checked. `resolve_maven.py`
runs only `mvn` and `java`, nothing Linux-only; its Lombok test needs `JAVA_HOME` on JDK 21 (the Mac's default JDK 11
fails it). End to end (jar of `35ac938`, 12:16–12:28): steve 163 datapoints in 105 s, ffmpeg 586 in 607 s, uuid 369
in 718 s, all `done` (2.6–3.9× faster than the server), tokens peak RSS as on the server (uuid 7,521 MB), 4.0 GB of
tokens output; the memory in use peaked at 41.7 GiB of 64 (the desktop applications used ~33 GiB before the run), no
swap.

## D. Remaining module step before the run: Step 52 (deterministic anonymous classes)

JavaParser names anonymous classes `Anonymous-<UUID.randomUUID()>` (`JavaParserAnonymousClassDeclaration`); the name
reaches the `identifier`/`signature` of declarations in the oracles and tokens datasets (seen in ffmpeg: 1 of 21
datapoints differed between two runs, 58 bytes). `tools/ab/corpus.py` masks it (`ANONYMOUS` pattern), so the corpus does
not see it, but the datasets are not byte-reproducible. Fix it as **Step 52** (Step 51 went to checkpoint B) with the
full step procedure (section 0):
a deterministic name (for example from the enclosing type and the position of the anonymous class in the file), tests
that fail before the fix, two runs of ffmpeg byte-identical after it.

**Checkpoint D:** Step 52 committed and pushed; the corpus check identical (after `accept` of the explained
differences, if the name is visible in the digests).

Done on 2026-11-25 (`docs/fixes/step-52-anonymous-class-names.md`). Only the constructor of an anonymous class of an
**interface** had the random name (it resolves to the default constructor of the anonymous class; an anonymous class of
a class resolves to the constructor of that class), in the invoked methods of the test prefixes, since the original
code (the jar of `7a583a06` writes them too). Named after the interface, as decided by the author:
`Anonymous-NutReaderListener()`; equal entries merged; since Step 53 (asked by the author) the qualified name,
`Anonymous-net.bramp.ffmpeg.nut.NutReaderListener()`. Step 54 (asked by the author before phase E): the members of an
anonymous class after a `var` of it (a lost target before). Found in Step 53: the oracles stage depends on identity
hash codes through JavaParser (`docs/resume.md`, section 6, item 10); measured before phase E: 1 of the 9,148
datapoints of the oracles stage, the tokens stage independent of them, no workaround. Found while measuring:
`tools/ab/ab.py` ran Maven and delombok on the `JAVA_HOME` of the shell (`setdefault`; on the Mac's JDK 11 delombok
cannot parse text blocks: the members generated by Lombok lost in steve, 49 datapoints); now on the JDK of the
pipeline, as `tools/gen/generate.py` (phase E) always did (steve run from a JDK 11 shell: identical to the corpus). The corpus check identical without the mask (no accept); two
runs of ffmpeg byte-identical (datasets and statistics, except the folder of the run in `test-stats`), and identical to
phase C once the random name is replaced.

## E. Calibration on the nine reference projects

Run the nine projects with the runner, as the large run will:

```shell
# tmp/gen/ref9-repos.csv: the nine rows of tools/ab/input-repos.csv as id,name,commit,codeLines (codeLines: 1..9)
python3 tools/gen/generate.py run tmp/gen/ref9 --jar target/tracto-jar-with-dependencies.jar --repos tmp/gen/ref9-repos.csv -j 4 --xmx 12g
python3 tools/gen/generate.py report tmp/gen/ref9
```

Watch the memory (Activity Monitor or `memory_pressure`) during the first hour; if it stays low, `-j 5` or `-j 6` can
be tried later. Compare with the server (dataset v4, Broadwell VM, 9 parallel jobs; the jar of Step 49, so the
datapoints may differ very slightly after Step 50):

| Project | Datapoints | Oracles wall s | Tokens wall s | Tokens CPU s | Tokens peak RSS MB | Tokens output |
|---|---|---|---|---|---|---|
| crawler | 732 | 99 | 2,662 | 4,103 | 6,432 | 3.2 GB |
| cryptofs | 903 | 78 | 2,640 | 3,061 | 5,246 | 2.4 GB |
| eec | 1,427 | 198 | 9,074 | 11,447 | 9,829 | 5.7 GB |
| esapi | 528 | 67 | 1,355 | 1,662 | 10,544 | 5.1 GB |
| ffmpeg | 586 | 138 | 2,241 | 3,104 | 5,802 | 1.3 GB |
| jsoup | 3,653 | 224 | 16,875 | 22,583 | 12,818 | 13 GB |
| plexus | 787 | 84 | 2,228 | 3,244 | 5,019 | 2.5 GB |
| steve | 163 | 31 | 274 | 297 | 3,166 | 0.2 GB |
| uuid | 369 | 68 | 2,738 | 4,415 | 7,512 | 2.7 GB |
| **total** | **9,148** | | | **53,917** | | **36 GB** |

Per datapoint on the server: oracles ~0.2 CPU s, tokens ~5.9 CPU s, tokens output ~3.9 MB (99.5% of it
`contextualInfos`). A job uses ~1.35 cores, so the number of parallel jobs is limited by memory, not by cores.

**Checkpoint E:** all nine `done`; the datapoint counts match the table (or the differences are explained by Step 50);
the speed ratio Mac/server per project; the estimate of the large run recomputed (section H) and reported to the
author.

Done on 2026-11-26 (00:22–01:39, `tmp/gen/ref9`, log `tmp/gen/ref9.log`; jar `tmp/gen/ref9.jar`, the code of `0190a87a`
= Step 54, sha256 `8939c667…`, same classes as `tmp/ab/jar-step54.jar`; `-j 4 --xmx 12g`, in `tmux` with
`caffeinate -dims`, the desktop applications closed: 15.7 GiB in use before the run). All nine `done`, **9,148
datapoints, every count as on the server**; 76 min of wall time (jsoup alone the last 34 min); 4.9 CPU hours.

| Project | Oracles wall s | Tokens wall s | Tokens CPU s | Server/Mac tokens CPU | Tokens peak RSS MB | Tokens output GiB |
|---|---|---|---|---|---|---|
| crawler | 22 | 732 | 1,302 | 3.2× | 6,633 | 3.15 |
| cryptofs | 15 | 726 | 1,208 | 2.5× | 5,097 | 2.35 |
| eec | 51 | 2,464 | 3,658 | 3.1× | 10,233 | 5.66 |
| esapi | 14 | 393 | 777 | 2.1× | 11,214 | 4.99 |
| ffmpeg | 34 | 631 | 952 | 3.3× | 5,841 | 1.21 |
| jsoup | 62 | 4,515 | 6,479 | 3.5× | 12,646 | 12.39 |
| plexus | 17 | 593 | 1,071 | 3.0× | 5,093 | 2.46 |
| steve | 8 | 78 | 156 | 1.9× | 1,994 | 0.17 |
| uuid | 13 | 754 | 1,420 | 3.1× | 7,510 | 2.64 |
| **total** | | | **17,023** | **3.2×** | | **35.0** |

- Per datapoint: tokens 1.86 CPU s (server 5.9), oracles 0.075 CPU s; 1.22 s of a job's wall time; output 3.9 MiB (as
  on the server; the total 35.0 GiB against 36, not analysed per project). A tokens job uses 1.4–2.0 cores: the 4 jobs
  use ~6 of the 18 cores of the M5 Pro (6 performance, 12 efficiency); the parallelism is limited by memory (14 GiB
  reserved per job: a fifth job does not fit in 64 GiB), not by the cores.
- Memory (sampled every 30 s, `tmp/gen/ref9-memory.tsv`): peak 46.0 GiB in use of 64 (4 jobs, at 00:41), the lowest
  free level 87%, no swap. Peak RSS per project as on the server (steve lower).
- Reproducibility: the oracles datasets of the nine projects are identical to the corpus run of Step 54
  (`tmp/ab/corpus-src`, made by `tools/ab/ab.py` from `input/github-repos`; the runner clones from GitHub). The
  tokens datasets of steve and uuid are byte-identical to phase C (jar of Step 51), and ffmpeg to the run of Step 52
  (`tmp/gen/step52-a`) once `Anonymous-NutReaderListener` is renamed as Step 53 did.
- Compression of the tokens outputs (for F.1; each file read once, nothing written): **zstd -3: 52.8×** (38× eec to
  143× esapi; 37.6 GB → 0.71 GB; under 1 s per GB on one thread), gzip -6: 8.0× (its 32 KB window cannot see the contextual information
  repeated from one token step to the next), zstd -19 --long=27: ffmpeg 1,295 MB → 0.67 MB, jsoup 13.3 GB → 4.2 MB
  in 118 s (4 threads; the readers then need `--long=27`), xz -6 on ffmpeg 311×. Round trips byte-identical (ffmpeg,
  sha256).

## F. Decisions of the author needed before the large run

Present them with the numbers of phase E; do not decide alone:

1. **Output size (blocking).** With the current format, ~3.9 MB per datapoint: 1–3 million datapoints need ~4–12 TB;
   the Mac has ~1.5 TB. Options:
   (a) the compact format of `docs/contextual-information.md` (a symbol table per file, the dynamic information as
   ids; ~20× smaller; a converter keeps the prompt scripts working) — a module change, done as steps with corpus checks;
   (b) compression of the finished outputs by the runner (gzip or zstd of each JSON file once the repository is `done`;
   no module change; >10× on this repetitive JSON; the readers must stream from the compressed files);
   (c) both. Measure the ratio on the phase E outputs before proposing.
2. **`contextualInfos`:** keep everything (compactly) or drop parts (open in `docs/contextual-information.md`).
3. **Prompt-side problems** (`scripts/prompt`, not the module): the `setupTeardownMethods` / `setupTearDownMethods`
   key mismatch in `EWashQwen.normalize_section`; the focal class constructors never read; `prompt_qwen.py` loads whole
   files with `json.load`.
4. **Timeouts:** oracles 2 h, tokens 12 h by default. They are wall-clock times, so the set of repositories that finish
   depends on the machine; propose a retry pass of the timeouts with doubled limits, and a **manifest** of the run
   (per repository: commit, status, jar sha256, configuration, JDK, the module commit) for reproducibility.
5. The go-ahead for `generate.py select` and for the large run.

Answers of the author, 2026-11-26 (after the report of phase E):

1. **zstd**: the runner compresses every JSON output of a repository with zstd once the repository is `done` (measured
   on phase E: -3 gives 53×). No module change; the readers stream from the compressed files. The compact format (a)
   is not needed now.
2. **Keep all the `contextualInfos`** (left to me: with zstd, keeping everything costs little disk).
3. **Deferred to the step of the prompt template for the fine-tuning**; saved, with the evidence, in
   `docs/prompt-template-todo.md`.
4. **Default timeouts** (2 h, 12 h), then a retry pass of the timeouts with doubled limits at the end, and a manifest of
   the run per repository (left to me).
5. **Open**: it depends on the list of projects. The author wants to revise the 4,517 repositories of
   `resources/seart-github-repos.csv` (SEART-GHS, collected in 2025) together with the strategy of the experiments:
   the projects of the experiments are excluded entirely from the fine-tuning, and their test cases must be added after
   the training cutoff of the models (data leakage). `select` and the large run wait for that decision.

## G. The large run

**Runner checked end to end (2026-12-03, Task 6 of `docs/superpowers/plans/2026-11-27-runner-before-large-run.md`):**
`generate.py run tmp/gen/runner-check --jar tmp/gen/ref9.jar --repos tmp/gen/e2e-repos.csv -j 3 --xmx 12g` with a
fresh dependency cache, the Maven settings "copy first, Central for what it lacks" (sha256 `053e8fb7…`) and the git
fetches without background maintenance (HEAD `ea7b7f99`): steve 163, uuid 369, ffmpeg 586 datapoints. Every output,
once decompressed, is byte-identical to the run `tmp/gen/ref9` (same jar, 2026-11-26) for these three projects: 149 of
152 files as they are, the 3 `test-stats-*.json` once the absolute clone folder is replaced (they record it). Against
phase C (jar before Steps 52–53) the only other difference is ffmpeg's random anonymous-class name
`Anonymous-45b2d3a2-…` → `Anonymous-net.bramp.ffmpeg.nut.NutReaderListener` (2 occurrences). The fingerprints have one
row per Java file of each clone (356, 42, 135); the manifest records the settings file and its sha256. The libraries
came from the copy of Central first: the same outputs as with Central.

1. **The list and its order.** `generate.py select` is not run for this run: the list is
   `resources/issta2027-maven-repositories.csv` and the selection walk (`tools/gen/walk.py`,
   `docs/data-collection-issta2027.md`, step 8) decides the sets. When the walk has ended (its last `walk.py run`,
   the retests included), from `scripts/symbolic-module` of this checkout:

   ```shell
   ../../.venv/bin/python tools/gen/walk.py split --dir tmp/gen/issta2027/walk \
       --targets tmp/gen/issta2027/walk/targets.csv
   python3 tools/gen/run_order.py --out tmp/gen/issta2027/run-order.csv
   ```

   `split` writes `resources/issta2027-split.csv` (the set of every Maven repository) and the targets (one row per
   oracle of the new test methods of the experiment and validation projects) next to the walk's evaluations; report
   the counts per set (`tmp/gen/issta2027/walk/summary.json`). `run_order.py` writes the repositories of the run in
   the order of `generate.py run --repos`: the experiment projects, the validation projects, then the fine-tuning
   repositories interleaved by size (seed 20261128; `excluded` never). Commit the split CSV: the manifest of each
   start records the sha256 of the split in the code of the run (next point). The targets file is not committed
   (decided by the author on 2026-12-03: 77 MB, not the final dataset, and `split` gives the same bytes from the
   same evaluations); it goes to CSCS with the walk folder.

   Done on 2026-12-04: 1,572 Maven repositories — 122 experiment (13 created after T), 20 validation, 1,416
   fine-tuning, 14 excluded; 249,163 target oracles; 1,558 repositories in the run order. Each command run twice:
   the same bytes (split sha256 `71fafb3a…`, targets `3c6cfc7b…`).
2. **The code of the run in its own worktree.** Development goes on in this checkout during the run, and the runner
   reads `tools/deps/resolve_maven.py` and `tools/maven-settings.xml` from its own folder for every repository: run it
   from a `git worktree` at the commit reviewed for the run (`<commit>`: with the split of point 1), never from this
   checkout, and never check out anything else there until the run has ended. The worktree has only the files in
   git: copy the JDK sources of `lib/` (not in git, 3.2 GB) into it as APFS clones (`cp -c`, no extra disk), not as
   symbolic links (the tokens stage walks `lib/` without following them), and check the copy: the module ignores a
   JDK missing from `lib/` with a warning only.

   ```shell
   cd /Users/usi/repositories/tracto
   git worktree add --detach /Users/usi/repositories/tracto-run <commit>
   W=/Users/usi/repositories/tracto-run/scripts/symbolic-module
   cp -cR scripts/symbolic-module/lib/java[0-9]* $W/lib/
   # the same JDK sources: no output
   diff <(cd scripts/symbolic-module/lib && find java[0-9]* -type f -print0 | sort -z | xargs -0 shasum) \
        <(cd $W/lib && find java[0-9]* -type f -print0 | sort -z | xargs -0 shasum)
   ```

3. **The run**, with the author's go-ahead, in `tmux`. The run folder, the jar, the list, the dependency cache and the
   log are in `tmp/` of this checkout, given with absolute paths. The jar is `tmp/gen/ref9.jar` (the code of
   `0190a87a`, Step 54, sha256 `8939c667…`: the jar of phase E and of the runner check); do not rebuild or overwrite
   it until the run has ended. The dependency cache is a new folder: `~/.cache/tracto-deps/resolutions` holds
   resolutions made before the network failures of the dependencies were detected (Tasks 8–12 of the plan above, and
   the sources and javadoc jars since `1d32efb0`). `--keep-repos` (decided by the author on 2026-12-03): the clones
   stay in `<run>/work`, ~45 GB expected. The JDK is the one of phase E and of the runner check (the project-local
   Corretto 21.0.6, not in git: not in the worktree; `~/.sdkman/candidates/java/21.0.6-amzn` is the same build);
   `mvn -version` must show Maven 3.9.4, the version the resolver was checked with.

   ```shell
   cd /Users/usi/repositories/tracto-run/scripts/symbolic-module
   ulimit -n 65536
   M=/Users/usi/repositories/tracto/scripts/symbolic-module
   RUN=$M/tmp/gen/issta2027/run
   LOG=$M/tmp/gen/issta2027/run.log
   export TRACTO_JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn
   export JAVA_HOME=$TRACTO_JAVA_HOME
   export TRACTO_MAVEN_LOCAL_REPO=$M/tmp/gen/issta2027/m2
   # before the first start only: the inventory of the empty folder (the check of G.5 needs it)
   mkdir -p $TRACTO_MAVEN_LOCAL_REPO
   python3 tools/gen/verify_m2.py inventory --m2 $TRACTO_MAVEN_LOCAL_REPO --out $M/tmp/gen/issta2027/m2-empty.tsv
   # the options of every start and pass of the run
   G=(--jar $M/tmp/gen/ref9.jar --repos $M/tmp/gen/issta2027/run-order.csv --deps-cache $M/tmp/gen/issta2027/deps-cache
      --xmx 12g --min-free-disk-gb 100 --keep-repos)
   # 1. the 142 experiment and validation projects (the first 142 of the order): oracles 6 h, tokens 48 h
   caffeinate -dims python3 tools/gen/generate.py run $RUN "${G[@]}" -j 4 --limit 142 \
       --oracles-timeout 21600 --tokens-timeout 172800 >> $LOG 2>&1; echo "exit status $?"
   # 2. when 1 has ended with exit status 0: the fine-tuning repositories, with the limits of the design (2 h, 12 h)
   caffeinate -dims python3 tools/gen/generate.py run $RUN "${G[@]}" -j 4 >> $LOG 2>&1; echo "exit status $?"
   ```

   A resumed run keeps the same `$TRACTO_MAVEN_LOCAL_REPO` and `--deps-cache`: a cached resolution does not download
   again, so with a new local repository the licences of that repository would read "pom missing".

   The longer limits of part 1 were decided by the author on 2026-12-04: the time limits bound the cost of the
   fine-tuning repositories, while a project selected for the experiments must not be lost to them
   (`equinor/neqsim` and `labsai/eddi` have more than 50,000 datapoints each: 7 to 29 hours of the tokens stage at
   the 0.5–2 s per datapoint of phase E). The two commands, with Maven 3.9.4 and Python 3.12.0 by their paths, are
   in `tmp/gen/issta2027/launch-run.sh` (started with `tmux new-session -d -s tracto-run 'zsh <that file>'`).
   Follow it with `tail -f $LOG` in another pane. The manifest of the start (`$RUN/manifests/`) must show the commit
   of the worktree and `gitDirty` false. The run is resumable: after an interruption (reboot, crash), the same command
   continues (`--keep-repos` included, the same list and cache); the repositories without a status run again from the
   start. Exit status 2: the free disk went under 100 GB; 3: drained by `$RUN/STOP` (see the docstring of
   `generate.py`).

   **Started on 2026-12-04 at 13:02:49** (worktree at `483edd66`, manifest `20261204T120250Z.json`: `gitDirty` false,
   jar `8939c667…`, split `71fafb3a…`, settings `053e8fb7…`, Maven 3.9.4, Python 3.12.0, Java 21.0.6; the inventory of
   the empty local repository has 0 files). Just before, from the same worktree, steve, uuid and ffmpeg were generated
   with an empty local repository and an empty dependency cache (`tmp/gen/runner-check-m2`): 163, 369 and 586
   datapoints, the 152 files of the calibration run (`tmp/gen/ref9`) byte-identical once decompressed (the 3
   `test-stats-*.json` once the clone folder is replaced), the same dependencies and licences, no file of
   `~/.m2/repository` changed (4,610 files, 259 MB, in the run's own repository). A look at the run, with the signs
   that something is wrong: `python3 tmp/gen/issta2027/check-run.py` (in this checkout).
4. **Every day**, from the worktree: `python3 tools/gen/generate.py report $RUN` (by status and reason, datapoints, CPU
   hours, disk; `doneDeps`: the done repositories whose dependencies met network lines) and `du -sh $RUN/work` (the
   clones: tell the author before it reaches ~100 GB). Look at the new `failed` reasons and the timeouts; a systematic
   failure (same reason in many repositories) is reported to the author before it spreads.
5. **At the end**, the passes below, in this order, from the worktree with the variables of point 3. `--retry-failed`
   runs every failed repository again: `--only` keeps each pass to the reasons it is for, and a pass whose list is
   empty is skipped (an empty `--only` selects every repository).

   ```shell
   ids() {  # the ids of the repositories of $RUN whose status has one of the given reasons, comma-separated
     python3 -c 'import glob, json, os, sys; print(",".join(sorted(
        (os.path.basename(p)[:-5] for p in glob.glob(os.path.join(sys.argv[1], "status", "*.json"))
         if json.load(open(p)).get("reason") in sys.argv[2:]), key=int)))' "$RUN" "$@"
   }
   GEN=(caffeinate -dims python3 tools/gen/generate.py run $RUN "${G[@]}")
   # 1. memory pressure, one repository at a time
   IDS=$(ids 'memory pressure'); [ -n "$IDS" ] && "${GEN[@]}" -j 1 --retry-failed --only "$IDS" >> $LOG 2>&1
   # 2. the timeouts, once, with the limits doubled (decision F.4): first those of the 142 experiment and validation
   #    projects, from their own limits (12 h, 96 h), then the others (4 h, 24 h)
   "${GEN[@]}" -j 4 --retry-timeouts --limit 142 --oracles-timeout 21600 --tokens-timeout 172800 >> $LOG 2>&1
   "${GEN[@]}" -j 4 --retry-timeouts >> $LOG 2>&1
   # 3. the dependencies, with Maven Central only (no settings file)
   IDS=$(ids 'dependencies network' 'dependencies timeout')
   [ -n "$IDS" ] && TRACTO_MAVEN_SETTINGS= "${GEN[@]}" -j 4 --retry-failed --only "$IDS" >> $LOG 2>&1
   # 4. those still failed so: generated without the missing dependencies
   IDS=$(ids 'dependencies network' 'dependencies timeout')
   [ -n "$IDS" ] && "${GEN[@]}" -j 4 --retry-failed --only "$IDS" --accept-incomplete-deps >> $LOG 2>&1
   ```

   Pass 3: Central may refuse again (429, in `deps.centralNetworkErrors`): then wait and run pass 3 again before pass
   4. Pass 4 is for what no retry can fix: a dependency missing while a repository the project declares fails (401/403,
   a host that no longer exists, the `maven-default-http-blocker` of its http:// repositories), or a resolution that
   always hits its time limit. Those repositories are generated without the missing dependencies; their status has
   `incompleteDepsAccepted` true and the evidence (`deps.networkErrors`, `deps.timeout`, `deps.mavenTimeouts`), and
   `report` counts them in `doneDeps`. A repository failed with `dependencies resolver` is a fault of the tools: fix
   the resolver and run it again, do not accept it incomplete. Then `report` once more, for the numbers of the paper.
   The check of the copy
   of Maven Central runs on the run's own local repository, after the run (one request per second: about 2.8 hours
   per 10,000 files):

   ```shell
   python3 tools/gen/verify_m2.py check --m2 $M/tmp/gen/issta2027/m2 --before $M/tmp/gen/issta2027/m2-empty.tsv \
       --results $M/tmp/gen/issta2027/m2-run-check.tsv
   ```

   After the run:
   `git worktree remove /Users/usi/repositories/tracto-run` (it holds no output).

## H. Estimate (to be redone with the numbers of phase E)

Made on the server, very rough: ~2,000 Maven repositories with JUnit tests (unknown until `select`), 1–3 million
datapoints, ~6–10 CPU s per datapoint for the tokens stage on the server (more for large projects: steve 1.8, jsoup 6.2,
eec 8.0) → ~2,000–6,000 CPU hours on the server; the M5 cores are expected to be ~2× faster per core (not measured),
with 4–5 parallel jobs in 64 GB → **about 2 to 5 weeks** of continuous running, dominated by the large repositories
and the 12-hour timeout. Disk: see F.1.

Redone on 2026-11-26 with phase E: 1.22 s of a job's wall time per datapoint and 4 jobs → **~3.5 days per million
datapoints** (1–3 million: ~4–11 days), if the repositories of the large run cost what the reference projects cost
per datapoint. Not measured by phase E, all adding to it: the clones and the first resolution of the dependencies of
each repository (here 0.5–7 s, Maven's local repository already filled), the repositories much larger than jsoup,
and the timeouts (each holds a job for up to 2 + 12 hours). So **about 1 to 3 weeks**. Disk: 3.9 MiB per datapoint
raw → 4–12 TB for 1–3 million datapoints (the Mac has 1.4 TiB free); with zstd -3, 53× smaller → ~80–240 GB.

## Notes from the server (things learned the hard way)

- Tokens-stage memory tracks the size of its output; the largest reference project (jsoup) peaks at ~13 GB with
  `-Xmx12g`. The runner reserves heap + 2 GiB per job.
- `tmp/` is not in git. The reference outputs of dataset v4 (`tmp/ab/v4`, 36 GB) stay on the server unless the author
  copied them; they are not needed (the corpus expected results in git are the reference).
- `tools/measure/` holds the expected-type measurement (2026-11-21); `MEASURE_SHOW_MISSED=1` lists the datapoints it
  cannot locate (a limitation of the measurement only, not of the dataset).
- macOS has `/usr/bin/time -l` (peak memory in bytes) and `unzip`, which the server lacked.
