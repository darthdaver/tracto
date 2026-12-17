# Numbers and choices of the ISSTA 2027 datasets (for the paper)

The record of how the fine-tuning and experiment datasets of the ISSTA 2027 paper are built: every choice with its
reason, every number with the file or script it comes from. The plan of the work (steps, calendar, risks) is
`docs/data-collection-issta2027.md`; this file keeps only what the paper needs. It is updated at each step; a number
still to be measured is marked **(to fill)**.

Started on 2026-11-27. The leakage cutoff is written **T = 2026-03-02** throughout.

## 1. Models and leakage cutoff

- Base models: **Qwen3.5**, dense, Apache 2.0 (0.8B, 2B, 4B and 9B released on 2026-03-02; 27B released on
  2026-02-24). Main size 9B; 2B and 27B if the calendar allows. Chosen as the newest family with a range of dense
  sizes and a cutoff that leaves about nine months of new tests. Not chosen: newer models (Qwen3.8-27B, August 2026,
  would leave about three months of tests; GLM-5.x and DeepSeek V4 are mixtures of hundreds of billions of
  parameters, too large to fine-tune with our budget) and the models of TOGLL (ICSE 2025; 110M–2.7B parameters,
  2021–2023), too old for a meaningful comparison today.
- **Cutoff T = 2026-03-02**, the latest release date of the Qwen3.5 models we use. Alibaba does not publish a training
  cutoff, and the release date is a safe upper bound: nothing written after it can be in the pretraining data.
- The same experiment set is also free of leakage for OLMo 3 (November 2025) and Apertus 1.0 (September 2025), planned
  for later experiments.
- Approaches compared, all on the same base model and the same data: the vanilla model; the model fine-tuned to write
  the whole oracle (the approach of TOGLL applied to Qwen3.5); Tracto (fine-tuned to write the oracle token by token,
  guided by the symbolic module).
- Compute: CSCS Clariden (GH200), 6,152 CHF of credits, about 9,150 GPU-hours.

## 2. Source of the repositories

