# Turnip for PC games on the AYN Thor Max: design

Date: 2026-12-25. Status: draft for the owner's approval. Reviewed twice: a builder check and an adversarial review, then a coverage audit and a fact check of the rewrite. The owner has answered the frame-generation question. Three owner decisions use stated defaults until the owner corrects them (end of the doc).

Evidence tags: **[V]** means read in a primary source and re-checked. **[L]** means likely: strong inference, not yet seen on the device. **[G]** means a guess. Simulation results are labeled as simulations.

## Intent

Make Windows AAA games run faster on the owner's AYN Thor Max in the Android PC-game apps they use: GameHub first, then BannerHub, GameNative, Winlator and its forks.

The lever is the GPU driver. We ship our own build of Mesa's Turnip Vulkan driver, tuned for how these apps drive the GPU: Wine with DXVK for DX9–11 and vkd3d-proton for DX12. Repeatable benchmarks prove it faster.

**Why the driver.** GameHub is closed source, but it loads the Turnip driver as a swappable package. So does every other app on the list. A faster driver reaches all of them without touching their code.

**Why it has to be proven.** Many custom Turnip builds already exist: XiaoJi's "Rutabaga" fork (GameHub's own driver line on Snapdragon), The412Banner's daily builds, TurnipZ, Aurora, StevenMXZ's and K11MCH1's. We found no published PC-game comparisons between them [L]. Our build ships as "faster" only if it beats GameHub's default driver by the ship rule in section 6, on the same device and the same scenes.

## Expected outcome (the bet)

- The main speed change is one unmerged Mesa compiler patch, !47716. Its author measured about 1% on average across their Adreno 750 trace corpus, 3–8% in many games and up to 12% in a few. There are no A740 game numbers [V].
- **Most likely r1 result: a pooled gain of 0–3% over plain current Mesa [G, extrapolated from the A750 average].** If the A740 gain is near 1%, the likely verdict is "no proven gain": the ship test catches a true +1% only 40–47% of the time at 2% run-to-run noise (section 6).
- Whether plain current Mesa already beats GameHub's own driver is unknown either way.
- The one lever that could be large is the DX12 texture problem (vkd3d-proton #3586, section 9). Its ceiling is measured first, in week 1. If it's big, fixing it becomes r2's main job.
- "No proven gain" is a possible r1 result. The numbers get published either way.

## Facts this design rests on

| Fact | Tag |
|---|---|
| Thor Max = 16 GB AYN Thor. SoC QCS8550 (IoT version of the Snapdragon 8 Gen 2) at standard clocks. The Adreno 740 tops out at **680 MHz**; its levels are 680/615/550/475/401/348/295/220/124.8 MHz. Android 13, firmware V1.0.0.492 (2026-12-17). Top screen 1920×1080 at 120 Hz. One USB-C port, shared by charging and wired adb. | [V] |
| Mesa's device table maps chip_id 0x43050a01 to FD740: a7xx gen2, 3 MiB GMEM, without the gen3 feature `ubwc_all_formats_compatible`. | [V] |
| The Thor reports chip_id 0x43050a01 and uses UBWC mode 4. | [L] (Lineage's device tree; day 1 reads both) |
| Stock Qualcomm Vulkan driver 512.676.53 (Dec 2023). | [V] in Lineage's extraction of stock build Thor.20261211; [L] that 1.0.0.492 ships it |
| Kernel 5.15 (5.15.123-android13-8 on an earlier stock firmware), KGSL uAPI 3.14 with hwsched. | [V] kernel on the earlier firmware; [L] KGSL (Lineage's kernel source); day 1 confirms both |
| Turnip's built-in profile sets "prefer sysmem" (direct rendering, no tiling) for any app whose engine name is DXVK or vkd3d. | [V] (`00-turnip-defaults.conf`) |
| So speedups to tiled (GMEM) rendering barely touch DX games, provided the apps pass the engine name through to Turnip. | [L] (day 1 checks) |
| The KGSL sync fixes (1da50a1b syncobj merge, e984ef29 zero-timeout poll) have been in Mesa main since 2026-10-08 (MR 44838). Banner's README credits them with large DX12 gains on an Adreno 750. | [V] merge; the gain is a third-party claim |
| Banner's daily v27.0.0-20261225-r2 is built from Mesa 80b500ce. The only commits between it and our pin 31ffcd5c delete gfxstream and touch no freedreno code. Banner's build also applies three NDK r29 `sed` edits that change code, so its driver matches V0 only if V0 keeps them. | [V] (GitLab compare; Banner's build script) |
| GameHub's frame generation (libGameScopeVK) needs the Vulkan extension VK_NV_optical_flow, and only XiaoJi's fork implements it. Any driver built from upstream Mesa, ours included, would turn GameHub's frame generation off. | [L] (BannerHub's code map of GameHub 6.0; day 1 checks) |
| GameHub's default Snapdragon driver is unclear. BannerHub's server branch says Rutabaga 26.11.17; the stock setup script still lists turnip_v25.0.0_R1; the public Rutabaga mirror stops at 26.10.30. GameHub keeps its drivers in app-private storage that adb can't read without root. | [L] (day 1 reads it) |
| GameHub's Snapdragon preset uses DXVK 2.3.1-async, vkd3d-proton 2.12, FEX 20251025 and Proton 10.0 arm64x. GameHub 6.0 also hard-sets a 512 MB Mesa shader cache, shared by every driver and every game. | [L] (BannerHub's mirror and its code map of GameHub 6.0) |
| GameNative's default driver on a Turnip-capable Adreno such as the A740 is "Turnip v27.0.0-R4", with DXVK 3.2.1-gn2-1 and Proton 11.0-3 arm64ec. turnip26.0.0_R8 is only a bundled option. | [V] (GameNative source, `ContainerUtils.kt`; day 1 reads the installed build's default) |
| GameNative's scripted-launch intent drops the per-game driver choice whenever it carries a container config. Picking the driver is UI-only. | [L] (code read) |
| DXVK 3.2.1+ and current vkd3d-proton put raw and structured buffers in storage buffers on Turnip. Whether those loads are marked read-only, which !47716 needs, is unchecked. | [V] storage buffers; [L] read-only |
| vkd3d-proton (read in v2.14, v3.2 and master) creates every texture that isn't a render or depth target as "mutable format" with no format list and compression disabled. On the A740, Turnip then turns compression off and forces the LINEAR layout (`tu_image.cc` L631–689 and L712–721 at 31ffcd5c). This is vkd3d-proton issue #3586, still open. vkd3d-proton 2.12, which GameHub ships, is unchecked. | [V] code read; frame-time cost unmeasured |
| Mesa on Android reads any option from a `debug.mesa.*` system property when the environment doesn't set it, e.g. `TU_DEBUG` from `debug.mesa.tu.debug`. With `TU_DEBUG=startup`, Turnip logs "Created an instance" and every non-default driconf option. | [V] (`os_misc.c`, `tu_device.cc` at 31ffcd5c); [L] that the apps' processes can read the property |
| Android's thermal status says nothing useful on the Thor ("HAL Ready: false"). The GPU has been logged throttling from 680 to 348 MHz while the status stayed 0. GPU frequency trace events fire only when the level changes, with no starting value. | [V] |
| AYN's root daemon re-applies CPU and GPU limits per performance mode (0 Standard / 1 Performance / 2 High Performance) about every 10 s. It reads the mode from `persist.vendor.debug.mode`, which `settings put` can't set without root. Fan modes are 0 Off / 1 Quiet / 4 Smart / 5 Sport / 6 Custom. | [V] on an earlier firmware; [L] for 1.0.0.492 until day 1 checks |
| Mesa's contribution rules: AI-assisted code carries `Assisted-by: LLM`, or `Generated-by: LLM` when almost all of it is AI-generated; trivial or mechanical changes are exempt. AI shouldn't be used to generate code comments, commit messages or GitLab comments. No review bots or similar tools may be wired to MRs. `Co-authored-by` is for human co-authors only. | [V] (docs.mesa3d.org/submittingpatches.html, read 2026-12-25) |

## Goals

1. A Turnip build for the Adreno 740 that is faster than GameHub's default driver by the ship rule in section 6: a pooled gain in average FPS across the GPU-bound test configs, no config failing the regression guards, no new crashes and no new visual artifacts.
2. One release zip that loads in GameHub (stock if its importer accepts it, otherwise BannerHub v7), GameNative and Winlator.
3. A repeatable benchmark rig driven from the Mac over wireless adb, and a published results table with every config's change, its 95% interval and the p-values.
4. A measured ceiling for the DX12 texture problem (#3586), so r2 knows whether it's the big lever.

## Non-goals (r1)

- A driver written from scratch, or porting GameHub's frame generation (VK_NV_optical_flow).
- Other GPUs (the Thor Lite's Adreno 650, Adreno 8xx).
- x86 translation (Box64/FEX), and modified DXVK or vkd3d-proton builds.
- Console emulators.
- Forcing GPU clocks through kernel power hints.
- Comparisons against Qualcomm's driver, Aurora, StevenMXZ's or K11MCH1's builds.
- Runtime setting experiments, the `android-strict=false` build and the KGSL-timeline draft (!39751). All move to r2 (section 8).

## Anti-goals

- Faster in a benchmark but glitching or crashing in real play.
- Speed claims without the baseline comparisons and noise numbers, or against drivers we didn't measure.
- Closed patches. Mesa is MIT-licensed and everything stays open.

## Constraints

- **Device:** the owner's Thor Max. adb runs over Wi-Fi (wireless debugging, no root needed), because the single USB-C port must carry the charger. adb isn't installed on the Mac yet.
- **Games:** only ones the owner owns or buys. Built-in benchmarks are required.
- **Time:** 1–2 weeks to r1. That holds only if most benchmark runs go overnight, unattended (section 10).
- **Authorship:** in our repo, every commit and PR goes under the owner's name, and nothing mentions the tools or plugins used. Mesa's own rules apply to upstream work (section 11).
- **Cost:** no paid services. CI runs on GitHub Actions' free tier in a public repo on the owner's account.

## Approaches considered

| Approach | Trade-off | Status |
|---|---|---|
| **A. Pinned Mesa main plus selected unmerged MRs, each kept only on evidence** | Most likely to give real gains soon. Depends on upstream's pending work. | **Main path.** r1 carries one speed MR (!47716). |
| B. Rewrite Turnip's choice between tiled (GMEM) and direct (sysmem) rendering for PC-game frames | Most original. The research weakened it: DX games are pinned to sysmem by Turnip's own profile, if the engine name gets through. | Reduced to one r2 experiment (`TU_AUTOTUNE_ALGO=profiled`) |
| C. Per-game driver profiles only | Safest. One game at a time, limited to existing settings. | r2, only for settings that measurably win |

The owner confirms the approach by approving this document.

## Design

### 1. Baselines, and where each is measured

| Driver | Role | Measured in |
|---|---|---|
| **GameHub's default** (likely Rutabaga 26.11.17, possibly turnip_v25.0.0_R1; day 1 reads it) | The bar. Decides the "faster" claim. | GameHub |
| **V0** (ours: pinned Mesa main, no MRs) | Plain current Mesa. Decides whether !47716 is worth carrying. | GameHub |
| GameNative's default (Turnip v27.0.0-R4 in current GameNative; day 1 reads the installed one) | Descriptive only: never decides or blocks | GameNative |

Banner's daily is the day-1 plumbing test, not a separate arm: its Mesa source differs from our pin only by gfxstream deletions. The release notes claim results only against the drivers in this table.

### 2. Build variants

All variants come from one pinned Mesa commit.

| Variant | Contents | Question it answers |
|---|---|---|
| **V0** | Mesa main at the pin | Baseline |
| **V1** (ship candidate) | V0 + **!47716** (ir3 balances read-only buffer loads between two hardware paths) | Does !47716 win on the A740? |
| V1-dbg (never released) | V1 plus a log of how many shaders !47716's pass changed | Does !47716 fire at all on GameHub's DXVK 2.3.1 and vkd3d-proton 2.12? |
| V0-tile (never released) | V0 without the forced-linear step for mutable textures with no format list (`tu_image.cc` L681–684 at 31ffcd5c). Those textures stay tiled, still uncompressed. | The most a Turnip-side tiling fix could gain |
| V0-ubwc (never released) | V0-tile that also skips the compression switch-offs at L675 and L712–721, so those textures are tiled and compressed | The most the whole #3586 problem costs |

The two #3586 variants ignore correctness: they can render wrong, and their screenshots don't count. Each logs once per run how many textures took the changed path.

**Carried only on evidence:**
- !47740 and !47665 fix crashes in DX12 games with huge pipeline or shader counts (!47665's case was on an A840). !47572 fixes pipeline memory sizing and underallocation.
- !47417 + !47371 fix LRZ (early depth rejection). !47417 can only cost speed, and !47371 is marked `Generated-by: LLM`.
- One of these comes in only if a test game or one of the owner's games shows the crash or glitch it fixes. It then has to fix that game and pass the per-config guards against the candidate on that game and 2 core configs (5 vs 5, days 11–12). Otherwise it stays out, and the notes say why.

**Moved to r2:** `-Dandroid-strict=false`, which exposes unified_image_layouts, maintenance8/9, robustness2 and depth_clamp_zero_one. Also draft !39751 (KGSL timelines): a prototype that fails the strict apply. Lineage's Thor kernel header defines the timeline ioctls, and the stock kernel very likely does too [L].

**Parked:** !46729 (tessellation in GMEM: no effect under the DX sysmem profile, unless day 1 shows the profile doesn't apply), !43714 (failing CI), !35610 (conflicts), !46204, !45146, !46400, !47479, !47732.

MR discovery covers the labels `turnip`, `ir3` and `freedreno`. !47716 carries only `ir3`.

### 3. Build pipeline (CI)

- **Host:** GitHub Actions, pinned to `ubuntu-24.04` (`ubuntu-latest` now resolves to 26.04). About 4–6 min per variant.
- **Tools:** NDK r29; meson 1.12.1 from pip, with mako, pyyaml and packaging; flex, bison and glslang-tools from apt.
- **Compiler target API 33** (Android 13), with the wrapper pinned explicitly (`aarch64-linux-android33-clang`). Never use a fallback chain: API 36 pulls in libc symbols Android 13 lacks.
- **Meson options:** `-Dplatforms=android -Dplatform-sdk-version=36 -Dandroid-stub=true -Dandroid-libbacktrace=disabled -Dandroid-strict=true -Dfreedreno-kmds=kgsl -Dvulkan-drivers=freedreno -Dgallium-drivers= -Degl=disabled -Dvulkan-beta=true -Dvideo-codecs= -Dbuildtype=release -Db_ndebug=true -Dstrip=true`. Each `-D` exactly once. No LTO: Mesa refuses `b_lto`, and release is already -O3.
- **Mesa pin:** upstream CI never builds Android with the KGSL backend, so main can break for exactly this configuration. Pin to a commit that a community daily (Banner's) compiled green, and record it.
- **Patches:** fetch each MR's `.patch`, run `git apply --check`, then apply. Any rejected hunk fails the job. Record each MR number and its head SHA in meta.json.
- **NDK r29 edits:** community builds run three `sed` edits that change code on current main. One CI run with them and one without decides whether we keep them.
- **Build identity:** set `MESA_GIT_SHA1_OVERRIDE` per build to a 10-character tag: the pin's first 6 SHA characters, 2 for the variant and 2 for the CI run in base 36 (for example `31ffcdv101`). Without it, every variant reports the same SHA. Add one log line at driver load that prints the tag. Section 5 says how each run is checked.
- **Gates on the `.so`:**
  - It must export `HMI`.
  - `DT_NEEDED` may contain only bionic system libraries: libc, libm, libdl, liblog, libz, libsync, libnativewindow, libhardware.
  - No libc symbol-version node above `LIBC_T` (API 33).
  - It must carry an ELF build-id, because Turnip's shader-cache key derives from it.

### 4. Release zip format

The format is the same for every importer [V, read in each app's code; GameHub 7.0.0's own importer still unknown]:

- **Contents:** exactly two files at the root, `libvulkan_freedreno.so` and `meta.json`. No folders, no `__MACOSX`. Total under 128 MiB.
- **File name:** ASCII, contains "Turnip" (BannerHub picks the package type from the name) and the build tag, so no two builds share a name. Template: `Turnip-ThorMax-<tag>-<yyyymmdd>.zip`.
- **meta.json:**

  ```json
  {"schemaVersion": 1, "name": "Turnip ThorMax <tag>",
   "description": "Mesa main <sha>; MRs: <list with head SHAs>; NDK r29 api33; sdk36",
   "author": "<owner>", "packageVersion": "<CI run>", "vendor": "Mesa",
   "driverVersion": "Vulkan 1.4.<header> Mesa <ver>-<tag>", "minApi": 33,
   "libraryName": "libvulkan_freedreno.so"}
  ```

  - `name` changes on every CI run, because five of the apps refuse a duplicate or silently keep the old install.
  - `minApi` is 33 because the build targets API 33. A lower value would let older Android versions install a driver that may not load.
  - Never add `kind` or `type`.

### 5. Where it runs

| App | How our zip loads | Role in r1 |
|---|---|---|
| GameHub 7.0.0 (stock) | Native driver-zip import; its checks are undocumented | **Decision app**, if it accepts our zip |
| BannerHub v7 (GameHub 7.0.0 base) | Banner Tools > Components | Decision app if stock GameHub refuses the zip |
| GameNative (bionic containers) | Settings > Driver Manager > import | Confirmation (below) |
| Winlator official 11.3 | Vortek > Adrenotools driver > install from file | Load test |
| Winlator Cmod / Bionic / Ludashi | AdrenoTools screen > install (flat zip) | Load test, if installed |
| WinNative | Its own driver settings > Install (.zip picker; the strictest checks) | Load test, if installed |

- **The decision is measured in GameHub**, the owner's main app, on GameHub's default preset for each game (recorded). One GameHub package is used for every run. BannerHub runs under spoofed package names, which can change clocks [L].
- **Frame generation is off** in every run, for every driver.
- **GameNative confirmation:** the candidate against GameNative's default on 2 configs, 5 vs 5 each, on GameNative's own default stack (recorded). It's reported either way and never decides. If its pooled change is negative, the notes say the candidate isn't faster in GameNative.
- **Identity check on every run:**
  - `debug.mesa.tu.debug` is set to `startup` from adb for the whole project. If an app sets `TU_DEBUG` itself, the app's value wins; day 1 notes that.
  - A run is valid only if logcat shows Turnip's "Created an instance" line, plus the expected tag for our builds, or no tag of ours for a baseline.
  - No Turnip line means the stock Qualcomm driver ran, and the run is void.
  - If an app's process can't read the property, the fallback is `DXVK_HUD=devinfo` on each warm-up run for DX11 configs, and vkd3d-proton's own log for DX12 configs [L]. A run with neither is void.

### 6. Benchmark protocol

**Device state, fixed and logged per run:**
- firmware 1.0.0.492
- charger in the USB-C port, charging separation on; wireless adb with the Wi-Fi state identical across runs; the `dumpsys battery` power source logged
- performance mode 2 (High Performance) and fan mode 5 (Sport), set by the owner in AYN's UI. The daemon reads the performance mode from a root-only property; whether `settings put` alone changes the fan mode is unchecked. The rig only logs them.
- 120 Hz mode, bottom screen off
- the app's FPS limiters, power caps and display settings (including GameHub's flip/direct-rendering option) fixed for every run; identical settings and env vars for every driver
- frame generation off

**Measurement, no root needed:**
- **Primary:** a Perfetto trace started from the Mac while the GPU is idle at the home screen, before the game launches, so the first GPU frequency change is captured. It records per-frame present times (`android.surfaceflinger.frame`), GPU and CPU frequency, and thermal tracepoints, all on one clock. AOSP 13 allows this on user builds [L].
- **Fallback:** a `dumpsys SurfaceFlinger --latency '<layer>'` poll every 0.5 s. The latency buffer keeps only 127 frames, so the parser checks for gaps.
- **Day-1 validity check, per app:** on one benchmark run per game, the window FPS from the trace must match the `--latency` poll within 1% and the game's own results-screen average within 2%. GameHub's rendering path (its X server and its frame-generation layer) is closed source and may not produce one present per game frame. If an app fails this check, its metric becomes the game's own reported average FPS, read from a results-screen screencap taken after the window closes.
- **Metric:** per-run **average FPS**, meaning frames presented divided by elapsed time, over the benchmark window: from the first present after the benchmark's loading gap to the last present before the results screen, checked against the benchmark's known length.
  - The 1% low is a regression guard only. It's expected to be far noisier than average FPS: about 8% run to run in a toy simulation with assumed jitter [G]. The A/A runs measure the real figure.
  - Median frame time can't be used: presents snap to the display's refresh ticks, so it doesn't move with small speedups [L: simulation].
- **Stats:** `frame_stats.py` exists, passes its self-test and outputs avg_fps and low1_fps. On day 0 it's copied from `/private/tmp/claude-501/s/413795560968/scratchpad/research/bench-method/scripts/frame_stats.py` (a scratch folder a reboot can wipe) into the project repo, where it gains the pooled test and the guards.

**Run rules:**
1. **Resolution:** every config runs at 1080p, the top screen's native resolution, with in-game settings fixed per game. On days 2–3 each config also runs at 720p with V0, 2 runs per resolution. A config counts as GPU-bound only if its 720p average is at least 20% above its 1080p average [my call]. The others are CPU- or translation-bound: they're reported separately and not compared.
2. **Enough configs:** the decision needs at least 4 GPU-bound configs. If fewer pass, reserves are promoted in order: Shadow of War (GOG copy), then HITMAN WoA. A promoted reserve downloads on night 3, gets its resolution screen first on day 4, and its sitting runs last.
3. **Order:** all drivers in one comparison run in one sitting. Each driver gets one untimed warm-up. The measured runs, 5 per driver, follow a position-balanced order: ABC CBA BAC CBA ACB for three drivers (each driver's positions sum to 40), AB BA AB BA AB for two. Letters are assigned to drivers at random per config and recorded.
4. **Warm caches only:** every measured run starts with its driver's shader cache warm for that game. Each build has its own cache key, and GameHub 6.0 caps the Mesa cache at 512 MB shared by all drivers and games [L]. Day 1 checks whether GameHub's per-game settings can raise `MESA_SHADER_CACHE_MAX_SIZE` to 4 GB. If they can, rule 3 applies as written. If not, each driver's 5 measured runs follow its own warm-up as one block, and the block order rotates across configs (ABC, BCA, CAB, …), so drift averages out in the pooled test. Never run the matrix cold.
5. **Rig check (A/A):** on days 2–3, one driver runs against itself on 2 configs, 5 vs 5. The pooled test must not fire. With no real difference it fires (p < 0.05 in either direction) about 5% of the time, so if it fires, repeat it once. If it fires again, stop and fix the rig (cool-down, order, identity) before day 4.
6. **Cool-down** to a fixed start temperature before each run, using the thermal zones that day 1 finds readable.
7. **Throttle check:**
   - The trace gives each run's time-weighted mean GPU clock over its window, logged with the results.
   - Discard and rerun any run whose mean clock is more than 2% below its sitting's median.
   - Report discards per driver. If one driver accounts for most of a sitting's discards, keep its runs and flag a heat effect instead of rerunning: a driver that runs hotter pays a real cost.
   - A run with no frequency event counts as 680 MHz throughout only if day 1 shows mode 2 holding the GPU at 680 MHz. Otherwise it's void.
   - If `/sys/class/thermal/cooling_device*/cur_state` is readable (day 1), the GPU cooling state is logged too.
8. **Screencaps only in separate untimed runs** (see "Correctness" below).

**Ship rule (fixed before the first measured run):**
- **Pooled test:**
  - The statistic is the mean, across the GPU-bound configs, of each config's % change in average FPS.
  - Its p-value comes from a permutation test that shuffles driver labels only within each config.
  - A win needs a two-sided p < 0.05 and a positive mean.
  - Simulation (5 runs per driver, the same true gain in every config, independent Gaussian run noise, no drift; 2,000 trials per cell): a true +2% gain is caught 98% of the time with 6 configs at 2% run noise (73% at 3% noise), 93% (66%) with 5 configs and 88% (54%) with 4. At a true +1%, those drop to 47% (26%), 40% (20%) and 34% (16%). False wins: 2–3%.
- **Per-config guards, screen then confirm:**
  - In each config, the candidate is compared with the baseline on two measures. Average FPS: the screen fires if the candidate's mean is more than 2% lower with a one-sided permutation p < 0.05. 1% low: the same with a 5% threshold.
  - When a screen fires, that config's sitting is rerun with fresh runs. The config fails only if the same screen fires again on the rerun alone.
  - Simulation (4,000 trials per cell): with no real change, a check fails by chance 0.1–0.3% of the time, so about 5–7% across all 24 checks of a release (6 configs × 2 measures × 2 comparisons). A true 5% drop in average FPS is caught 95% of the time at 2% run noise (58% at 3%), and a true 3% drop 44% of the time (18%). The 1% low check catches a true 15% drop 71% of the time at the assumed 8% noise.
- **Decisions:**
  - The candidate is V1 if V1 wins the pooled test against V0 and passes every guard against it. Otherwise it's V0.
  - The candidate is released as "faster than GameHub's default" only if it also wins the pooled test against that driver, passes every guard against it, and shows no blocker.
  - A candidate that fails the "faster" test but passes every guard and shows no blocker ships as experimental. Otherwise no zip ships. The notes say which and why.
  - **Blockers:** a crash, a hang, a device-lost error, or a visible artifact in the candidate's screencaps (missing or corrupt geometry or textures, flicker) that GameHub's default doesn't show in the same scene. The owner judges artifacts.

**Correctness:**
- One untimed run per driver per config takes screencaps anchored to the benchmark start and the results screen. They're compared side by side.
- logcat is scanned for device-lost and hang lines from DXVK, vkd3d-proton and Turnip.
- On day 1, try `adb shell dmesg` and `adb logcat -b kernel -d` for KGSL faults, including the "CP: AHB bus error" spam seen with Turnip on the Thor. If both are denied, the notes say kernel faults went unchecked.
- The owner's own games are covered by owner decision 4. The notes list the games and APIs the correctness pass covered.

### 7. Test games

A config is one game on one API. Rise of the Tomb Raider counts twice, so the core set is 6 configs.

| Game | API | Benchmark |
|---|---|---|
| Tomb Raider (2013) | DX11 (32-bit) | Built in; starts from a command-line switch |
| Shadow of the Tomb Raider (**free demo**) | DX12 | Built into the demo; the results screen also shows "GPU Bound %" (recorded) |
| Rise of the Tomb Raider | DX11 and DX12 | Built in; same scenes on DXVK and on vkd3d-proton |
| Metro 2033 Redux | DX11 | `metro_benchmark.exe`, which has a tessellation setting [L] |
| Batman: Arkham Knight | DX11 (UE3) | PC Performance Test |

- **Cost on Steam today [V: Steam prices, 2026-12-25]:** Tomb Raider GOTY $1.99, Rise $2.99, Shadow Definitive $3.99 (or the free demo), Arkham Knight $3.99, Metro 2033 Redux $1.99. That's $10.96 with the demo, $14.95 without. Reserves: Shadow of War $4.99 on Steam (GOG price unchecked) and HITMAN WoA $2.99. Installs are 12–70 GB each; Shadow of War was reported at 107 GB on a Thor.
- **Do they run on this class of device?** The Thor Pro community database rates Arkham Knight, Tomb Raider and Shadow of War GOOD, and Shadow of the Tomb Raider and HITMAN WoA MIXED. Rise has only a YouTube report, and Metro 2033 Redux only an ambiguous "Metro Redux" entry [V]. That each core game runs on the Thor Max is [L]; days 2–3 find out.
- Each config's software stack is frozen and recorded for the whole project: app build, Proton/Wine, FEX or Box64 build and preset, DXVK and vkd3d-proton versions. Only the driver zip changes.

### 8. Moved to r2: runtime experiments

Run in GameNative, which takes per-container env vars, on the r1 winner:
- `TU_AUTOTUNE_ALGO=profiled` against the DX default, prefer_sysmem. This is approach B's cheap test.
- `IR3_SHADER_DEBUG=nopreamble` and `noearlypreamble`.
- The `android-strict=false` build and !39751.

Two rules carry over, so they aren't relearned:
- `IR3_SHADER_DEBUG` is part of the pipeline key, so switching it needs no cache wipe.
- `FD_DEV_FEATURES` switches (such as !47716's `balance_ssbo_loads`) aren't in any cache key. Wipe the Mesa, DXVK and vkd3d caches at every switch and re-warm. Set those names only on builds that carry the MR, because an unknown name makes the driver exit.

Dropped: the UBWC-hint experiment (Mesa's A740 entry says blobs of this generation don't set the hint) and removing GameNative's `TU_DEBUG=noconform` (it already does nothing).

### 9. The vkd3d-proton texture problem (#3586): ceiling first, then decide

- **Size it** in the first sittings of days 4–5: V0, V0-tile and V0-ubwc on the 2 DX12 configs (Shadow of the Tomb Raider, Rise of the Tomb Raider on DX12), 5 runs each, under the same rules and on GameHub's vkd3d-proton.
- V0-tile's gain is the most a Turnip-side tiling fix could recover. V0-ubwc's gain is the most the whole problem costs; a vkd3d-proton fix (format lists, compression allowed) could recover part of it. Both are ceilings.
- A result is "inside the noise" if the pooled 2-config test gives p ≥ 0.05 or a mean gain under 2%. A null V0-tile closes option (a). A null V0-ubwc closes #3586 for us. If V0-ubwc crashes or hangs, that's recorded and V0-tile stands alone.
- **Then decide with the owner between:**
  - **(a)** a Turnip-side change in our driver, keeping the tiled layout where that's provably safe;
  - **(b)** a patched vkd3d-proton package shipped next to the driver;
  - **(c)** a report to vkd3d-proton with A740 numbers only.

### 10. Milestones

Budget: 8 min per run (launch under translation, load, benchmark, exit, cool-down). Run counts include warm-ups.

| Days | Work | Runs | Owner's hands |
|---|---|---|---|
| 0 | The owner buys and downloads the test games. `frame_stats.py` is copied into the repo. | — | ~1 h, plus downloads |
| 1 | Wireless adb from the Mac. Device facts: chip_id and UBWC mode; kernel; the firmware's mode and fan codes; which GameHub package and version; GameHub's default driver and whether a copy can be pulled; whether GameHub sets the driver per game; whether it has per-game env vars and can raise the Mesa cache size; `perfetto --query`; readable thermal and cooling nodes; kernel-log access; SurfaceFlinger layer names. Set `debug.mesa.tu.debug=startup` and confirm Turnip's startup lines reach logcat. Check that the DX profile's `prefer_sysmem` option shows up for one DXVK game and one vkd3d game; if it doesn't, !46729 and approach B come back for r2. Import Banner's daily into GameHub (stock, else BannerHub v7), GameNative and Winlator. Check whether frame generation turns off with Banner's daily, and word the release note from that. Probe driving GameHub over adb (`input` taps plus `uiautomator dump`) for driver switches and launches. Check that GameHub can launch `metro_benchmark.exe` and pass Tomb Raider's benchmark switch; if not, those benchmarks start from the game menus. Run the metric validity check (section 6) on each game. | ~10 | ~3 h |
| 2–3 | CI builds V0, V1, V1-dbg, V0-tile and V0-ubwc with the gates and tags. Bench scripts. Resolution screen: 6 configs × 2 resolutions × 2 runs, plus warm-ups. V1-dbg once per config: if !47716 changes no shader anywhere, V1 leaves the matrix and the notes say why. A/A rig check: 2 configs × 10 runs, plus warm-ups. The owner's named games, if any, once on V0 and once on GameHub's default. | 58 | ~1 h |
| 4–8 | First the #3586 sittings: 2 DX12 configs × 3 variants × 5, plus warm-ups (36). Then the core matrix in GameHub: up to 6 configs × {GameHub's default, V0, V1} × 5, plus warm-ups (108). Mostly overnight. | 144 | ~30 min a day |
| 9–10 | GameNative confirmation: 2 configs × 2 drivers × 5, plus warm-ups (24). Correctness runs with screencaps, one per driver per config (18). | 42 | ~2 h |
| 11–12 | Guard reruns, throttle reruns and carried-fix tests, if any. Decisions by the ship rule. The #3586 decision with the owner. | reruns | ~30 min |
| 13–14 | Release r1: zip, results table, notes. Load the release zip in GameHub, GameNative and Winlator 11.3 (and the forks, if installed), launch one game in each, and list pass/fail in the notes. | ~4 | ~1 h |

Total: about 260 runs, or about 34 h of device time, before reruns. That fits two weeks only if most of it runs unattended overnight. If GameHub can't be driven over adb, every driver switch needs the owner's hands (about 10 per config), and r1 takes 3–4 weeks. To save time, the set never drops below rule 2's 4 GPU-bound configs; the calendar moves instead.

### 11. Release and upstream

- A GitHub repo on the owner's account containing the CI workflow, the patch list, the bench rig, results CSVs and a generated results table.
- Each release carries the candidate's zip. Its notes list:
  - the pin, the build tag, and the MRs with head SHAs
  - the drivers compared
  - every config's % change with its 95% interval, and the pooled p-values
  - any config whose mean dropped more than 2%
  - the CPU-bound configs, which weren't compared
  - the games and APIs the correctness pass covered
  - the frame-generation line, worded from the day-1 check. For example: "GameHub's frame generation doesn't work with this driver. Keep GameHub's own driver on games where you use it."
- If the candidate doesn't beat GameHub's default by the ship rule, the results still publish, and section 6's decisions say whether it ships as experimental or not at all.
- **Upstream (my call):** r1 publishes results in our repo only. Under Mesa's rules (see Facts), commit messages, code comments and GitLab comments should be the owner's own words, AI-assisted code carries `Assisted-by: LLM`, and no tool may be wired to MRs. If the owner wants to post the A740 numbers or send a fix, they do it themselves under those rules.

### 12. Risks

- **GameHub's default may already carry the same wins.** Rutabaga is a closed fork. If V1 only ties it, the wins have to come from #3586 (section 9).
- **!47716 may do nothing in GameHub.** GameHub ships DXVK 2.3.1, and whether its buffer loads are marked read-only is unchecked. V1-dbg finds out on days 2–3.
- **GameHub's frame counting may not match the game's frames.** The day-1 validity check catches it, and the game's own average FPS is the fallback.
- **Stock GameHub may refuse our zip, or may not be drivable over adb.** The fallbacks are BannerHub v7 and the owner's hands, at the cost of time.
- **Many configs may be CPU-bound** under x86 translation. The resolution screen catches it, and the reserves refill the set.
- **Thermals:** the silent 680 → 348 MHz throttle can fake a regression. The clock check and the cool-down cover it.
- **Draft and unreviewed MRs can be wrong.** The correctness runs, the strict apply and the per-MR head SHAs keep that visible.
- **GameHub users lose frame generation** on any game that runs an upstream-based driver. Per-game driver choice (a day 1 check) limits that to the games they move to ours.

## Owner decisions

1. **Frame generation (answered 2026-12-25: "sometimes yes, sometimes no").** The owner uses GameHub's frame generation on some games and not on others; how many wasn't stated. GameHub stays the decision app [my call]. Our driver is for games played without frame generation, and GameHub's own driver stays on the others. That's painless only if GameHub sets the driver per game, which day 1 checks. If it doesn't, the owner switches drivers by hand when changing games, and the notes say so.
2. **Device time (default, not yet confirmed):** the Thor runs scripted benchmarks overnight on its charger, most nights for about two weeks. If that's wrong, r1 takes 3–4 weeks.
3. **Games (default, not yet confirmed):** the owner owns none of the core five and buys four of them on day 0, for about $11 on sale (the Shadow of the Tomb Raider demo is free), plus any reserve that rule 2 promotes. Copies the owner already has replace purchases if their store works in GameHub.
4. **The owner's own games (default, not yet confirmed):** none added. Games the owner names by day 1 run once on V0 and once on GameHub's default on days 2–3, so a crash shows up before the matrix. A DX12 crash that a carried MR fixes brings that MR in under section 2's rule.

## Calls made without the owner (check these)

- GameHub decides shipping. GameNative only confirms and never decides.
- The ship candidate is V0 + !47716 only. The crash and LRZ fixes come in only when a game shows their bug, and they must pass the guards.
- Baselines: GameHub's default (decides the "faster" claim) and V0. GameNative's default is descriptive. No claims about drivers we didn't measure.
- One pooled ship test on average FPS, plus screen-then-confirm regression guards on average FPS and the 1% low.
- "GPU-bound" means 720p runs at least 20% faster than 1080p.
- The #3586 ceiling is measured first, with two debug variants that separate tiling from compression.
- Runtime experiments, `android-strict=false` and !39751 move to r2.
- Upstream posting is left to the owner, under Mesa's rules. r1 publishes in our repo.
- Build identity: a per-build tag in the driver's version string and a logcat line, plus Turnip's own startup log for every driver.
- `minApi` is 33 in meta.json.

## Left to the builder

- CI YAML structure, caching and artifact naming beyond the format in section 4.
- How the V1-dbg and #3586 counters are implemented.
- How runs are scripted: launching, scheduling the run order, the cool-down loop, screencap timing, and gamepad or tap input for in-game benchmark menus.
- Which thermal zones gate cool-down, once day 1 shows which ones are readable.
- How results are stored and rendered into the table.