- **SEART GitHub Search** (https://seart-ghs.si.usi.ch/), export of **2026-11-26** (made by the author):
  `resources/seart-github-repos-updated.csv`, **5,095 repositories**.
- Criteria of the query: main language Java; at least 100 commits (observed minimum 103), at least 10 contributors, at
  least 10 stars, at least 50 issues; **last commit on or after 2026-03-15**, two weeks after the cutoff, so that the
  projects were still active after it (observed: from 2026-03-15 to 2026-11-05). A repository whose last commit falls
  between the cutoff and 2026-03-15 would have at most two weeks of new tests.
- Each repository is pinned to the last commit SEART recorded (`lastCommitSHA`): every result is reproducible at that
  commit.
- Only this export is used. An earlier list (4,517 repositories, collected in 2025) is not used: its activity window
  ends before the cutoff, so it cannot give tests written after T.

## 3. From the export to the candidate repositories

| Filter | Removed | Left | Script |
|---|---|---|---|
| SEART export | | 5,095 | |
| Forks (a fork contains the tests of the repository it comes from) | 212 | 4,883 | `tools/gen/repo_list.py` |
| Licence not permissive (the datasets and models will be published) | 2,060 | **2,823** | `tools/gen/repo_list.py` |
| No `pom.xml` at the root of the pinned commit (the symbolic module and the experiments use Maven) | 1,251 | **1,572** | `tools/gen/generate.py select` |

- Permissive licences accepted: Apache 2.0, MIT, MIT No Attribution, BSD 0/2/3/4-Clause, BSD 3-Clause Clear, ISC, The
  Unlicense, CC0 1.0, Universal Permissive License 1.0, zlib, Boost 1.0, University of Illinois/NCSA, PostgreSQL,
  Academic Free License 3.0, Educational Community License 2.0, WTFPL, Artistic 2.0, Mulan Permissive 2.
- Not accepted: no licence (all rights reserved), "Other" (a licence GitHub does not recognize: unknown terms), GPL,
  LGPL, AGPL, EPL, MPL, EUPL, OSL, CeCILL, CC BY, CC BY-SA. A licence name in neither list stops the script.
- Licences of the 1,572 Maven repositories: Apache 2.0 1,149; MIT 337; BSD 3-Clause 40; BSD 2-Clause 22; The
  Unlicense 9; UPL 5; ECL 2; CC0 2; MIT-0 2; ISC 1; Artistic 1; Mulan 1; BSD 3-Clause Clear 1.
- The `select` check: 2,823 requests on 2026-11-26, no answer unknown.

### Descriptive statistics of the 1,572 Maven repositories

Minimum, first quartile, median, third quartile, maximum (`resources/issta2027-repositories.csv`).

| | min | Q1 | median | Q3 | max |
|---|---|---|---|---|---|
| Java lines of code (SEART `metrics`) | 0 | 9,166 | 27,012 | 74,794 | 15,323,786 |
| Commits | 104 | 600 | 1,249 | 2,746 | 111,459 |
| Contributors | 10 | 19 | 32 | 64 | 457 |
| Stars | 10 | 69 | 222 | 935 | 66,739 |
| Issues | 50 | 97 | 200 | 529 | 21,491 |
| Created | 2008-05-31 | 2014-05-16 | 2017-02-01 | 2019-12-12 | 2026-08-25 |
| Last commit (pinned) | 2026-03-16 | 2026-09-26 | 2026-10-28 | 2026-11-03 | 2026-11-05 |

885 owners (711 with a single Maven repository in the list; the largest: apache 126, jenkinsci 93, quarkiverse 26,
vert-x3 22, googleapis 20); 28 archived repositories.

## 4. Repositories created after the cutoff

- The author searched SEART for the repositories created after the cutoff with the same criteria:
  `resources/repositories-after-cutoff.csv`, 46 repositories created from 2026-03-16, all already in the export.
- In the export, 50 repositories that are not forks were created on or after T; 28 have a permissive licence; **19 are
  Maven** (18 of the author's search and `reshaprio/reshapr`, created on 2026-03-04, before the start of the search).
- Decision: they go to the experiment set only, reported also as their own group (the strongest evidence against
  leakage). `matevip/mateclaw` and `mateaix/mateclaw` appear to be the same project under two owners: counted once.
- A repository created after T can still contain older code (a project moved from elsewhere keeps its history): for
  them too, only the tests added by commits after T are targets.

## 5. The split: experiment, validation, fine-tuning

### Design (decided with the author on 2026-11-26/27)

- **Experiment set: 3 size groups × 2 JUnit versions × 20 projects = 120 projects**, plus the eligible repositories
  created after T (at most 19).
  - Size groups: the terciles of Java lines of the Maven list, **13,207 and 50,647** (524 repositories each).
  - JUnit version: JUnit 4, or Jupiter (JUnit 5 and 6, the same API). A project gets the version of most of its
    target test classes; each oracle is labelled too, because projects mix both.
  - Why JUnit version: the oracles differ (the message is the first argument in JUnit 4 and the last in Jupiter;
    `assertThrows` against `@Test(expected = ...)` or try/fail/catch; `assertAll`, `assertInstanceOf`,
    `assertIterableEquals` exist only in Jupiter; Hamcrest `assertThat` is used mostly with JUnit 4).
  - **At most 50 oracles per project** (a seeded sample), so that no project dominates (in an earlier evaluation of
    ours, one project out of 34 gave 16% of the oracles).
- **Validation set: 5 projects per group (30)**, chosen in the same way, for early stopping.
- **Fine-tuning set: all the other Maven repositories**, generated in a seeded random order balanced by size, within
  a time limit. **Every test of a fine-tuning repository is used for training**, written before or after the cutoff:
  the cutoff matters only for the targets of the experiments.
- The experiment projects are excluded entirely from the fine-tuning, their old tests included: training on a
  project's own tests would teach the model its helpers and style and inflate the results on its new tests. Their
  old tests still appear at inference, as context (the other tests of the class), as for any developer. The
  validation projects are excluded from the fine-tuning too; all their tests serve the early stopping.
- Results reported per oracle and per project; the overall figure weights the two JUnit groups by their real share in
  the list (the 50/50 design over-represents JUnit 4 in tests written after T).

### Why 120 projects

The unit of evidence is the project (the oracles of one project are alike). With a paired comparison of two
approaches across projects (two-sided, α = 0.05, power 0.8), the smallest standardized difference that can be
detected is about 0.66 with 20 projects, 0.45 with 40, 0.37 with 60 and **0.26 with 120**. With 120 projects each size
group has 40 projects and each JUnit group 60, enough to see medium differences between groups. More projects add
per-project costs (cloning, building with several JDKs, running the tests) for less and less precision, within the
deadline.

### Eligibility of an experiment or validation project

1. At least 10 oracles in **test methods added after T**, counted with the default filter below. A test method is
   *new* when its name (class and method) and its normalized body (comments, whitespace and local variable names
   aside) both did not exist in the repository at T: a moved or renamed test is not new. Test annotations as the
   module: `@Test`, `@ParameterizedTest`, `@RepeatedTest`, `@TestFactory`, `@TestTemplate`, `@Theory`.
   **Every new test method is kept in the dataset with its measures** (decided by the author on 2026-11-30): nothing
   is dropped for leakage or similarity at this stage, so that the experiments can be repeated with more or less
   restrictive filters. The measures, per oracle, in `resources/issta2027-targets.csv`:
   - `oldLines`: the lines of the method whose author or committer date is before T (`git blame -w -M -C -C`, which
     ignores whitespace changes and follows lines moved or copied from other files of the same commit): a test
     written before T and merged after it (e.g. a rebased pull request), reformatted, or moved and edited;
   - `duplicate`: the oracle, with its test prefix and local names aside, already existed in a test of the
     repository at T (a copy of an older test);
   - `seen`: the assertion alone already appeared in a test at T;
   - `similarity`, `mostSimilar`: below.

   **Default filter** (the main experiment, and the eligibility of a project): `oldLines` = 0 and not `duplicate`.
   Only oracles of JUnit 4 or Jupiter test classes count toward the 10. Test files: `*.java` under `src/test/`,
   except `src/test/resources/` and archetype templates. A repository created before T whose history starts after T
   (rewritten history), or with a test file at T that tree-sitter cannot parse, is refused (about 1% of the projects
   in a probe on 134 repositories). The history since T is fetched shallow and deepened until every boundary commit
   is dated before T.
2. It **builds and these tests pass** at the pinned commit, because the experiments run the generated oracles. JDKs
   tried: 8, 11, 17, 21, 25, 26, 27 (Amazon Corretto), the one matching the Java version the project declares first
   (21 first when none is declared). Build: `mvn clean install -DskipTests` with the flags of the correctness
   experiment; tests: `mvn test -Dtest=<targets> -DargLine= -Dmaven.test.failure.ignore=true` (as the correctness
   experiment, which blanks `argLine`), results read from the surefire reports. Whether a project is multi-module is
   recorded.
3. Its owner has a **single Maven repository** in the list (section 6).

### Similarity of the targets to the tests written before the cutoff

Decided on 2026-11-27, revised by the author on 2026-11-30. A new test that resembles the older tests of its project
(same class, same pattern, other values) is not leakage in itself: its oracle differs, and this is the usual situation
in which developers write tests (Tracto even receives the other tests of the class as context). A copy, or a test
written before T, may be. Instead of fixing one threshold now, every new test is kept with its measures, computed
during the selection (the only moment the state of the repository at T is at hand), and the experiments filter them:

- `similarity`: the largest Jaccard similarity of token multisets (local variable names normalized) between the new
  test method and a test method of the repository at T, with that method in `mostSimilar` (the measure of Allamanis,
  *The Adverse Effects of Code Duplication in Machine Learning Models of Code*, Onward! 2019, who calls near-duplicates
  the pairs at 0.7 or more);
- `seen`: the assertion alone (normalized) already appeared in a test at T (common assertions such as
  `assertEquals(0, list.size())` are expected);
- `duplicate`: the oracle and its test prefix already existed at T (a copy);
- `oldLines`: lines written or committed before T.

Planned experiments: the main one with the default filter (`oldLines` = 0, not `duplicate`); the same approaches with
stricter thresholds on `similarity` (e.g. below 0.7, below 0.5) and without `seen` oracles; the results of each approach
by similarity range. The filter is a script applied to the targets file (one row per oracle of the new tests of the
experiment and validation projects: 249,163 rows, written by `walk.py split` to `tmp/gen/issta2027/walk/targets.csv`,
sha256 `3c6cfc7b…`; not in git by the author's decision of 2026-12-03 — 77 MB, and the same evaluations give the same
bytes — kept with the selection's folder) together with the mapping of the targets to the datapoints (after the
generation). **(to fill)**: the distributions of the measures over the targets; the size of the experiment set under
each filter.

The same measures between the targets and the fine-tuning data (other repositories) are computed after the
generation (section 6, check 4, extended to near-duplicates).

### Environment of the selection and of the correctness experiment

Decided with the author on 2026-11-30. The selection builds and runs the tests on the machine where the correctness
experiment will run them (macOS 27 on Apple silicon, Maven 3.9.4, Amazon Corretto JDKs), so that a target counted as
passing can be run by the experiment:

- **No Docker.** Tests that need external services started in containers (databases or brokers through
  Testcontainers, Quarkus dev services) count as not passing; the other tests of the same projects still count.
  Reasons: such tests depend on container images pulled at run time (tags that move), on the network and on timing,
  so they are hard to reproduce; the experiment runs every generated oracle, and starting containers for each run
  would cost hours per project; they run the containers of unknown projects on the machine; and the approach targets
  the oracle of a test, which these tests do not need to show. Scope stated in the paper: tests that run without
  external services.
- **Multi-module projects are eligible** (multi-module is recorded per project); the correctness experiment's script,
  which compiles the tests of the root module only, is extended to run each target in its module before the
  experiments.
- Projects whose build refuses the operating system (e.g. a Maven enforcer rule requiring Linux:
  `tmseidel/ai-git-bot`) are refused: they could not run in the experiment either. Likewise a project that needs
  Maven 4 (`modelVersion` 4.1.0: `morphiaorg/morphia`) or Docker to build (`docker-maven-plugin`:
  `yugabyte/debezium-connector-yugabytedb`).
- **Build flags** (those of the correctness experiment, `rqs/bash/rq2_correctness_all.sh`): `-Dgpg.skip=true
  -Dsigstore.skip=true -Dspotless.check.skip=true -Dmaven.compiler.failOnWarning=false -Dcheckstyle.skip=true
  -Dlicense.skip=true -Drat.skip=true -Ddependency-check.skip=true`. `-Dsigstore.skip=true` was added on 2026-12-01
  to both: the `sign` goal of sigstore-maven-plugin opens a browser to log in and waits (`mercadopago/sdk-java` timed
  out three times, then built with JDK 11); signing is no part of building, as for gpg.
- **Libraries from a copy of Maven Central** (decided with the author on 2026-12-01; from 2026-12-03 the copy first,
  Central for what it lacks, see the end of this paragraph). On 2026-11-30, about two hours
  into the selection (~63,000 files downloaded into the local Maven repository), Maven Central started refusing our
  downloads with *429 Too Many Requests*: its consumption limits per network address, which Sonatype does not publish
  in numbers; blocks are temporary but grow up to 30 days when the traffic goes on
  (https://central.sonatype.org/faq/429-error/). The selection was stopped (the 52 projects refused meanwhile,
  labelled network failures, were evaluated again) and from then on the tools download what goes to Central from its
  copy on Google Cloud Storage (https://maven-central-eu.storage-download.googleapis.com/maven2/, refreshed 4 times a
  day; https://maven-central.storage.googleapis.com/index.html; used by Apache projects' builds; not an officially
  supported Google product), through `tools/maven-settings.xml`. The files are those of Central, and we checked it:
  the local repository was inventoried before the copy was used (79,452 files), and every file the copy gave was
  compared with the checksum Central publishes for it (`tools/gen/verify_m2.py`): the check was
  stopped by hand at 9,039 of the 64,748 candidates: 9,006 files are as on Central, 9 are missing on both, 1 had no answer and 23
  differ, none of them a wrong file of the copy. Two causes: 17 `.pom` files have the bytes of a repository the project
  declares (downloaded on 2026-12-01, when the copy was a mirror in the place of Central), and 6 jars and one sources
  jar were overwritten by the selection walk, whose `mvn clean install` writes the projects' own artifacts into
  `~/.m2` under their coordinates (a locally installed artifact would be visible to every Maven call). The author decided
  on 2026-12-04 that the large run starts from an empty local Maven repository of its own
  (`$TRACTO_MAVEN_LOCAL_REPO`), and the check runs again on that repository after the run.
  Until 2026-12-02 the copy was the only source (a mirror of Central): a file it lacked counted as a
  network failure (tried again), and the projects still refused for the network at the end were to be evaluated once
  more against Central itself, at a low rate. **From 2026-12-03 Maven asks the copy first and Central only for the
  files the copy does not give** (a 404, a late refresh, an error such as 429): the copy is a repository of a settings
  profile (id `google-central`) instead of a mirror, and Maven's order is the copy, the repositories of the project,
  Central. Central still receives the files the copy lacks and the `maven-metadata.xml` lists. A not-found is then a
  real absence (both were asked), no longer a network failure. Repositories that a project declares itself are
  contacted directly. VPNs or other ways to change our address were ruled out: Sonatype treats
  them as evading the limits.

### Selection procedure

Each size group is put in a seeded random order. Going down each order, a candidate is cloned with its history since
T and checked; an eligible candidate fills its group (size × JUnit version) until it has 20 projects, then 5 more go
to validation. Every candidate and the reason it was refused are written to a CSV file. A group that cannot be
filled is reported as it is, never filled from another group.

Candidates (Maven, created before T, owner with a single Maven repository): small 194, medium 248, large 257; plus
the 19 repositories created after T, evaluated apart.

Results (selection of 2026-11-30 to 2026-12-03, seed 20261127; size bounds 13,207 and 50,647 Java code lines; set
of every repository in `resources/issta2027-split.csv`, sha256 `71fafb3a…`):

| Group | Candidates | Examined | Eligible | JUnit 4: experiment + validation (more eligible) | Jupiter: experiment + validation (more eligible) |
|---|---|---|---|---|---|
| small | 194 | 194 | 38 | 9 + 0 (0) | 20 + 5 (4) |
| medium | 248 | 248 | 67 | 20 + 0 (0) | 20 + 5 (22) |
| large | 257 | 256 | 86 | 20 + 5 (2) | 20 + 5 (27) |

Not filled: small/JUnit 4 (9 projects; every small candidate was examined) and the validation projects of
small/JUnit 4 and medium/JUnit 4 (none; every candidate examined). One large candidate was not examined
(`eclipse-rdf4j/rdf4j`, 241st of its order: both large groups were full before it).

| Refused because | small | medium | large |
|---|---|---|---|
| fewer than 10 oracles in new tests | 140 | 153 | 109 |
| fewer than 10 oracles in new tests that pass | 4 | 4 | 13 |
| does not build with any JDK | 12 | 20 | 39 |
| does not build, with network errors in the log (see below) | 0 | 4 | 2 |
| unreadable test file at the cutoff | 0 | 0 | 6 |
| history starts after the cutoff although created before it | 0 | 0 | 1 |

The 6 refusals with network errors are not failures of our network: 4 projects need credentials for the repositories
they declare (GitHub Packages or JitPack, *401 Unauthorized*: `felleslosninger/efm-integrasjonspunkt`,
`OmniTrustILM/core`, `spiculedata/saiku`, `eiffel-community/eiffel-intelligence`), one needs Docker to build
(`yugabyte/debezium-connector-yugabytedb`), one runs integration tests against a server during the build
(`forcedotcom/dataloader`).

Oracles of the new tests that pass (default filter), experiment / validation: small JUnit 4 314 / 0, small Jupiter
1,172 / 315, medium JUnit 4 7,347 / 0, medium Jupiter 4,477 / 2,132, large JUnit 4 5,869 / 925, large Jupiter
55,341 / 49,478. Repositories created after T: 19, of which 13 experiment projects (large/Jupiter 10, medium/Jupiter
1, small/Jupiter 2; 80,245 oracles) and 6 excluded (3 with fewer than 10 oracles in new tests, 1 with fewer than 10
that pass, 1 that does not build, 1 duplicate of another: `matevip/mateclaw` of `mateaix/mateclaw`). In total: 122
experiment projects (154,765 oracles; 69 multi-module), 20 validation projects (52,850 oracles; 13 multi-module),
1,416 fine-tuning repositories, 14 excluded (the 6 above, 7 with the owner and 1 with the repository name of an
experiment or validation project).

Per experiment project the oracles are very uneven: median 103, third quartile 468, 90th percentile 1,553, maximum
42,315. Two projects hold most of the oracles of large/Jupiter: `equinor/neqsim` 42,315 of the 55,341 experiment
oracles, `labsai/eddi` 47,069 of the 49,478 validation oracles (eddi: 41 test files at T, 1,888 at the pinned
commit). Decided by the author on 2026-12-03 and 2026-12-04: the selection stays as it is and nothing is removed; in
the experiments the oracles of a project are capped and sampled for diversity (each oracle gets a *shape*: literals
and local names hidden; the sample goes through the classes, then the methods, taking the least-used shape first,
at random with a fixed seed among equals), and the results are also reported by how common the shape is. **(to fill:
the cap, the shapes per project, the size of the experiment set)**

Incidents of the selection, each found and repaired before the results above:
- Maven Central's *429* (2026-11-30): see "Libraries from a copy of Maven Central"; the 52 projects refused meanwhile
  were evaluated again.
- 8 clones failed (4 in a DNS outage, 4 with git's `shallow file has changed since we read it`: git 2.54 starts a
  background maintenance after each fetch, which rewrote that file during the next one); fetches now run with
  `maintenance.auto=false`, and the 24 projects refused for a clone or the network were evaluated again on
  2026-12-03: 5 became eligible.
- 2 projects with tens of thousands of new tests (`equinor/neqsim` 11,891, `labsai/eddi` 24,006) were refused with
  no passing test: the list of tests given to Maven (`-Dtest=…`, 610 KB and 987 KB) exceeded the operating system's
  limit for a command line, so no test ran. Such a list now goes through `.mvn/maven.config`; both were evaluated
  again on 2026-12-03 with the new tests already found (finding them took 13.3 h for neqsim) and are eligible.
  Every log of the selection was searched for the same error: no other project.
- The test runs of all the evaluated projects were searched for network errors (2026-12-03): none in a refused
  project.

## 6. No similar projects on both sides

The experiment projects are excluded entirely from the fine-tuning. Similar projects are kept apart by four checks:

1. **Owner**: experiment and validation projects only from owners with a single Maven repository in the list, so no
   repository of the same owner (which shares code, test helpers and style) is in the fine-tuning data. Measured
   alternative: one project per owner and the owner's other repositories removed from the fine-tuning would remove a
   median of 540 repositories (200 simulated selections; the large owners are picked often); the chosen rule removes
   none. The owners with a single repository are not less popular (median stars 263, against 177 for the others) and
   are spread across sizes. Exception: the repositories created after T of the same owner (`floci-io`,
   `openJiuwen-ai`: two each) all go to the experiment set.
2. **Repository name**: a fine-tuning repository with the same repository name as an experiment project is removed.
   Among the 2,823 repositories, 32 names are shared by different owners, several being the same project moved or
   copied (e.g. `linkedin/cruise-control` and `cruise-control-for-kafka/cruise-control`, `consensys/teku` and
   `Consensys-Incorporated/teku`, `facebook/soloader` and `meta/SoLoader`, `axonframework/axonframework` and
   `AxonIQ/AxonFramework`).
3. **Shared files**: the generation records a fingerprint of every Java file (after removing whitespace and comments);
   a fine-tuning repository sharing files with an experiment project is removed. **(to fill: threshold, repositories
   removed)**
4. **Duplicate datapoints**: a fine-tuning datapoint whose normalized test prefix and oracle also appear in an
   experiment project is removed. **(to fill: datapoints removed, from which repositories)**

Not guaranteed (threats to validity): a similar style between unrelated projects (same style guide, same template),
which has no measurable definition; edited copies of files, which exact fingerprints do not catch.

Threats on what counts as new (found by the final review of the selection code): seen only from the history since T,
a test deleted before T and restored after it, a commented-out test re-enabled after T, and a pull request written
before T but squash-merged after it look new; JUnit 3 tests (no annotation) migrated after T look new except for
their old lines; targets declared in abstract classes are never reported as passing (they run under the names of the
subclasses). Planned mitigation for the chosen projects: a search of the target bodies in their full history before
T, recorded as one more measure (`seenInHistory`). **(to fill)**

## 7. Scope of the oracles

- An oracle is the last assertion of a test prefix: an `assert` statement or a call to `assertAll`,
  `assertArrayEquals`, `assertDoesNotThrow`, `assertEquals`, `assertFalse`, `assertInstanceOf`, `assertIterableEquals`,
  `assertLinesMatch`, `assertNotEquals`, `assertNotNull`, `assertNotSame`, `assertNull`, `assertSame`, `assertThat`
  (JUnit 4 and Hamcrest), `assertThrows`, `assertThrowsExactly`, `assertTimeout`, `assertTimeoutPreemptively`,
  `assertTrue`, `fail` (`JUnitAssertionType`).
- Out of scope: AssertJ and Truth chains (`assertThat(x).isEqualTo(y)`); a project that uses mostly AssertJ has few
  oracles and fails eligibility 1. To state as a limit of the approach.
- The symbolic module splits each test method into one test prefix per assertion (`X_SplitTest`, `m_split_N`).

## 8. Generation of the datasets

- Symbolic module: the jar of Step 54 (commit `48914f43`; `tmp/gen/ref9.jar`, sha256 `8939c667...dca2e`), the
  configuration of dataset v4; JavaParser 3.28.2 at language level Java 26; JDK sources 8–27 for the type resolution.
- Calibration on nine reference projects (2026-11-26): 9,148 oracles datapoints, 76 minutes with 4 repositories at a
  time and a 12 GB heap; outputs compressed with zstd (level 3: 53×).
- Runner checked end to end (2026-12-03): steve, uuid, ffmpeg byte-identical to the calibration run once decompressed
  (the test statistics record the clone folder); their outputs 4.32 GB → 57.8 MB with zstd -3 (75×). Checked again on
  2026-12-04 from the code of the large run with an empty local Maven repository and an empty dependency cache: the
  same bytes, and no file of the machine's own Maven repository changed.
- The large run started on 2026-12-04 at 13:02:49 (code `483edd66`, jar sha256 `8939c667…`).
- Runner `tools/gen/generate.py run`: the Maven calls use an empty local repository of the run
  (`$TRACTO_MAVEN_LOCAL_REPO`, recorded in the manifest as `mavenLocalRepository`) and the clones ignore the machine's
  git configuration (LFS files stay pointer files); every JSON output compressed with zstd; all the contextual information kept;
  time limits of 2 hours (oracles stage) and 12 hours (tokens stage), the timeouts retried once with doubled limits; a
  manifest of the run (commit, status, jar, configuration, JDK per repository). For the 142 experiment and validation
  projects the limits are 6 hours and 48 hours (decided by the author on 2026-12-04: the limits bound the cost of the
  fine-tuning repositories; a project selected for the experiments must not be lost to them — two of them have more
  than 50,000 datapoints each).
- Order: experiment projects, validation projects, then the fine-tuning repositories (seeded random order balanced by
  size). The design gave the fine-tuning part a time limit of about 7 days, for the calendar; on 2026-12-04 the author
  put the quality before the deadline (which is not strict: a journal paper is an option), so the run may go on, and
  where it stops is decided on its daily reports and stated as a criterion: the first N repositories of the order,
  each with its status, never "what was done in 7 days" (a faster machine would do more). The runner takes the
  repositories strictly in the order of the list, and a clean stop lets those started finish.
- Incident of the run (2026-12-04, found 2.5 hours after the start, the run not stopped): the experiment project
  `jzy3d/jzy3d-api` ended `done` with 588 datapoints generated **without its dependencies** (`deps.status`
  `partial`, 0 artifacts, 27 failed, no network line). One of its modules declares a repository with the id `central`
  and another URL (`repo1.maven.org`); the POM the resolver writes then had two repositories with the id `central`,
  Maven refused it (`'repositories.repository.id' must be unique`), and the resolver took the 27 dependencies for
  missing everywhere. Fix (commits `1f240961`, `0a561c8a`): unique repository ids in that POM; a POM of the resolver
  that Maven refuses fails the repository (`dependencies resolver`) instead of a generation without dependencies; a
  cached resolution that is not complete and older than the fix is not reused. Checks: with the fix the project
  resolves completely (76 artifacts, 71 with their sources, none failed); for a project without a repeated id the
  POM of the resolver has the same bytes as before (20,000 random cases, and 2,129 more by the reviewer), so the
  repositories generated by the code of the run are those the fixed code generates. The repositories the run
  generates this way are listed from their statuses and their Maven logs and generated again with the fixed code
  **(to fill: how — a pass at the end or a new start, the author's decision — and the list)**.
- Results of the first pass: the subsection below. **(to fill after the second pass)**: repositories done, skipped,
  failed, timeout (by reason); datapoints and oracles per set; size of the datasets; time.

### First pass of the large run (2026-12-04 to 2026-12-10)

The run was stopped cleanly (a `STOP` file) on 2026-12-09 at 16:15, after four days in which nobody had looked at it;
the repositories that were running ended by 2026-12-10 03:08 (exit status 3). 631 of the 1,558 repositories of the
order have a status; the other 927 (fine-tuning) were not started.

| Set | Repositories | Done | Datapoints of the done | Failed | Timeout | Skipped | Not started |
|---|---|---|---|---|---|---|---|
| experiment | 122 | 110 (2 without a datapoint) | 130,203 | 11 | 1 | 0 | 0 |
| validation | 20 | 19 (1 without a datapoint) | 29,930 | 1 | 0 | 0 | 0 |
| fine-tuning | 1,416 | 262 (58 without a datapoint) | 110,396 | 189 | 9 | 29 | 927 |
| **total** | **1,558** | **391** | **270,529** | **201** | **10** | **29** | **927** |

The tokens datasets of the 391 done repositories are 1,037 GB of JSON (median 2.9 MB per oracle, about 99% of it the
contextual information), 21 GB on disk with zstd.

Not done, by reason, with the cause found afterwards:

| Reason | Repositories | Cause | State on 2026-12-10 |
|---|---|---|---|
| `clone` | 159 | The machine was asleep (below): every one of these clones ran across a sleep or within 10 minutes after a wake, without a network | to retry; the runner must not start a repository without a network |
| no JUnit test (skipped) | 29 | by design | — |
| `dependencies network` | 16 | repositories declared by the projects, unreachable (Maven Central answered) | to retry |
| tokens timeout | 10 | the limit counts wall-clock time: 5 lost most of it to the sleep (equinor/neqsim 20.6 of 55.9 hours; vertx-ignite, yupiik/tools-maven-plugin, yudao-cloud, apache/inlong 9 to 10.5 of 12); the tokens stage was slow (below); mock-server/mockserver spends its time on string concatenations of dozens of operands | to retry with the faster stage; limits in awake time |
| tokens `OutOfMemoryError` | 8 | the contextual information copied at every token step (below) | fixed (`d8b44f61`) |
| oracles exit status 1 | 7 | 5: a regular file named `test`, `src` or `java` taken for a source folder (fixed, `145d026d`); 2: unbounded recursion in the symbol solver of JavaParser (membrane/api-gateway, vespa-engine/vespa) | 2 open |
| `memory pressure` | 6 | stopped by the memory guard of the runner (4 stages of 12 GB on 64 GB) | to retry |
| tokens exit status 1 | 3 | an assertion that is the body of an arrow switch entry (`case X -> assertEquals(1, x);`): the splitter left the entry without a body and the class of the split test prefixes could not be parsed again | fixed (`ebba6518`); experiment projects incus-spawn, mateclaw, floci-gcp |
| oracles `OutOfMemoryError` | 2 | firebase-admin-java (reproduced in 80 s): the ~110 tests of `SyncPointTest` call one data-driven helper; inlining it makes the normalized class 79,651 lines (1,115 before) with 70 assertions per test, and the split class, one copy of the test per assertion (about 3 million lines), cannot be parsed again in 12 GiB, nor in 40 GiB (tried: 44 GB of memory, then the same error). apache/druid: not looked at yet | open: a limit on the size of a split test class (the author's decision; below) |

Among the done: 27 fine-tuning repositories (4,062 datapoints) and jzy3d-api were generated **without their
dependencies** (the incident above: the run used the code before the fix), to generate again with the fixed resolver;
17 oracles in 5 repositories were dropped by the 600-second limit of the candidate collection (13 of them in
mockserver, which timed out), a limit that depends on the speed of the machine (below: the long concatenations).

**The machine.** The run was on a laptop. With its lid closed on battery it sleeps whatever `caffeinate` asks, and
wakes for seconds every 15 minutes: 34.3 hours before the stop (2026-12-05 10:25–11:34 and 12:50–23:10; 2026-12-07
00:43–09:47 and 21:44–23:12, hibernated with the battery at 1%; 2026-12-08 10:40–20:13 and 20:53–21:52; 2026-12-09
12:26–13:49 and 14:55–15:17), and again from 18:36 on 2026-12-09. The numbers of the run that depend on time
(seconds per repository, repositories per day) include these hours.

**What a rerun gives.** A finished repository generated again from a copy of its kept clone gives the bytes of the
run for both datasets (ffmpeg-cli-wrapper: 1,555,674,844 bytes of tokens dataset): no path of the machine is in the
datasets. This is the check used for every change below: 30 finished projects (7,402 datapoints) chosen for their
variety (size, JUnit 4 and Jupiter, Java 8 to 25, Lombok, incomplete dependencies, the three sets), both stages run
again with the changed jar on a fresh copy and compared with the run byte by byte (`tmp/gen/ab/ab.sh`).

**Time of the tokens stage.** A profile (Java Flight Recorder, ffmpeg-cli-wrapper) showed 85% of the stage inside
one function that parses a source file from disk at every call: the files of the package and of the imports were
parsed again for every oracle and every token, to list the types they declare. Four changes (`df30ab16`,
`f1ca4843`, `d8b44f61`, `a343bd66`): a file read for such a lookup is parsed once in the tokens stage (which writes
no source file; the oracles stage, which writes the normalized and split test classes, is unchanged), and the
records of the contextual information are built once per declaration. On the 30 projects: tokens stage 8,281 s in
the run, 1,609 s after the changes (5.1 times faster; 1.8 to 11.9 per project; 0.22 s per oracle), 29 projects with
the bytes of the run for both datasets (the 30th in the paragraph on the reproducibility of the symbol resolution).

**Long concatenations.** The time the grammar takes to collect the candidate tokens after a partial oracle doubles
with every operand of a chain of `+` anywhere in it (a JSON document written as a concatenation of string
literals): 5 s per token step after 20 operators, 84 s after 23, the limit of 600 s after 27, where the oracle was
dropped. 76 of the 270,529 targets of the done repositories have more than 10 operators, 23 more than 20, 3 more
than 26 (the three dropped among the done). The candidates do not depend on the length of the chain, so a chain
longer than 8 operands is now cut to its last 8 before the grammar is asked (`634184e7`), instead of a rule that
drops such oracles. Checked on the 30 projects and on eight finished projects with long chains: every datapoint of
the run is unchanged, and the three dropped oracles are generated (73, 33 and 32 operators; pom-manipulation-ext,
jsqlparser, mojito). Tokens stage of pom-manipulation-ext: 11.7 hours in the run, 199 s now; mojito 9.4 hours,
1.8 hours now.

**Heap.** The `OutOfMemoryError` of paladincloud/ce was reproduced with the jar of the run (at its 26th oracle, 9
minutes): the heap of 12 GiB held 7.5 million records of methods and 10 GB of text. For every token step the stage
built again the record of each class in context (every method with its body), of the type of each candidate field
and of each called method, and kept every copy until the test class was written. With the records built once per
declaration the same stage ends in 56 minutes with the same heap (1,654 oracles; its first 13.6 MB are the bytes
the jar of the run had written). Its tokens dataset is 22 GB of JSON, 17 GB of it for one test class: the contextual
information stored in full at every step is the cost (`docs/contextual-information.md` proposes to store each
symbol once).

**Size of the split test classes.** Over the 158,471 test cases of the 355 kept clones that were split, the split
test cases of one test total 12 to 14 lines at the median, 454 to 525 at the 99th percentile, 76,167 at most among
the done repositories; the largest split class that the run processed has 121,611 lines (nom-tam-fits,
`ColumnTableTest`). `SyncPointTest` would have about 3 million: its size comes from the number of tests of the
class times the square of their assertions, not from one test. A limit on the lines of a split test class around
500,000 leaves every class of the 391 done repositories and excludes `SyncPointTest` (about 7,700 oracles, mostly
the same assertions of the helper) **(to decide with the author: the limit, and whether the whole class or only the
tests beyond it are left out; recorded in the error report in both cases)**.

**The experiment projects that were not done, generated again as a check** (copies of their kept clones, the code
of 2026-12-10, the heap of the run; not the datasets, which wait for the second pass): the five with a tokens
`OutOfMemoryError` end (paladincloud/ce 1,654 oracles in 56 minutes, opsin 839 in 6.5, dat3m 1,977 in 5.8, basex
2,088 in 8, primefaces 6,560 in 29), the three with an arrow switch entry end (incus-spawn 9,652 oracles in 60
minutes, mateclaw 6,642 in 51, floci-gcp 5,976 in 88), sparql.anything ends (79 oracles). Left: firebase-admin-java
(the limit above), anserini (stopped by the memory guard before it started: a retry), equinor/neqsim (timeout;
40,833 oracles, not generated again yet). Their JSON is large (opsin: 20 GB for 839 oracles; primefaces 57 GB): a
reader must stream it.

**Reproducibility of the symbol resolution.** For stargate/data-api the run and a rerun with the jar of the run
differ by one called method of one datapoint (`testPrefix.invokedMethods`), and the last jar by three. The cause is
in JavaParser: for some generic calls (AssertJ's `assertThat(x).as(…).isNull()`, `satisfies(e -> …)`) the result of
its symbol resolution depends on the identity hash codes of objects, which order some of its collections. With the
default of the JVM these codes follow the sequence of the objects hashed, so the result is stable for one jar in
one memory situation and moves with any change of the code or of the garbage collections. Shown by the options of
the JVM: `-XX:hashCode=0` gives the bytes of the run; with `-XX:hashCode=2` (the same code for every object) the
jar of the run and the two last jars give the same bytes, and on the 30 projects both stages take the same time or
less (0.84 to 1.04 of the time with the default, per project) and 29 give the bytes of the run (the 30th is
stargate, with the result the three jars agree on). A second case, with a later jar: wangguanquan/eec, one called method less in one
datapoint; with `-XX:hashCode=2` the jar of the run and the two later jars give the bytes of the run. Rare (2
projects of the 37 generated again with a later jar, 4 datapoints of 16,415, the called methods of the test and the
messages of the resolution errors), but the datasets are byte-reproducible only with the same jar and the same memory situation, and every
new jar can move a few of them **(to decide with the author: generate with the constant identity hash; the runner
takes it with `--jvm-option`)**. The statistics files are not
byte-reproducible in any case (an identity hash in a message, the folder of the clone in `test-stats-<id>.json`).

### Selection before the split: the checks (2026-12-11)

The second run selects the oracles before it splits the tests (design:
`docs/superpowers/specs/2026-12-11-selection-before-split-design.md`). The checks below were run on the code of commit
`35470776` (jar `tmp/gen/ab/sel1.jar`, sha256 `4eaa8745…94f2dd9`), with the constant identity hash, on 33 finished
projects of the first pass: the corpus of 29 and four more that hold shapes the 29 do not (opengeospatial/geoapi and
datasharingframework/dsf: a test case the split leaves whole; fusesource/jansi and weld/weld-testing: two test cases
with one name). 15 are experiment projects, 4 validation, 14 fine-tuning. Tools: `tools/gen/selection_ab.sh`,
`tools/gen/selection_check.py`; drivers `tmp/gen/ab/sel-off.sh`, `sel-on.sh`, `sel-again.sh`. **Three results were
open (marked below); they were settled on 2026-12-13 and checked again on 2026-12-14: see the next subsection.**

| Check of the design | Result |
|---|---|
| 1. Tests | 655 tests green (536 before the selection) |
| 2. Nothing changes without the selection | 33 of 33 projects: every dataset file byte-identical to the one of the code before (66 of 66 files), no census written |
| 3. The census is complete | 8,874 rows; the rows of split test cases are exactly the split test cases of the first pass (0 missing, 0 extra); 27 rows are test cases the split leaves whole (geoapi 1, dsf 26). Targets: 8,873 of 8,874 equal to the datapoint's. **Open (a):** 1 differs (vavr, `RedBlackTreeTest`): the assertion names its own test class, which the module renames; the census prints `…STARNormalizedTest`, the datapoint `…STARSplitTest` |
| Ranks | recomputed by the checking tool from the census alone: 4,845 eligible rows, 0 with another key, rank or selection |
| 4. A selected oracle is the oracle of a full run | 2,838 selected. Oracle datapoints: 2,838 of 2,838 equal; class records 342 of 342 equal. Tokens datapoints: 2,813 equal, 18 selected oracles have no tokens datapoint in either run, **7 differ — open (b)** |
| 5. The same again | a second run: 33 of 33 identical (census, oracles, tokens). The default identity hash: 33 of 33 identical census, and identical datasets too |
| 6. The two classes | firebase-admin-java ends: with its new tests 13,081 rows, 174 selected, `SyncPointTest` (7,630 rows in 7 groups) not split, 23 s and 39 s; with every row eligible 638 selected, `SyncPointTest` 48 copies in 16,716 lines (about 3 million in a full split), 41 s and 126 s. apache/druid: 51,479 rows in 458 groups, 2,922 selected; `FunctionTest` 4,495 rows, 24 selected, split class 3,794 lines. **Open (c):** its oracles stage then ends with a `StackOverflowError` of JavaParser in another class, after 2,556 datapoints |
| 7. Experiment and validation projects | 19 projects: the 867 oracle datapoints of new tests of the first pass are all generated (857 with a tokens datapoint) and none of another test. Three experiment projects have no row of a new test (chesslib, damap-backend, weld-testing: their new tests are in classes without a source class): nothing is generated for them, as in the first pass |

Time on the 29 projects of the corpus: oracles stage 334 s with the selection (500 s without), tokens stage 676 s
(1,345 s).

**Open (b), the 7 tokens datapoints.** In 6 (spring-addons 1, vavr 4, endive 1) the candidate class names of one
token step are the same and come in another order; in 1 (jctools) the full run also offers
`MpscCompoundQueueTestSTARSplitTest` and `…STARSplitTestPrefix`, classes the module itself generated for a test
class that the selection does not split. Cause, in the tokens stage and older than the selection: the class names
offered at a step come from a hash map of the types of the package, generated classes included, so their order and
content depend on which generated classes exist. The datasets stay reproducible (check 5); what does not hold for
these datapoints is "the same token steps as a full run".

**Open (c), druid.** The recursion is in `ResolvedReferenceType.compareConsideringTypeParameters` of JavaParser, the
same kind as membrane/api-gateway and vespa in the first pass. An `Error` is not caught per test class, so the stage
stops, writes no statistics, and the tokens stage then processes the part that was written.

Known limits, not fixed: if two test cases of one class that the split leaves whole have the same name and the same
last assertion, and the selected one fails, the other can be kept in its place without a record (none seen); a new
test is given as class and method, so the tests of two files with the same class name are both eligible (none in
the 126 experiment and validation projects of the first pass).

### Selection before the split: the three open results, settled (2026-12-13/14)

The author chose on 2026-12-13 to fix all three. The code is commits `57ee899d` (a), `74ecd41b` and `dfe0c279` (c),
`7bb51459` and `23d1e6ce` (b, Step 55: `docs/fixes/step-55-class-candidates-order.md`); jar `tmp/gen/ab/sel2.jar`,
sha256 `109f22a1…b9ecdc9`. The checks of the subsection above were run again on this jar on 2026-12-14, on the same
33 projects, with the constant identity hash. Drivers: `tmp/gen/ab/sel2-off.sh`, `sel2-steps.sh`,
`sel2-regression-corpus.sh`; the new tool is `tools/gen/candidates_check.py`.

**(a) The census names the split class.** The target of a census row is now printed with the renaming of the split,
so it is the target of the datapoint. Targets: 8,874 of 8,874 equal (was 8,873). The census of the new jar equals
the one of the jar before on 32 projects; on vavr one line differs, the row of `RedBlackTreeTest`. Group, variant,
key and rank of every row are unchanged.

**(b) The class names of a token step.** The class names offered at a step are now in alphabetical order (the order
of `String.compareTo`), in the dataset and at inference, and a class generated by the module is never offered, also
after the name of a package. So a tokens datapoint of this jar differs from the one of the first pass, in the order
of the class names and in the generated names that are gone, and in nothing else. This is checked, not assumed:

| Check | Result |
|---|---|
| Without the selection, against the code before | oracles datasets: 33 of 33 byte-identical. Tokens datasets: 8,855 datapoints compared by `candidates_check.py`; all 8,855 differ only as allowed (34,301 token steps with the class names in another order; 6 generated names removed, all in jctools); 0 other difference; 0 datapoints in one run only |
| With the selection, against a full run of the same jar | 2,838 selected oracles: oracle datapoints 2,838 of 2,838 equal; **tokens datapoints 2,820 equal, 0 different (was 7)**; 18 have no tokens datapoint in either run; class records 342 of 342 equal |
| Ranks, census complete, new tests | as before: 4,845 eligible rows, 0 with another key, rank or selection; 0 missing, 0 extra, 27 rows left whole; the 867 oracle datapoints of new tests all generated, none of another test |
| The same again | a second run and a run with the default identity hash: census, oracles and tokens identical on 33 of 33 |
| Regression corpus of the tokens stage (9 projects, 1,302 oracles) | the jar before: identical to the expected results. This jar: the status of every oracle unchanged (1,302 complete, 0 worse, 0 better), the digests of all 1,302 differ; `candidates_check.py` between the two: only allowed differences. New expected results accepted (commit `a7e31736`) |

The comparison tool sorts the front of the old list and compares; it cannot see where the class names of a step
end. As a separate diagnostic on the 34,301 changed steps: the sorted fronts hold 7,090 distinct names, all names of
classes (7,089 by their form; `mysqlJavaTypeUtil` is a class of one project), and in 33,896 steps the candidate right
after the front is the first package name.

**(c) A stack overflow no longer stops a stage.** A `StackOverflowError` is caught where an exception already was
(per test case, per class, per oracle), recorded with the class, and the stage goes on. No other `Error` is caught:
an `OutOfMemoryError` still stops the stage. apache/druid now ends: oracles stage 441 s, tokens stage 5,097 s;
51,479 rows, 2,922 selected, 2,919 oracle datapoints (2,556 before the stage stopped, with the jar before). The
three selected oracles without a datapoint are three test cases of `ProcessingBuffersSetTest`, whose processing ends
in the recursion of JavaParser; they are named in the log and in `selectedWithoutDatapoint` of the statistics. Its
tokens dataset is 16.8 GB for 2,919 oracles. firebase-admin-java: as before (174 selected, 23 s and 40 s; with
every row eligible 638 selected, 46 s and 128 s).

Tests: 675 Java tests green (655 before); Python tests of the tools: 42 + 52 + 4.

Time on the 33 projects: oracles stage 500 s with the selection (648 s without), tokens stage 1,013 s (1,864 s).

**Open at that point: an oracle that names its own test class.** The split renames the test class inside the oracle
(`RedBlackTreeTest.X` becomes `RedBlackTreeTestSTARSplitTest.X`), and a generated class is never offered as a
candidate, so the token steps of such an oracle cannot reach its target. In the first pass: 252 of 270,529 oracles
(0.09%), in 25 of 391 projects. The first idea, to offer the class of the test itself, was dropped on the same day:
next subsection.

### Selection before the split: the test's own class, the review, the new names (2026-12-14/15)

**What the author decided on 2026-12-14.** An oracle that names its own test class is not generated, and it is
reported. Offering the class as a candidate, under its generated or its original name, would show the model the
tests themselves: after the name of a class the tokens stage describes that class, with the body of every method.
Of the 252 oracles of the first pass, 175 name the class in code (fine-tuning 135, experiment 29, validation 11; 20
projects, 110 of them in yegor256/takes) and 77 only inside a string literal. The label `STAR` of the generated
classes is replaced: they are named `<Name>_NormalizedTest`, `<Name>_SplitTest` and `<Name>_SplitTestPrefix`.

**What changed in the module** (design `docs/superpowers/specs/2026-12-11-selection-before-split-design.md`, items
13 to 21; the tokens stage in `docs/fixes/step-56-own-test-class.md`):

| Item | Rule |
|---|---|
| 13 | A census row whose target names its own test class, outside literals and comments, is excluded: it stays in the census with `"excluded": "names-own-test-class"`, is not eligible and is never selected; the statistics count these rows (`assertionsExcluded`) |
| 14 | The split renames names, not text: not inside string literals and comments, and also where the old renaming missed the name (a type argument, the declaration of a generic class) |
| 15 | In the tokens stage a split test never meets its own test class: no form of the class is offered as a class name, its test methods are neither offered nor described, and no text of a datapoint names the prefix class |
| 16 | The new names of the generated classes; a file of the project that already has such a name is listed in the statistics (`generatedNamesAlreadyPresent`) |
| 17, 21 | The test prefix of a datapoint and the position of its target are found by name and signature (before: by name) |
| 18 | The stub the split writes for an overriding test case is a test method by its body, also when no copy of the test case is in the class |
| 19 | The two filters of item 15 leave the class or the method out when their own check fails |
| 20 | A class dropped at normalization is listed in the statistics of the oracles stage (`classesNotNormalized`), not only in the log |

Items 17 to 21 come from a review of all the rounds after the first one (one critical finding, one important, some
minor), fixed in one round and reviewed again.

**The checks.** 38 projects: the 33 of the subsections above and five that hold the cases (takes, drools,
jsonata4java, flagsmith, maven-jxr); the regression corpus of the tokens stage; firebase-admin-java and
apache/druid. Always with the constant identity hash, and each jar against the one before it:

| Jar | Code | Result |
|---|---|---|
| `sel3.jar` (14 Dec) | items 13 to 15 | not accepted. One oracle got worse and hundreds of datapoints lost helper methods that their tests call: a method annotated only with `@Override` was taken for a test method. The rule was made precise (item 15), and the comparison tool was given rules for the planned differences in place of lists judged by hand |
| `sel3b.jar` (14/15 Dec) | the precise rule | accepted: first table below |
| `sel3c.jar` (15 Dec) | items 17 to 21 | accepted: second table below |
| `sel4.jar` (15 Dec) | item 16, the names | accepted: third table below |

`sel3b.jar` against the jar of 2026-12-13 (`sel2.jar`):

| Check | Result |
|---|---|
| Without the selection, tokens datasets (`candidates_check.py`, the rules of Steps 55 and 56) | 10,099 datapoints compared: 9,956 changed only as allowed (the own test class and its test methods gone, the prefix class named as the split class); 143 differ only in the form of the name of their test class, in six classes (item 14); 0 other difference; 0 own test methods still offered |
| Seven generic test classes are new | the old renaming did not rename `class XTest<T …>` and the split then failed: stargate 1 class, dsf 4, drools 2. They add 111 datapoints, all in dsf (its census: 1,713 rows before, 1,824 now) |
| Without the selection, oracles datasets | every entry equal, or different only in the form of the name (the same six classes); 0 other difference |
| With the selection, against a full run of the same jar | 35 of 38 projects pass every check, the other three have no eligible row. 10,256 census rows, 111 excluded (takes 110, vavr 1); 5,959 eligible rows, 0 with another key, rank or selection; 3,434 selected oracles: oracle datapoints 3,434 of 3,434 equal; tokens datapoints 3,398 equal, 0 different, 36 in neither run; class records 466 of 466 equal; the 1,124 oracle datapoints of new tests all generated, none of another test |
| The same again | constant hash: 38 of 38 identical. Default hash: 36 of 38; the other two hold the two classes whose resolution depends on the identity hash (part 3 of the new run removes the cause) |
| Regression corpus (1,302 oracles) | the status of every oracle unchanged; 1,288 datapoints changed as allowed, 14 with the same content in another order; new expected results accepted |
| firebase-admin-java; apache/druid | 13,081 rows, 174 selected, 174 datapoints; 51,479 rows, 3 excluded, 2,922 selected, 2,919 datapoints |

`sel3c.jar` against `sel3b.jar`:

| Check | Result |
|---|---|
| Without the selection | oracles datasets: 38 of 38 byte-identical. Tokens datasets: 10,210 datapoints compared, 10,198 identical, 12 changed, each looked at step by step |
| 7 of the 12 (vavr; item 18) | the stubs of overriding test cases that have no copy in the class are no longer offered nor described (8, 2 and 3 method names in three classes) |
| 5 of the 12 (jansi `AnsiTest`, weld `ActivateScopesTest`; items 17 and 21) | classes with two or three test cases of one name. Seven of their datapoints were built with the fallback "target position not found"; five change: the parameters of the test case are now offered and described. In weld 7 target tokens of 3 datapoints were not among the candidates; now none is missing |
| With the selection | every total of the table above unchanged; the census identical on 38 of 38 |
| The same again | constant hash: 38 of 38 identical; default hash: 38 of 38 in this run |
| Regression corpus | identical to the expected results |
| firebase-admin-java; apache/druid | the same numbers (druid: oracles stage 491 s, tokens stage 4,988 s) |

`sel4.jar` against `sel3c.jar`. The outputs of the jar before are read with the three old names replaced by the new
ones. Every file is then compared byte for byte, and a tokens dataset whose bytes differ is compared datapoint by
datapoint:

| Check | Result |
|---|---|
| Census, oracles datasets, normalized and split files, statistics | equal in every run: the 38 projects without the selection, the 38 with it, firebase-admin-java, druid (druid alone: 2,131 normalized files, 1,622 split files). Two notes: one statistics file of each run holds the folder of the run inside a message; two generated files of one project have other line endings (below) |
| Tokens datasets without the selection | 10,210 datapoints: 3,845 identical, 6,365 with the same content and some records in another order, 0 other difference; 1,919 class records equal |
| Tokens datasets with the selection | 3,398 datapoints: 1,226 identical, 2,172 in another order, 0 other difference; 466 class records equal. Every total of the check of the selection is unchanged |
| firebase-admin-java | 13,081 rows, 174 selected, 174 datapoints: 18 identical, 156 in another order, 0 other difference |
| apache/druid | 51,479 rows, 3 excluded, 2,922 selected, 2,919 oracle datapoints, 2,871 tokens datapoints: 496 identical, 2,375 in another order, 0 other difference; 811 class records equal (oracles stage 477 s, tokens stage 4,964 s) |
| Regression corpus (1,302 oracles) | the status of every oracle unchanged; 657 datapoints unchanged, 29 changed only in the names, 616 in another order; new expected results accepted |
| `generatedNamesAlreadyPresent` | empty in the 78 runs of the oracles stage. No file of a project has a new suffix, neither in the repository copies of the 38 projects nor in the generated files of the large run |

What "another order" is, exactly. A last check compares the two datapoints of a pair field by field. Outside the
contextual information of a token step everything must be equal and in the same order, the candidates of the step
included. Inside it, a list that holds the same elements in another order is counted with its place, and its
elements are then compared in pairs. Only three lists are ever in another order, all three directly in an object of
the contextual information:

| List | Without the selection (10,210) | With the selection (3,398) | firebase (174) | druid (2,871) |
|---|---|---|---|---|
| `invokedMethods` | 6,349 datapoints | 2,168 | 156 | 2,369 |
| `fields` | 830 | 331 | 19 | 214 |
| `enumConstants` | 74 | 23 | 0 | 0 |

`currentClasses`, `returnClasses`, `invokedConstructors`, the lists inside a record and the candidates of a step
never move. The three lists are written in the order of a hash of names, and some of these names hold the name of
the generated class: a shorter name gives another order. So the rename changes names and nothing else in the
content; 62% of the datapoints of the 38 projects (83% in druid) have these lists in another order. Whether to
write the three lists in a fixed order (sorted) is open (the author's decision).

The line endings of two generated files. One project (id 3269075) has Windows line endings in 10 of its 15 test
files. Without the selection its split file `OutlinePaneTest_SplitTestPrefix.java` had Windows line endings before
and has Unix line endings now; with the selection the same happens to `PaginatedPaneTest_SplitTest.java`. Once the
carriage returns are removed the files are equal. The cause is in JavaParser: it detects the line ending of a text
while it reads it in blocks, and a line break cut by the end of a block is counted wrongly; the text is then
"mixed" and is printed with the line ending of the system. The module prints a class, renames it and parses the
text again, so a name three characters shorter moves which file is hit. This was already so with the jars before
(of the 42 generated files of this project 16 had Unix line endings before, 17 now). No byte of a dataset changed:
the bodies of the methods have Unix line endings in every dataset. A Javadoc text of a source with Windows line
endings keeps its carriage returns in the datasets (405 texts in this project): open, with the corrections of
JavaParser (part 3).

Selected oracles without a tokens datapoint (not new, now counted with their cause). The selection is made before
the tokens stage runs, and the tokens stage cannot build the steps of every oracle:

| | Selected | Oracle datapoints | Tokens datapoints | Not a JUnit assertion call | No candidate for a token, or another error |
|---|---|---|---|---|---|
| The 38 projects | 3,434 | 3,434 | 3,398 | 20 | 16 |
| firebase-admin-java | 174 | 174 | 174 | 0 | 0 |
| apache/druid | 2,922 | 2,919 | 2,871 | 25 | 23 |

So 87 of 6,530 selected oracles (1.3%) give no training example: 3 fail in the oracles stage (a stack overflow in
druid, which the corrections of part 3 remove) and 84 in the tokens stage. Of the 84, 45 are statements whose text
does not start with the name of a JUnit assertion (a matcher of the project such as
`DruidExceptionMatcher.assertThat(…)`, or `final IllegalStateException e = assertThrows(…)`): the census could
exclude them, and another oracle of the same group would then be selected. For the other 39 the tokens stage finds
no candidate for a token of the oracle (for example in `fail(expectedHits, results…)` or
`assertAll(() -> assertEquals(…`) or fails on it (4), which only a run of the tokens stage can tell. Open (the
author's decision).

Tests: 741 Java tests green (675 before). Python tests of the tools, all green on the final code: the three tools
of the checks 128 + 66 + 4, the runner 121, the walk 21 + 34 + 18 + 27, the resolver 30, the others 1 + 10 + 13 + 24.

**Known limits, kept and stated.**

- A test case the split leaves whole (a method annotated only with `@Override` that ends with an assertion) gives
  one datapoint: 27 of the 74,816 census rows of the 38 projects, firebase-admin-java and druid. The position of
  its target is never found, so the parameters of the method are not offered; such a datapoint is not complete when
  its target uses one. Whether to exclude these rows is open (the author's decision).
- The exclusion of item 13 is by name: an assertion that names another class with the name of its test class is
  excluded too.
- When a method of a test class cannot be resolved, the tokens stage lists the methods of the class one by one, and
  that path can list one method record more than the datapoint of a selected run has (69 datapoints in 4 classes of
  2 projects take the path; no target is involved).
- The statistics of the tokens stage are kept per test name and target: two test cases of one name share an entry.
  A class the tokens stage drops is in the log only. Both go with the new layout of the output (part 2).
- The records of the contextual information and some method candidates come in the order of a hash of names, the
  same on every run. It is not content (the candidates are shuffled when the prompt is built). A change of a name
  alone moves the records of three lists (the table of the rename above).
- 84 of 6,530 selected oracles give an oracle datapoint and no tokens datapoint (the table above).
- A generated file of a source with Windows line endings can be written with Unix line endings (above).
- 338 of the 8,855 datapoints of the 33 projects have the text of their target in a method body of their context:
  assertions that the normalization inlines from a helper method that stays described. Open.

### Leaks through the test class (2026-12-15; written for the paper)

The author asked on 2026-12-15 to keep track of everything of this round for the paper. This subsection says what
was measured, on what, which options were weighed, what was chosen and why, and what is left. All the numbers are
of the corpus of the checks: 38 projects (33 + 5), firebase-admin-java and apache/druid; 74,816 oracles in 2,808
test classes and 18,553 test cases. Of the 40 projects, 21 are experiment or validation projects (only the oracles
of their new tests are used) and 19 fine-tuning projects (up to 10 oracles per group). The final run must measure
the same on the 1,558 projects.

**What can show an oracle to the model.** A datapoint is a test prefix and one oracle to generate, with a record of
the test class, a record of the focal class and, for each token of the oracle, the context of that token (the
methods and fields the model may read). The oracle must not be readable in any of these. Four ways it was:

| Way | How many | Status |
|---|---|---|
| The oracle names its own test class (`assertEquals(FooTest.CONSTANT, x)`): writing it needs the class, which holds the other tests | 114 of 74,816 oracles (0.15%) | skipped since 2026-12-14, with the reason in the census |
| The oracle is a copy of an assertion of a helper method of the test class, and the helper is described | 22,811 (30.5%) | this subsection |
| The oracle is written in the test and also, with the same text, in another method of the class that is described (a test whose `@Test` is commented out, a helper with the same check) | 291 (0.39%); 61 of 10,210 datapoints of the full runs of the 38 projects | this subsection |
| The record of the test class lists every split test case with its body, the oracle included; a prefix that calls another test carries that test's body; the methods of a class nested in the test class were not filtered | every datapoint for the first; rare for the other two | this subsection |

**Where the copies come from.** The normalization replaces a call to a helper method of the test class with a copy
of the helper's body (the author's design: without it the oracles of a helper would never be datapoints, and a test
that only calls helpers would give none). The helper stays in the class, and the datasets described it with its
body. Measured:

| | Value |
|---|---|
| Oracles that are copies of a helper statement | 22,811 of 74,816 (30.5%) |
| Projects with such oracles | 18 of 40 |
| Helper methods they come from | 385 |
| Test cases with at least one such oracle | 1,694 of 18,553; all their oracles are copies in 1,055 |
| Distinct variants among them | 801 (28 oracles per variant; the oracles written in the tests: 15,424 variants for 52,005 oracles, 3.4 per variant) |
| The five helpers with most copies | 53% of the copies; one helper of druid: 3,933 copies |
| Among the 6,530 oracles selected before this round | 784 (12%) |

By project (the ten with most): apache/druid 12,674 of 51,479 (24.6%, 293 helpers); firebase/firebase-admin-java
9,461 of 13,081 (72.3%, 38 helpers); datasharingframework/dsf 177 of 1,824; zxing/zxing 156 of 195 (80%);
opengeospatial/geoapi 54 of 327; liquibase/liquibase-hibernate 44 of 110; apache/incubator-kie-drools 41 of 159;
stargate/data-api 38 of 137; orbinson/aem-dictionary-translator 30 of 226; gruelbox/transaction-outbox 26 of 39.

**How the copies are found.** Comparing texts is not enough: of a first count of 21,597 copies only 3,434 (16%) had
the text of a statement of their helper, even with every variable name ignored, because the normalization rewrites
the copy (the helper writes `Assert.assertEquals(…)`, the normalized test `assertEquals(…)`; variables are
renamed). So the normalization itself records the origin: every statement of the copy of a helper's body carries
the signature of the helper (in memory; the innermost helper for a helper called by a helper), and the census
writes it for each oracle (`inlinedFrom`). A statement that belongs to an argument of the call is not a copy: a
lambda the test passes to a helper, or `check(assertThrows(…))`, is the test's own text (136 oracles). The record
was checked against a second, independent one (an instrumented copy of the module that writes a comment on each
copied statement and reads it back in the census): 22,811 on both sides, the same oracle by oracle, in the 40
projects. My first counts were too low and are superseded: 338 datapoints (texts only, 14 December), 21,597 and
22,772 (two earlier versions of the instrumented copy, which missed the statements that carry a comment).

**The three options, and the choice.**

| Option | What it costs |
|---|---|
| A. Skip the oracles that are copies (and the 291 with a duplicate text). Built and measured first | eligible oracles 57,609 → 44,428; selected 6,530 → 5,903. Fine-tuning projects: 5,232 → 4,655 selected (-11%; many groups have no other oracle to take the place), 56 of 1,221 groups disappear. Experiment and validation projects: 1,298 → 1,248 (all 50 in firebase-admin-java, 174 → 124). 1,055 test cases give no datapoint |
| B. Keep them; never write the body or the Javadoc of a method of the test class that holds an assertion | the model no longer reads the body of 694 of the 7,088 methods of the test classes that are not annotated tests (9.8%; in 398 of 2,808 classes; 26% of the text of these bodies) |
| C. Keep them; hide only the helper an oracle is copied from, for that datapoint | other helpers with the same or a similar assertion stay readable; the record of the class is shared by the datapoints of a class, so the code that builds the prompt would have to hide per datapoint |

The author chose B on 2026-12-15 ("Skipping all the oracles that imply the visibility of a helper […] seems to be
a drastic choice"). Reasons recorded in the discussion:

- The oracles of helpers are real oracles; the copy gives a test that behaves the same with the oracle visible.
  Skipping them loses a kind of oracle (the checks a project groups in helpers), not only a number.
- Their weight is smaller than 30%: they are repetitive, and the ranking already brings them to 12% of the selected
  oracles.
- The experiments will compare prompts with and without the bodies of the context. A body that holds assertions
  does not measure whether context helps but whether the answer is readable: leaving these bodies out makes that
  comparison cleaner. The rule is one sentence: test code that holds assertions is never shown (the other tests are
  left out altogether, a helper with assertions is shown by its signature).
- Every helper an oracle is copied from holds an assertion (385 of 385), so B hides all of them without needing the
  origin; the origin stays recorded to report the results in two groups.
- No Javadoc is generated for a hidden method: a summary of a helper that asserts is the oracle in words, and it
  would put a text that depends on a model into the dataset. The Javadoc the developer wrote for such a method is
  hidden too.

**What is hidden, exactly** (spec item 25). For the datapoints of a test class, in every run and at inference: the
record of a method or constructor declared in that class (any of its forms) or in a type nested in it is written
without body and without Javadoc when it is a test method, or holds a call named like a JUnit assertion or an
`assert` statement. Its name, signature, parameters and return type stay, and it stays a candidate (an oracle can
call it). The places: the record of the test class (every test case; the helpers and set-up methods that hold an
assertion), the methods called by the test prefix, the context of each token. In the context the test methods stay
left out altogether, now also those of a type nested in the test class.

**What is skipped, with its reason in the census** (`excluded`): an oracle that names its own test class
(`names-own-test-class`, 114), and a method with only `@Override` that the split leaves whole
(`test-case-left-whole`, 27 of 74,816: hooks such as `checkCreated(resource)` that the tests of a base class call;
their datapoint could not offer the parameters of the method). Nothing else.

**Limits, stated.**

- The model starts every oracle with a JUnit assertion: in a class that has a fitting helper a developer would call
  the helper, the model cannot. The oracles of helpers are evaluated as the assertions the helper holds.
- An oracle copied from a helper is often one of many copies, and the earlier copies are in its prefix (one test of
  druid calls a helper more than 400 times). The limit of 10 per group bounds this in the training set; in the
  evaluation `inlinedFrom` lets the results be given for the oracles written in the tests and for the copies
  separately (firebase-admin-java: 47 of its 174 evaluation oracles are copies).
- The rule covers the test class and the types nested in it. A method of a base class of the test class, or of
  another test class, that holds an assertion is written with its body when a prefix uses it; no oracle is a copy
  of such a method. On the full runs of the 38 projects, 14 of 10,210 datapoints have the text of their oracle in a
  method of another class (JUnit's own `assertEquals(int, int)` for the oracle `assertEquals(expected, actual)`, a
  utility class, a base class). They are kept; the scan of the final datasets lists them.
- A helper called inside a `try` that the normalization flattens is not copied (older behaviour): its assertions
  are not oracles.
- The record of the test class writes each field with its initializer. A field initialized with a lambda or an
  anonymous class that holds an assertion would show it: 0 of the 7,924 fields of the 2,808 test classes of the
  corpus (4,453 have an initializer). Left as it is; the scan of the final datasets counts them.
- A token step lists the variables in scope at the oracle with their declaration. A local variable of the prefix
  declared with an assertion (`AssertionError e = assertThrows(…)`) is therefore written there too: it is a line of
  the prefix, which the datapoint shows by design, never the oracle to generate (counts in the table below).
- In the record of the test class, the stub the split leaves for a test case that overrides one of the superclass
  (`@Override`, one printing statement) is a test method too and has no body.
- The origin of an oracle is in the census (`inlinedFrom`); the datapoint itself gets the field with the new
  layout of the output (part 2).
- In the methods called by a test prefix, 56 records of the 38 full runs belong to other classes and keep a body
  that holds an assertion (a utility class of the tests, a base class): the rule does not cover them.
- A full run without a selection still builds the datapoint of a test case left whole; the final datasets are made
  with a selection.
- The list `testCases` of the class record still names the sibling split tests, with their signatures and
  annotations (`@DisplayName`, `@CsvSource`, `@Test(expected = …)`). A prompt has no use for that list; whether the
  published data keep it goes with the layout of part 2.
- druid's `RunAllFullyWidgetTest.tearDown()` is `@AfterEach @Override` and holds assertions: the module takes it
  for an overriding test case and splits it (2 selected datapoints). Older behaviour, seen in this pass. Corrected on
  2026-12-16 (the next section, point 3).

**Checked on the corpus** (the pass of 2026-12-15 with the jar of commit 978d7a75; the commits after it change
comments, tests, tools and documents only). The runs before are those of the jar with the new names (`sel4.jar`).

| Check | Result |
|---|---|
| The census, 40 projects | the same 74,816 oracles as before; the origin of each equal to the independent record (22,811 copies, 0 of unknown origin); skipped 141 (114 + 27). Eligible 57,608, selected 6,529 (6,530 before: the hook of geoapi); 39 of 40 projects have the same key, rank and selection for every oracle |
| Normalized and split files | byte-identical to the runs before: the 38 full runs and the 40 selected runs |
| Datasets against the runs before, datapoint by datapoint (a comparison tool written for this) | every difference is a body, with its Javadoc, hidden by the rule: full runs 76 of 76 datasets, selected runs 75 of 75 (geoapi apart: its selection changed), regression corpus 9 of 9. No candidate changed, no record was removed, nothing else differs, and no record that should lose its body kept it |
| Full runs, 38 projects | tokens datasets: 1,678 of 10,210 datapoints (16.4%) had such a body in the context of their token steps (20,638 method records over the steps, 5 in class records of the context). Class records: 10,348 test cases, 121 helper methods and 19 set-up methods that hold an assertion, 13 stubs of the split. Methods called by a prefix: 290 records in 154 datapoints |
| Selected runs, 40 projects | tokens datasets: 1,561 of 6,198 datapoints (25.2%); druid alone 1,145 of 2,871 (39.9%) |
| The text of the oracle in a method body the datapoint shows (scan of the tokens datasets) | full runs: 355 datapoints before, 14 now: 0 in a method of the own test class, 14 in a method of another class (the limit above), none new. Selected runs (37 datasets, 6,442 datapoints; three projects have no eligible oracle): 0 in a method of the own test class or in a method called by the prefix; 9 in a method of another class, all in one project (7 times the oracle `assertEquals(expected, actual);`, a line of JUnit's own `assertEquals`; twice `fail(e.getMessage());`, a line of a method of a test utility class) |
| The helpers the oracles are copied from | 385 helpers, 385 hold an assertion, so each is written without body and without Javadoc. The permanent check, run on every dataset of the pass alone (38 full runs, 10,210 datapoints; 37 selected runs, 6,442 datapoints): no body of a test case or with an assertion in a record of the test class, no such body among the methods called by a prefix, none in the token steps (0 in 0 datapoints, 75 of 75 datasets); the other permanent checks of the own test class (its test methods never offered, its generated names never shown) also at 0 |
| A selected run against the full run of the same code | 35 projects with something to compare: 3,433 selected oracles and 3,397 tokens datapoints the same, 0 different (36 selected oracles have no tokens datapoint in either run); the oracles of the new tests all generated, none of another test |
| Regression corpus (1,302 oracles) | the status of every oracle unchanged; 201 datapoints differ by hidden bodies only; new expected results accepted |
| Fields and variables whose initializer holds an assertion (the datasets write them with their initializer) | in the records of the test classes: 0. In the token steps, which list the variables in scope with their declaration: full runs 605 records in 105 datapoints (62 distinct declarations), every one a local variable declared in the datapoint's own prefix, which the prefix shows anyway (for example `AssertionError e = assertThrows(…)`); selected runs 1,174 records in 205 datapoints (120 distinct), the same, but for 2 fields of a production class of druid (a Java `assert` statement inside an anonymous comparator; 12 datapoints). None holds the text of the oracle of its datapoint. (Counted with any call named `assert…` or `fail`, or an `assert` statement; the check tool, which knows the JUnit names only, counts 600 and 1,084 records.) |
| Tests | 791 Java tests (741 before the round); the tools: 153 + 88 + 4 |

Cost in time: none measurable. During the pass the tokens stage looked slower (2,669 s against 2,380 s on the 38
full runs, +12%; druid 6,331 s against 4,964 s), but the machine was running two projects at a time and druid
beside them. Measured again on 2026-12-16 on a quiet machine: the code before against the new code, back to back,
one run at a time, three projects, two repetitions with the order of the two swapped:

| Project (full run) | Tokens stage before | Tokens stage now |
|---|---|---|
| 6368482 | 67 s, 68 s | 67 s, 68 s |
| 1567862 | 68 s, 68 s | 68 s, 68 s |
| 94599912 | 129 s, 128 s | 128 s, 130 s |
| Sum of the six runs | 528 s | 529 s |

The oracles stage: 87 s against 85 s in all. The twelve runs gave, file for file, the bytes of the pass of the same
code (only the folder name inside the statistics differs): with the constant identity hash the generation is
reproducible.


### Three rules of 2026-12-16: oracles that are not JUnit assertions, the order of the lists, set-up and tear-down methods (written for the paper)

Three points left open by the report on the leaks were decided by the author on 2026-12-16 and built the same day
(design items 26 to 28 of `docs/superpowers/specs/2026-12-11-selection-before-split-design.md`). The numbers are of
the 40 projects of the corpus (38 projects, firebase-admin-java, apache/druid); "before" is the code of the section
above.

**1. An oracle that does not start with a JUnit assertion is skipped, and the reason is recorded.**

For the module an assertion is a Java `assert` statement or a call whose method NAME is the name of a JUnit
assertion, whatever it is called on. The tokens stage, however, builds the token steps of an oracle only when its
first token is one of the 20 names it knows (`assertEquals`, …, `assertThat`, `fail`); for any other oracle it
writes an error and no datapoint. Until now the selection did not know this: such an oracle could be selected, and
the training example was lost with its place in the selection.

| First token of the oracle | Oracles | What it is |
|---|---|---|
| `TestEvent` | 436 | firebase: `TestEvent.assertEquals(…)`, a helper of the project with the name of a JUnit assertion |
| `DruidExceptionMatcher` | 72 | druid: `DruidExceptionMatcher.assertThat(…)` |
| `this` | 7 | `this.assertThat(() -> …, cause)`: a method of the test class |
| `ThrowableMatcher` | 7 | druid: a chain on a matcher that ends with a method named like a JUnit assertion, `ThrowableMatcher.of(…).expectMessageContains(…).assertThat(e)` |
| `org` | 7 | a JUnit assertion written with its package: repaired, see below |
| `assert` | 6 | Java `assert` statements |
| `ImmutableDruidDataSourceTestUtils` | 4 | a utility class of druid |
| `softly`, `snapshot` | 3 | a call on a variable (`softly.assertThat(…)`, `snapshot.assertAll(…)`) |
| `final`, `SegmentPublishResult` | 2 | a declaration `final … e = assertThrows(…)`; `SegmentPublishResult.fail("test")`, a call of the class under test |
| **Total** | **544 of 74,816 (0.73%)** | 8 projects; 450 are copies from a helper method; 107 were eligible, 45 selected |

- The rule: a row of the census is excluded with the reason `not-a-junit-assertion` when the first token of its
  oracle is not one of the 20 names. The first token is taken by the same function in the census and in the tokens
  stage, so the two cannot disagree. The reasons are now three, the first that applies being written:
  `test-case-left-whole`, `names-own-test-class`, `not-a-junit-assertion`.
- The seven oracles written with their package (`org.junit.Assert.assertEquals(…)`,
  `org.junit.jupiter.api.Assertions.assertTrue(…)`) are JUnit assertions. The module removes the class of an
  assertion with a text replacement, which left `org.junit.assertEquals(…)`: no Java, and no datapoint. The
  replacement now takes the package with the class. The seven are ordinary oracles again; the four of them that
  are in the 38 projects get their tokens datapoint in the full runs (the other three are in druid and firebase,
  and are not selected).
- After the change: 537 oracles carry the new reason (0.72%); 101 of them were eligible (0.18% of the eligible
  ones) and 41 were selected. Eligible oracles 57,608 → 57,500; selected 6,529 → 6,491. 14 of the 1,220 groups
  vanish: they held nothing but such oracles (`assert <comparison>`, `assertThat(<lambda>, <name>)`, the 56
  `DruidExceptionMatcher` oracles of one shape, …), so most of the 41 had no other oracle of their kind to take
  their place; 7 other oracles are newly selected.
- What it buys: with the selection the tokens stage no longer refuses any selected oracle for this cause (45
  before, 0 now), and a class whose only selected oracles were of this kind no longer leaves an empty entry in the
  datasets (3 class entries with no datapoint are gone).
- Limits. The rule reads the text: a call without qualifier to a method of the test class or of a static import
  that merely has the name of a JUnit assertion stays an oracle (as before). JUnit 3 forms
  (`junit.framework.Assert.assertEquals(…)`, `TestCase.assertEquals(…)`, `super.assertEquals(…)`) and a call with
  explicit type arguments (`Assert.<T>assertEquals(…)`) are excluded: none in the corpus. The repair assumes that
  the package written before the assertion is the JUnit of the class (true for the seven).

**2. The lists of the context of a token step are in the order of their names.**

A token step lists the methods, constructors, fields, enum constants and classes the next token can refer to. The
lists were written in the order of a hash table. When the generated classes got a shorter name (2026-12-15), the
records of 62% of the datapoints came out in another order although nothing in them had changed. The order is now
defined on what a record says, so that it can be checked on the dataset itself: methods and constructors by name,
then by signature; fields by name, then by their declaration; classes by simple name, then by package; enum
constants by name (`String.compareTo`, the same on every machine). Records that these values do not tell apart
(the same method of two classes) keep a fixed order too. The candidates of a step are not touched.

- Checked on the full runs of the 38 projects: 10,209 of the 10,210 datapoints of before are equal to the new ones
  but for the order of these lists (each list holds the same records the same number of times; the one other
  datapoint differs by the repaired text of point 1), and every one of the 875,658 lists of the new datasets is in
  the new order. Lists whose order changed: 76,156 of methods, 27,522 of fields, 13,690 of constructors, 1,921 of
  enum constants, 155 of classes.
- Cost in time: none measurable (tokens stage of the 38 full runs: 2,669 s before, 2,647 s now).
- For the prompt: a prompt builder that fills these lists into a budget of tokens in their order would now keep
  the alphabetically first names when it cuts. The order to show is a choice of the prompt (as agreed on
  2026-12-14, the lists can be shuffled or ranked there), not of the dataset.
- Not covered: the two lists of methods in the record of a TEST class (helpers; set-up and tear-down methods) are
  still in a hash order (fixed for a given class). To settle with the new layout (part 2).

**3. A set-up or tear-down method is never taken for a test.**

A method with `@Override` and no test annotation is an overriding test case for the module when its name holds
`test` or it has an assertion (the test annotation is on the method it overrides). This was asked before looking
at the life-cycle annotations, so druid's `RunAllFullyWidgetTest.tearDown()` (`@AfterEach @Override`, with
assertions) was split like a test: 7 oracles, 2 of them selected. Now a method with one of the eight life-cycle
annotations of JUnit (`@Before`, `@After`, `@BeforeClass`, `@AfterClass`, `@BeforeEach`, `@AfterEach`,
`@BeforeAll`, `@AfterAll`) and no test annotation is a set-up or tear-down method, whatever its name and its body.

- Two corrections made while it was built, both found by the reviews. (a) The module's own function "is a set-up
  or tear-down annotation" answers yes for every JUnit annotation that is not a test annotation (`@Tag`,
  `@DisplayName`, `@Disabled`, …); used for this rule it would have turned an overriding test with `@Tag` into a
  non-test, silently. The rule names the eight annotations. (b) When a method stops being a test case, the test
  cases after it in its class get a smaller ordinal, and the random key of an oracle includes that ordinal: in
  such a class the choice among the oracles can change although no oracle changed. Accepted (a key without the
  ordinal would change every key of every project); the check lists these classes.
- On the corpus: the 7 oracles of that method are gone from the census (74,816 → 74,809), and the 29 other
  oracles of its class have another key. No other class is concerned.
- A side effect that is also a correction: an overriding set-up method that was NOT taken for a test (a plain
  `@BeforeEach @Override setUp()`) was described as a helper; it is now in the set-up and tear-down methods of its
  class record. On the corpus: 9 such methods in 7 classes (1 in the full runs of the 38 projects, 8 in druid's
  selected run).
- Limits. The rule reads the method's own annotations: an overriding `setUp()` or `tearDown()` without annotation
  (JUnit 3, or the annotation only on the overridden method) that holds an assertion is still taken for a test
  (none in the corpus besides the method above, which has its annotation). To count in the final run.

**Checked on the corpus** (the pass of 2026-12-16 with the jar of commit 58c9742b; the commits after it change
tools, documents and comments only). "Before" is the pass of 2026-12-15.

| Check | Result |
|---|---|
| The census, 40 projects | 74,809 rows (the 7 of the tear-down method gone, no new row); the oracle text changed for the 7 repaired rows only; the reason of every row is the one the rule gives (none 74,131; own class 114; not a JUnit assertion 537; left whole 27); every oracle whose eligibility, key, rank or selection changed is in one of the 33 groups the round touches; 32 of 40 projects have every row unchanged |
| Statistics of the 40 selected runs | no target mismatch; the excluded oracles of the statistics equal a recount of the census; no class failure that was not there before |
| Full runs, 38 projects | the datasets as in point 2; 4 new datapoints (the repaired oracles); generated files (normalized and split classes) byte-identical; the oracles datasets differ in 3 files: the repaired texts (2 projects) and one set-up method moved between the two lists (1 project) |
| Selected runs, 40 projects | 37 datasets (three projects have no eligible oracle), 6,438 datapoints paired with those of before: 6,435 equal but for the order of the lists, every list in the new order (633,138 read). The 3 others, read: the repaired text (1), and druid's `tearDown()`, now described as a tear-down method without body in two datapoints of its class. Of one side only, 12 datapoints and 12 class entries: the repaired oracles, the oracles of the tear-down method, the oracles that entered or left the selection in the groups the round touches, and class entries without any datapoint, which are no longer written |
| A selected run against the full run of the same code | 35 projects with something to compare: 3,417 selected oracles and 3,401 tokens datapoints the same, 0 different; 16 selected oracles have no tokens datapoint in either run (36 before: the 20 of point 1 are no longer selected) |
| The permanent checks on each dataset alone | 75 datasets (38 full runs, 10,214 datapoints; 37 selected runs, 6,448 datapoints): no body of the own test class that holds an assertion, no own test method offered: 0 everywhere |
| The text of the oracle in a method body the datapoint shows | full runs: 0 in a method of the own test class, 14 in a method of another class (the same 14 as before); selected runs: 0 and 9 (the same 9). Variables of the prefix declared with an assertion: as before (605 records in the full runs, 1,179 in the selected runs; none holds the oracle of its datapoint) |
| Regression corpus (1,302 oracles) | the status of every oracle unchanged; every datapoint equal but for the order of the lists (90,408 lists, all in the new order); new expected results accepted |
| Tests | 815 Java tests (791 before the round); the tools: 121 + 156 + 4 |

Selected oracles without a tokens datapoint, after this round (the table of 2026-12-15 above, again):

| | Selected | Oracle datapoints | Tokens datapoints | Not a JUnit assertion call | No candidate for a token, or another error |
|---|---|---|---|---|---|
| The 38 projects | 3,417 | 3,417 | 3,401 | 0 | 16 |
| firebase-admin-java | 174 | 174 | 174 | 0 | 0 |
| apache/druid | 2,900 | 2,897 | 2,873 | 0 | 24 |

So 43 of 6,491 selected oracles (0.66%) give no training example, against 87 of 6,530 (1.3%) before: 3 fail in the
oracles stage (druid's stack overflow, which part 3 removes) and 40 in the tokens stage (no candidate for a token,
or another error); none for the cause of point 1. druid has one more than before in the last column: one of the
oracles newly selected in its place fails there. Time of druid's selected run: tokens stage 6,028 s (6,331 s
before).

### Part 3: two corrections of JavaParser, no carriage return, classes without a package (2026-12-16/17; written for the paper)

Design: `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`; what the module carries and the two
texts written for the JavaParser project: `docs/fixes/javaparser-corrections.md`. "Before" is the code of the
section above (jar `sel6.jar`); the corpus is the same 40 projects.

**1. Two classes of JavaParser 3.28.2 are replaced by corrected copies.** JavaParser 3.28.2 was the newest
release when this part was designed (14 December 2026); neither defect is corrected upstream. Version 3.29.0
came out on 15 December: the samples of the first defect still overflow on it; it is not adopted for the final
run (it changes by design how names are resolved in every project: a name is no longer found through another
file's static imports; adopting it is its own change, with its own comparison on the corpus).

| | The comparison that never ends | The answer that depends on the run |
|---|---|---|
| Class | `ResolvedReferenceType` | `FunctionalInterfaceLogic` |
| Defect | for a type variable whose bound has the erasure of the type compared (`<T extends Collection<X>> m(Collection<T>)`; `T extends Comparable<T>` passed where `Comparable<String>` is expected), two methods call each other until the stack is full (upstream issue 3433, open since 2021) | the abstract methods of an interface are put in a hash set of objects without `hashCode`; the first is compared with the others; depending on the order, another answer or an exception |
| Effect on the dataset | the oracles of the test case are lost: 3 selected oracles of apache/druid (`ProcessingBuffersSetTest`), which the correction gives back: every one of druid's 2,900 selected oracles now has its datapoint. The stack overflows of membrane/api-gateway and vespa-engine/vespa, the two projects that stopped in the first run, are NOT this defect (see "Three other comparisons that never end" below) | an oracle generated in one run and lost in another; measured on JavaParser alone: for `java.util.List`, 2 exceptions in 2,000 questions; the exception can be reached in some order for 31 of the 272 public interfaces of `java.base`; for an interface that redeclares an inherited method the answer itself changed (`Function.apply` 53 times, the interface's own `apply` 47 times of 100) |
| Correction | a comparison of a type with a bound that is already in progress on the thread answers "no"; the entry is a link of a chain, and leaving a comparison is one assignment, which cannot fail | the methods in a fixed order; every method tried as the candidate; among several that qualify, the one declared nearest to the interface |
| "Only what failed changes" | a comparison that ended gives the same answer: on 66,227 resolved calls of druid `processing` the answers of the correction and of 3.28.2 are the same but for the calls that overflowed | on the 272 public interfaces of `java.base` (and on 370 interfaces of the JDK sources as the module reads them) one answer for every order of the methods, equal to the one answer 3.28.2 gives where it does not throw (105 functional, 167 not) |

- Known limits of the second correction (each pinned by a test, with the answer of `javac`): JavaParser has no
  rule for a return type that is a subtype of another, and the copy does not add one. An interface that redeclares
  an inherited method with a more specific return type next to an unrelated parent that declares it with `Object`
  is answered "not functional" (it is functional); two generic parents with differently bounded `f(T)` are answered
  "functional" (they are not); between two unrelated parents at the same distance the method is chosen by name. In
  all of them 3.28.2 gave an answer that depended on the order, or an exception.
- One dependence on the identity hash is left in JavaParser, outside the copies: `getAllMethods` can keep either of
  two methods that it takes for equal (the example of JLS 9.8). And a THIRD defect of JavaParser was found by the
  check under two identity hashes (below): the methods a type declares are held in a hash set of objects without
  `hashCode`, and overloads whose printed signature is the same are taken for duplicates, the first in the order
  of the set being kept. AssertJ's `Assertions.assertThat` has four such overloads (`<T>`, `<T extends
  Throwable>`, `<T extends Comparable<? super T>>`, `<T extends AssertDelegateTarget>`), and the bound of the one
  kept is not checked against the argument. So which overload `assertThat(x)` gets depends on the order of the
  set; with the constant hash of the runs it is the first declared (right for a plain object; wrong on every run
  for an exception or a comparable value, and in a class that implements `WithAssertions`: the call that follows,
  `.hasMessage(…)`, is then not resolved and its description is missing from the context of the prefix). No oracle
  is lost by it on the corpus. Described, not corrected (the choice of an overload is the core of the resolution:
  a correction needs its own design); on the 40 clones a text search finds 134 such chains on an exception in 4
  projects and `WithAssertions` in 19 files of one project. To count in the final run.
- **Three other comparisons that never end, traced and not corrected.** The stack overflows that remain are
  three different cycles of JavaParser 3.28.2; none goes through the corrected method (no frame of it in any
  trace), none depends on the identity hash, and each has a minimal sample that overflows on plain JavaParser and
  compiles with `javac`:

  | | Where it was met | What triggers it | Upstream |
  |---|---|---|---|
  | M | membrane, `URLParamUtilTest` (the call `Request.get("/foo")`) | a file with a static `.*` import of a class that does not declare the name, before a static `.*` import of its own nested enum: the search for the name goes round the two imports (JavaParser's own guard forgets its history) | issue 5106, corrected in 3.29.0 |
  | V | vespa, `RoutingStatusApiHandlerTest` | `for (var x : List.of(x, y))` where `x` is also a field: the `x` inside the list is taken for the loop variable, whose type is the type of the list | none found |
  | W | a source file of druid (no test case of the corpus) | two different type variables, each bounded by `Comparable<? super itself>`, compared with each other | none found |

  Measured cost: on the 42 projects, 3 of about 9,900 selected oracles (membrane 3 of 1,345; vespa 0 of 2,047;
  druid 0 of 2,900; the other 39 projects 0); in the full runs of membrane and vespa, 6 test cases of 22,139
  datapoints. A sweep of every method call of membrane's 1,039 test files (71,111 calls) meets cycle M 45 times;
  of 134 test files of vespa (10,641 calls), cycle V 3 times. One guard per cycle, in the style of the first
  correction, was tried outside the pipeline: the lost test cases are then processed and no other answer of
  the 114,333 calls swept changes. Not adopted: it would add two more copied classes of the library (one of them
  on the path of every name the module resolves) for a gain under 0.05% of the oracles, and upstream has removed
  M another way. Each such case is in the log and in the statistics of the run (a selected oracle without a
  datapoint), so the final run counts them.
- Found on the way, each of which would have cost the final run silently:
  - The assembled jar held JavaParser's ORIGINAL classes, not the copies, while every test was green (the tests
    run on the compiled classes, the run on the jar). The module now has its own assembly descriptor; a tool
    checks the jar; and the program itself stops at its start unless the two classes it loaded are the copies,
    JavaParser is 3.28.2 and the line separator is `\n`.
  - The first version of the second correction chose between two qualifying methods by the alphabetical order
    of their qualified names: for an interface of a package after `java.` it returned the overridden method of
    `java.util.function.Function`, and a lambda that resolves today no longer did. Found by the task review with a
    hand-built case; `java.base` holds no such interface.
  - The check "the same datasets under two identity hashes" as planned compared the constant hash with the JVM's
    default one. The default hash is the same at every start of the JVM (a fixed seed): it is one other order, not
    a random one. The check now uses `-XX:hashCode=0`, which changes at each start.

**2. No carriage return in a generated file or in a text of a dataset.**

- Generated files: JavaParser decides the line ending of a file by counting while it reads; when a Windows line
  ending is cut by its first read (the 4,096th character), the file counts as mixed and is written with another
  line ending. Every generated class is now written with Unix line endings. On the corpus: 50 of 8,932 generated
  files change, all of one project with Windows sources, by their line endings only.
- Texts: the Javadoc of a method is the only text a record takes as it stands in a source; with Windows line
  endings it carried its carriage returns into the datasets. This was far more common than the one project first
  measured, because the Javadoc of LIBRARY sources is shown too: in the full runs of the 38 projects, 2,615 of
  10,214 tokens datapoints (25.6%; 16 projects) and 1,466 of 10,256 oracle datapoints (13 projects) held at least
  one such text. Now none: a tool (`tools/gen/cr_check.py`) reads every generated file, dataset, census and
  statistics file of a run (9,424 files on the corpus: 0 carriage returns).
- Limit: the other texts are printed by JavaParser with the line separator of the platform. The datasets are
  generated on macOS or Linux; the program refuses to start elsewhere.

**3. A class without a package.** The package of a class was cut from its qualified name at the last dot; for a
class declared without `package` this threw, and a test class or a focal class without a package failed whole in
the oracles stage (in the tokens stage such a class lost its token step, or a field of that type was dropped
without a message). Its package is now the empty text. On the 42 clones on the machine (the corpus, membrane,
vespa): 26 of 27,307 Java files under `src/test` (0.1%), in 8 projects, have no package line.
Limit: for such a class the other classes without a package are not offered as candidates (the collection of the
classes "of the same package" needs a package declaration): an oracle that names one gives no token steps. To count
in the final run.

**Checked on the corpus** (passes of 2026-12-17: the corrections with the jar of commit cd5a5cc8; the final jar,
with the check at the start, of commit eb4bfb52):

| Check | Result |
|---|---|
| The census, 40 projects | identical in every row: part 3 changes no oracle of the census and no selection |
| Full runs, 38 projects | oracle datapoints: 8,790 of 10,256 identical, 1,466 equal once the carriage returns of the texts of before are removed, 0 other; tokens datapoints: 7,599 of 10,214 identical, 2,615 equal once they are removed, 0 other. The two corrected classes change no datapoint of these projects under the constant hash |
| Selected runs | the 39 projects without druid (36 with a dataset): oracle datapoints: 3,317 of 3,591 identical, 274 equal once the carriage returns are removed, 0 other; tokens datapoints: 3,021 of 3,575 identical, 554 equal once they are removed, 0 other; no datapoint more or less. Druid (2,900 selected oracles): oracle datapoints 2,892 of 2,897 identical, 5 equal once the carriage returns are removed, 0 other; tokens datapoints 2,865 of 2,873 identical, 8 equal once they are removed, 0 other; and 3 NEW datapoints in each dataset: the three oracles of `ProcessingBuffersSetTest` that the stack overflow lost before (`assertNotNull(holder3.get())`, `assertNotNull(holder2.get().getBouncer())`, `assertNotNull(holder3.get().getBufferPool())`). With the correction every selected oracle of druid has its datapoint (2,900 of 2,900; 2,897 before) |
| Generated files (normalized and split classes), 8,932 | 8,882 identical, 50 with other line endings only |
| The permanent checks on each dataset alone; the text scan | 75 datasets (38 full runs, 10,214 datapoints; 37 selected runs, 6,451 datapoints): 0 everywhere; the oracle text in a method of the own test class: 0; in a method of another class: the same 14 and 9 as before |
| Carriage returns | 0 in the 9,424 files of the 77 output folders of the 38 projects and firebase, and 0 in the 3,749 files of druid's |
| The final jar against the jar of the corrections | the 38 projects without and with the selection, and firebase: 77 runs, 9,119 output files (census, both datasets, generated files), all identical byte for byte. The program started with JavaParser's original classes first on the class path stops at once, with a message that names the class and what to do |
| The two projects that stopped in the first run | both end, before and after part 3 (since the round that catches the error per test case, a stack overflow costs one test case, not the project). Selected runs: membrane 1,345 selected oracles, 1,342 datapoints, the same 3 lost before and after (`URLParamUtilTest`); vespa 2,047 of 2,047. Full runs: membrane 7,642 datapoints, vespa 14,497, before and after; the same 6 test cases lost to a stack overflow (membrane 5, all of `URLParamUtilTest`; vespa 1, `RoutingStatusApiHandlerTest`). The correction changes nothing in these two projects: their overflows are three other defects of JavaParser, traced below |
| Two identity hashes | each of the 38 projects with the selection, once under the constant hash and once under a hash that changes at each start (`-XX:hashCode=0`): 37 projects give the same files (2,027 files: census, both datasets, generated files); in the 38th (drools) 4 of 129 datapoints differ, in the list of the methods their prefix calls: all four by the third defect above (reproduced outside the pipeline: under the changing hash the call after `assertThat(x)` fails 6 to 13 times of 40; under the constant hash never). The runs keep the constant hash, under which every run gives the same files |
| Regression corpus (1,302 oracles) | the status of every oracle unchanged; 1,251 datapoints identical, 51 equal once the carriage returns are removed; new expected results accepted |
| Tests | 866 Java tests (815 before part 3); the tools: 156 + 121 + 4, and 20 + 23 for the two new ones |
| Time | tokens stage of the 38 full runs: 2,647 s before, 2,667 s with the corrections (+0.8%) |

### Third-party content in the datasets

The contextual information of a datapoint includes code and documentation that is not of the repository: the javadoc
of the JDK (GPLv2 with the Classpath Exception) and of JUnit (EPL), and the method bodies and javadoc of the project's
dependencies. Decided by the author on 2026-11-30: the generation records, for every repository, the coordinates of
its dependencies and the licences their POM files declare (`<run>/dependencies/<id>.tsv`), so that what is published
can be decided with the facts at hand. **(to fill: artifacts, share with a declared licence, licences found)**

## 9. Reproducibility

| File | sha256 |
|---|---|
| `resources/seart-github-repos-updated.csv` (SEART export) | `e0b76081e30d719c452f21ec467fe89ceb0dae5eda5f71b250b68cc76cd92bf4` |
| `resources/issta2027-repositories.csv` (2,823 repositories) | `3023f5a28131e94867dfc459f921ea2f32b0d63c7f6c7b137ff090ea7b859be3` |
| `resources/issta2027-maven-repositories.csv` (1,572 Maven repositories) | `8f2a1e564869a1a44b502742c303d2de6c438c7b19907083923ad102729dcd66` |
| `resources/repositories-after-cutoff.csv` (the author's search) | `cd2579544be8f082093df6a30cd586708e126cf5fab17ff4b71796e7195f8506` |
| `tools/maven-settings.xml` (copy first, from 2026-12-03) | `053e8fb755b75e8b66d678ca4d15b6aab4a16a2825f56ad058fc1a1d31aa77d7` |
| `tools/maven-settings.xml` (the copy as the only source, 2026-12-01 to 2026-12-02) | `4997afb4a564d647a6a73d7ee25ef181b7f6fee63397702a7890ca0e85701afe` |
| `tmp/gen/issta2027/m2-before-copy.tsv` (the local Maven repository before the copy; not in git) | `21293d427613660b9025c4bb00684ac65867b71cee05e1907a502eca00272f41` |

`tools/gen/repo_list.py` writes the same list byte for byte from the export. Seeds of the selection and of the order
of the run: **(to fill)**.
