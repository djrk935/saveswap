# SaveSwap: design for v1

2026-12-25 · Draft for approval, revision 2: adds the owner's PC-game setup and the PC-side check · "SaveSwap" is a working name

Sources: the save map checked against emulator source code ([research/2026-12-25-emulator-save-map.json](research/2026-12-25-emulator-save-map.json)), plus the PC-side check ([research/2026-12-25-pc-side-facts.json](research/2026-12-25-pc-side-facts.json)), plus a read of GameNative's `SteamSaveTransfer.kt`. Tags: [VERIFIED] means checked against a source; [LIKELY] means strong evidence but no source check; [GUESS] means nothing confirms it yet.

## 1. What it is and why

Replacing an emulator save on an Android handheld is a hassle:
- Every emulator keeps its saves somewhere different.
- Android 13 walls off many of those folders.
- PC builds of the same emulators sometimes use a different folder layout or file format.

The owner plays on a Windows PC and wants to continue the same games on an AYN Thor Max (Snapdragon 8 Gen 2, Android 13). The baseline setup is Retro Game Corps' "AYN Thor Starter Guide" (April 2026).

For PC games the owner uses official GameHub, GameHub Lite / BannerHub and GameNative on the Thor, not Winlator. Their PC games are usually pre-installed cracked releases (SteamRIP-style), which ship with different Steam emulators (Goldberg/GSE, CODEX, RUNE, OnlineFix and others), plus GOG or Epic games and installers or copied folders.

SaveSwap is a sideloaded Android app that knows where each emulator in that setup keeps its saves. The user:
1. taps a game;
2. picks the newer save they copied from the PC: a file, a folder or a zip, from anywhere.

The app then checks the save, backs up the old one, converts the format if needed, and puts the save exactly where the emulator expects it.

**Success:** moving a save from PC to Thor takes under a minute, needs no file manager, and never loses a save.

## 2. Goals, non-goals, anti-goals

**Goals for v1**
1. Find the supported emulators installed on the device. For each, show whether the app can reach its saves, and the one action that fixes it if not.
2. List each emulator's saves per game, with a readable name where one can be found.
3. Replace one game's save with a newer one from the PC, or add it when the Thor has no save for that game yet, converting the PC formats that differ.
4. Back up the current save before every write. Offer Undo, and Export of a save as a zip.
5. Show where each game's save lives on the PC ("On your PC").
6. Put PC-game saves into GameHub Lite / BannerHub bottles first, and Winlator Cmod and Ludashi bottles too: from Ludusavi backups, and from the save folders of whichever Steam emulator a release ships with (§5.6).

**Not in v1**
- Sync, or anything that runs in the background.
- Cloud storage.
- Save states.
- Editing saves.
- Moving one PS2 save between two memory-card files.
- Root features, including AYN's "Run script as root" bridge.
- Writing into the four locked apps (Appendix A).
- Windows registry saves.
- PC saves stored inside a game's install folder or on any drive other than C:.
- Building GameNative "Import saves" zips (a later add-on, §5.6).
- Ryujinx-based Android emulators such as Kenji-NX (not researched).

**Anti-goals** (a failure even if everything else works)
- A write that loses the old save. Rule: no verified backup, no write.
- A half-written save left behind after an error.
- Touching anything outside the one save being replaced.
- Following a symlink out of a Wine bottle.
- Needing root, a server or an account.
- Sending anything off the device. v1 has no INTERNET permission.

## 3. Constraints

- **Device:** AYN Thor Max, Android 13 (API 33), not rooted. The app is installed by sideloading (GitHub release or Obtainium), not from the Play Store.
- **Android 13 storage rules** (checked against AOSP during research):
  - "All files access" covers shared storage, both internal and SD card. It never covers other apps' `Android/data` or `Android/obb`. [VERIFIED]
  - The old trick of granting `Android/data/<pkg>` through the system folder picker is blocked on patched builds. The block comes from the CVE-2024-43093 fix and DocumentsUI module `aml_doc_340916000` and later. SaveSwap does not use the trick. [VERIFIED]
  - Many emulators ship their own DocumentsProvider. One grant through the system picker gives read/write access to their data, and the grant survives reboots and app updates. [VERIFIED per emulator]
  - Shizuku runs code as the shell user (uid 2000). The shell user can read and write `Android/data`, but not `/data/data`. Shizuku is free and needs no root, but has to be started through Wireless debugging. [VERIFIED]
  - `/data/data` (app-private storage) is reachable only with root.
- **Licences:**
  - Ludusavi is MIT. Its manifest data (from PCGamingWiki) is CC BY-NC-SA, and v1 does not bundle it.
  - Switch game names would come from blawar/titledb, which the research recorded as MIT. Confirm this when planning.
- **Build:** Kotlin. This Mac has Java 21 and 22 and Homebrew, but no Android SDK. The build route is decided with the owner when planning: install the SDK here, or use a private GitHub repo that builds the APK.

## 4. Approaches considered

### 4.1 PC-game saves into Wine bottles (decided: A)
- **A. Ludusavi backups.** Ludusavi is free and runs on Windows, Linux and Mac. It backs up a game's saves along with a `mapping.yaml` that lists every file's original absolute Windows path [VERIFIED, Ludusavi docs and `src/scan/layout.rs`]. SaveSwap swaps the start of each path for the bottle's folder and copies the files in.
  - For: exact, because Ludusavi found the real paths on the real PC. Least code. Nothing bundled.
  - Against: the owner has to install Ludusavi on the PC.
- **B. Bundle the list of where each game keeps its saves** (Ludusavi's manifest, about 53k games), and copy plain Windows folders.
  - For: no PC tool.
  - Against: more code, a much bigger app, data that goes stale, and non-commercial, share-alike terms on the bundled data.
- **C. Manual.** The user tells the app which Windows folder a copied folder came from (AppData\Roaming, Documents, and so on).
  - For: no data at all.
  - Against: the most taps, and easy to get wrong.

The owner left this choice to me, so it's A. B or C can come later as an add-on for people without Ludusavi.

The owner's games are usually pre-installed cracked releases, and the emulator differs per release (SteamRIP alone mixes Goldberg/GSE setups with scene cracks). Whichever emulator it is keeps Steam-API saves in its own folder, named by the Steam app ID, and Ludusavi most likely doesn't know those folders [GUESS: its manifest comes from PCGamingWiki, which documents store paths; a code search of the manifest repo found no CODEX entries, but that search skips very large files]. So v1 adds a second, smaller route: copy the `<appid>` folder over, matched by app ID on both sides (§5.6, route B). Games that save through their own code (Documents, AppData) are covered by Ludusavi either way.

### 4.2 Reaching each emulator's files (decided: best route per emulator)
Routes, in order of preference:
1. The emulator's own DocumentsProvider: one grant, no extra app.
2. All files access, for shared folders.
3. Shizuku, for `Android/data`.
4. For locked apps: instructions for that app's own import tool.

Root and the `Android/data` picker trick are out (see §3).

### 4.3 Kind of tool (decided: Android app)
- A PC-side tool can't reach the Thor's protected folders.
- A Shizuku-only tool still can't reach `/data/data`, and it makes every user run Shizuku.
- Requiring root shuts out most owners.

A native Android app that layers the routes reaches 24 of the 28 emulator builds checked, with no root.

## 5. Design

### 5.1 What the user sees

**Home: installed emulators, each with a status**
```
SaveSwap
  Eden (Switch)              Ready
  Azahar (3DS)               Ready
  Dolphin (GC/Wii)           Tap to allow       -> opens the picker on Dolphin's folder
  NetherSX2 (PS2)            Needs Shizuku      -> how to start Shizuku
  GameHub Lite (PC)          Ready
  GameHub (PC)               Locked             -> "Run save-sensitive games in GameHub Lite / BannerHub"
  GameNative (PC)            Locked             -> "Steam, GOG and Epic cloud sync carry your PC saves"
```
The four statuses:
- **Ready**
- **Tap to allow**: one grant through the system picker.
- **Needs Shizuku**
- **Locked**: shows the workaround instead.

**Emulator screen: games with saves**
```
Eden  ·  Profile: <name from profiles.dat>      [switch profile]
  The Legend of Zelda: TotK     0100F2C0115B6000    Dec 20    12.4 MB
  Mario Kart 8 Deluxe           0100152000022000    Nov 2      1.1 MB
  [Add a save for a game not listed…]
```

**Game screen**
```
Zelda: TotK  (0100F2C0115B6000)
On this Thor: 12.4 MB, changed Dec 20
  [Replace with newer save…]   [Export]   [Undo last replace]
On your PC:
  Ryujinx   -> right-click the game › "Open User Save Directory", go up one folder,
               copy the folder with the 16-digit name (it carries the title ID)
  Eden PC   -> right-click the game › "Open Save Data Location", copy that folder
```

**Replace preview** (shown before anything is written)
```
From:  Download/0.zip   Ryujinx save, 14 files, 12.6 MB
To:    Eden › <profile> › 0100F2C0115B6000
Backup of the current save -> SaveSwap/Backups/eden/0100F2C0115B6000/2026-12-25_21-14-03.zip
Eden must be closed.   [Close Eden]  (with Shizuku)  /  [ ] Eden is closed
                                                       [Replace]
```

**PC-game bottle screen**
```
GameHub Lite › bottle <id>  (nickname: Elden Ring)
  [Restore a Ludusavi backup…]   [Replace a Steam-emulator save…]
Steam-emulator saves in this bottle:
  <appid>   users/Public/Documents/Steam/CODEX/<appid>      Dec 20     48 KB
Elden Ring  (Ludusavi backup 2026-12-24 21:03, 3 files)
  C:/Users/<you>/AppData/Roaming/EldenRing/<id>/ER0000.sl2
     -> drive_c/users/steamuser/AppData/Roaming/EldenRing/<id>/ER0000.sl2
  Skipped: 1 registry entry (not supported in v1)
                                                       [Restore]
```

A **Backups** screen lists every backup, with Restore and Delete.

### 5.2 Emulator catalog
- One JSON file ships inside the app. It has one entry per emulator build. Supporting a new emulator version is a data change, not a code change.
- Each entry holds:
  - a stable id, display name and systems;
  - package ids;
  - how to detect the build: provider authority or class, and app label;
  - access routes, in order of preference;
  - how to find the data root;
  - the save units it holds (see §5.4), as path patterns with placeholders;
  - how to read each game's key and name from those units;
  - which import converters it accepts (§5.5);
  - "On your PC" hints (§5.9);
  - warnings to show the user.
- Its contents come from the two research files listed at the top, with the checker's corrections applied. Appendix A is the v1 list.
- Several builds reuse other apps' package ids:
  - `com.antutu.ABenchMark` can be Citra MMJ or a spoofed Lemon.
  - `com.miHoYo.Yuanshen` is Eden Optimized.
  - Detect these by the provider they expose and by their label, never by package id alone.
- Data roots that move:
  - Eden family: read `config/config.ini` for `[Paths] save_directory` and `nand_directory`. Lemon's "Move the NAND" puts `user/` directly in the chosen folder.
  - RetroArch: read `retroarch.cfg` where reachable.
  - Azahar and PPSSPP: the user points SaveSwap at the folder they chose in the emulator.
  - melonDS and RetroArch with saves next to ROMs: the user adds their ROM folders. The guide's layout follows ES-DE's `ROMs/<system>`.

### 5.3 Access model
- **All files access:**
  - Azahar's user folder
  - melonDS and WatermelonDS ROM folders
  - RetroArch website builds: `/storage/emulated/0/RetroArch/saves` (release v1.22.2). Play builds keep saves in `Android/data/<pkg>/files/RetroArch/saves`, which needs Shizuku. The `Android/media/<pkg>` default exists only on RetroArch's development branch [VERIFIED].
  - PPSSPP's memstick folder
  - ARMSX2 or Citra MMJ data folders placed on shared storage
  - Ludusavi backups the user copied over
  - SaveSwap's own Backups folder
- **Provider grant**, one per emulator. SaveSwap opens the system tree picker on that provider's root and keeps the persistable grant:
  - Eden family: `<pkg>.user`
  - Cemu: `info.cemu.cemu.provider`
  - WatermelonU
  - Dolphin: `org.dolphinemu.dolphinemu.user`
  - aPS3e: `aenu.aps3e.provider`
  - RPCSX: `net.rpcsx.documents`
  - DraStic: `com.dsemu.drastic.provider`
  - GameHub Lite / BannerHub: `<pkg>.MTDataFilesProvider`, one per variant package (`gamehub.lite`, `com.antutu.ABenchMark`, `com.antutu.benchmark.full`, `com.ludashi.aibench`, `com.tencent.ig`). BannerHub's "GHL" builds use `gamehub.lite` [LIKELY]. To confirm on the device.
  - Winlator Cmod and Ludashi: `<pkg>.core.WinlatorFilesProvider`. Cmod and the default Ludashi build share the package `com.winlator.cmod` and the same authority, so they are one target [VERIFIED].
- **Shizuku:**
  - NetherSX2 and its Turnip builds
  - DuckStation
  - Citra MMJ when its data is in `Android/data`
  - ARMSX2 (default location)
  - Vita3K
  - melonDS's fallback save folder in `Android/data`

  Shizuku is also the fallback for any target in `Android/data`. File work runs in a Shizuku UserService as the shell user.
- **Provider rules** (from the Android-side check, all [VERIFIED]):
  - Emulator providers are protected by `MANAGE_DOCUMENTS`, so they are reachable only through the system picker. The picker is opened on `DocumentsContract.buildRootUri(...)`.
  - A provider runs inside the emulator's own process, so using it starts that process. Order: check whether the emulator is running, ask the user to exit it, then transfer. Never force-stop an app during a provider transfer.
  - Files are opened for writing with mode `"wt"`. Plain `"w"` doesn't truncate through some providers on Android 13 (GameHub Lite's, for one), which would leave old bytes at the end of a shorter save.
  - Folders are found by listing, then reused. Eden's `createDocument` on an existing name without a dot makes `<name> (1).<name>`, and Winlator's makes `<name> (2)`. Winlator's delete is not recursive, so the app deletes children first.
  - Package visibility comes from `<queries>` entries for every catalog package and for the DocumentsProvider intent, not from `QUERY_ALL_PACKAGES` (my call).
- **Locked:** GameNative, official GameHub, official Winlator and Play!. The app shows each one's own route instead (§5.6 and Appendix A).

### 5.4 Save units and the replace pipeline
A **unit** is the smallest thing that holds one game's save for one emulator. It is one of:
- **A folder:** a Switch title folder; a 3DS `data/00000001` plus its `.metadata`; a 3DS extdata folder; a PS3, PSP or Vita save folder; Wii `data`; Cemu's `<tidLow>` save folder.
- **A file:** a DS `.sav` or `.dsv`; a RetroArch `.srm`; a DuckStation per-game `.mcd`; a GameCube `.gci`; an ARMSX2 per-game card.
- **A whole card:** a PS2 `Mcd00N.ps2`, a Dolphin raw card, or a shared PS1 card. The app warns that replacing a card replaces every game on it.

**Replace steps**
1. **Pick** a file, folder or zip through the system picker: Downloads, SD card, USB drive or Drive. Zips are unpacked into the app's cache, with path and size checks.
2. **Detect.** The target emulator's converters (§5.5) each report whether they recognise the source and what they found. If none do, the app refuses with "this doesn't look like a <system> save" and shows what it expected.
3. **Plan** the exact files to write, and the old files to remove inside the unit only. Check sizes for DS, PS1, PS2 and GC cards. Warn when the source names a different game ID. Refuse an empty source.
4. **Preview and confirm.** The emulator must be closed. With Shizuku the app checks for its process (`pidof`) and offers to close it (`am force-stop`) before the transfer starts; otherwise the user confirms. Nothing is closed once a provider transfer has started (§5.3).
5. **Back up** the unit to a zip, then reopen the zip and check its entries and sizes. Any failure stops the replace.
6. **Write.**
7. **Verify** by reading back sizes, plus SHA-256 for files up to a size cap.
8. **Recover.** Any failure in steps 6–7 restores the unit from the step-5 backup, then reports what happened.
9. **Record** the change in the history, which Undo uses.

**When the Thor has no save for the game yet** (usual for a game so far played only on the PC)
- The emulator screen offers "Add a save for a game not listed". The target game comes from:
  1. the source, when it names the game: PSP, PS3 and Vita save folders, `.gci` files, yuzu-style Switch paths with a title ID, Azahar `title/<high>/<low>` folders, Cemu `<tidLow>` folders, DuckStation card names;
  2. otherwise a pick by the user: ROM files found in the ROM folders (DS, RetroArch, PS1), or a search of the bundled Switch title list. Ryujinx folders are named by save-data ID, not title ID. When the user copies the whole 16-hex folder, the title ID is read from its `ExtraData0` file, which starts with the program ID [VERIFIED]. A bare `0` folder needs this pick.
- Switch: a new save goes into the current profile as an account save. A "device save" switch in the preview covers the few games that use one instead [LIKELY: most games use account saves].
- 3DS: if neither the source nor the Thor has `00000001.metadata`, the app asks the user to start the game once on the Thor and save, then replace. Azahar on PC keeps that file next to `data/00000001`, so copying the whole `<tidLow>` folder on the PC brings it along.
- The backup step records that the unit was empty. Undo then deletes exactly the files and folders the add created, and nothing else.
- If the target still can't be pinned down, the app asks the user to start the game once on the Thor, make an in-game save, then use Replace.

### 5.5 Import converters (PC → Thor)
These turn what the user picked into exactly what the target expects. The details come from the PC-side check; the tags say how firm each one is.

- **Switch (Eden family)**
  - Accepts:
    - a folder of save files;
    - **Ryujinx:** a folder named `0` or `1`, or a 16-hex-digit folder holding `0/`. It takes `0/` when present, else `1/`. This matches Ryujinx's own "open save folder" logic [VERIFIED, `ApplicationHelper.OpenSaveDir`];
    - **yuzu-family PC builds:** a `<TITLEID>` folder, or any path containing `save/0000000000000000/<profile>/<TITLEID>/`;
    - a zip of any of these.
  - Destination: the Thor's current profile folder, from `profiles.dat` plus `config.ini` `current_user`. Games that use device saves go to the all-zeros profile folder.
    - `profiles.dat` is 0x650 bytes: a 0x10 header, then 8 entries of 0xC8 bytes with the UUID first. `current_user` is an index into it. The profile folder name is the UUID's 16 bytes in reverse order, as upper-case hex [VERIFIED].
    - Eden checks a newer layout first: `user/save/account/<UUID, lower case, stored byte order>/<TITLEID with its low byte cleared>/0`. When that folder exists, the save is there instead of the classic path, so the locator checks both [VERIFIED in source; which Eden builds create it is open, §8].
  - Warns when the source carries a different title ID.
  - From Ryujinx, only the contents of `0/` (or of `1/` when there is no `0/`) are save data. Never copied: `1/` next to a `0/`, `_/`, `.lock`, `ExtraData0`, `ExtraData1`, `ExtraData_` [VERIFIED]. An empty folder means Ryujinx has no committed save (its menu item creates an empty `1/` when `0/` is missing), so the app refuses it.
  - Eden title folders can hold a hidden `.yuzu_save_size` file. The app keeps the Thor's copy and never deletes it [VERIFIED that Eden reads it; LIKELY harmless when absent on a new save].
- **3DS (Azahar, Citra MMJ)**
  - Accepts `data/00000001/` with its sibling `00000001.metadata`, a `title/<high>/<low>/` folder, or a plain folder of save files.
  - Copies the metadata when the source has it, and otherwise keeps the Thor's existing metadata.
  - Extdata folders are separate units.
  - Azahar on PC and Android share the layout, with both ID folders hard-coded to 32 zeros [VERIFIED].
  - Without `00000001.metadata`, Azahar reads the save as unformatted, so the app never writes `data/00000001` without one [VERIFIED].
- **DS**
  - **melonDS and WatermelonDS** take a raw `.sav`, a RetroArch `.srm` (also raw), or a DeSmuME `.dsv`. For a `.dsv`, the app cuts at its text marker to get the raw save; DeSmuME writes the raw data first, then the marker, then the binary footer [VERIFIED, `desmume/src/mc.cpp`]. The file is renamed to the target ROM's save name.
  - **DraStic:** writes `backup/<game>.dsv`: the raw save, then DeSmuME's 122-byte footer (an 82-byte text block, six 32-bit fields, then `|-DESMUME SAVE-|`). The address-size field is 1 up to 512 bytes, 2 up to 64 KiB, and 3 for flash [VERIFIED, `mc.cpp`]. DraStic writes the same footer with type 0 and also reads raw files [LIKELY, from decompiled code]. The on-device check decides which form ships.
  - If the size differs from the existing save, the app warns and asks for a second tap.
- **PS1 (DuckStation)**
  - Raw 131,072-byte cards (`.mcd .mcr .mc .srm .psm .ps .ddf`, plus `.bin .mci .sav .vm1 .vmc`) are renamed to the target card's name.
  - `.gme` (DexDrive) loses its 3,904-byte header; `.mem` and `.vgs` lose a 64-byte header [VERIFIED].
  - DuckStation's per-game card is `<sanitized title>_1.mcd`. Windows replaces `< > : " | ? * \` in titles and Android keeps them, so card names are matched after normalizing both sides [VERIFIED for the open core; the Android app itself is closed source].
- **PS2 (NetherSX2 family, ARMSX2)**
  - A card file replaces the target card after a size check: an 8 MB card is 8,650,752 bytes with ECC (`.ps2`) or 8,388,608 bytes without (`.bin`, `.mc2`); 16, 32 and 64 MB cards scale up [VERIFIED]. A clear warning says every game on that card changes.
  - The PCSX2 code matches extensions case-sensitively, so the app keeps them lower case [VERIFIED].
  - NetherSX2 imports whole cards only.
  - ARMSX2 per-game cards (`<SERIAL>.ps2`) replace one game only. ARMSX2's `.import.part` files are skipped.
  - PCSX2 folder cards are a folder named like a card (`Mcd001.ps2/`) holding `_pcsx2_superblock`, `_pcsx2_index` and one folder per save. When both sides use folder cards, one save folder is the unit. Otherwise the user converts on the PC under Settings › Memory Cards › Convert [VERIFIED].
- **PS3 (aPS3e, RPCSX):** a save folder with `PARAM.SFO` goes to `savedata/<SAVE_DIR>`. The app checks that the `PARAM.SFO` save-directory field matches the folder name. RPCS3 writes `ACCOUNT_ID` as sixteen zeros and doesn't check it, and the user ID lives only in the path (`home/00000001`), so no fix-up is needed [LIKELY].
- **PSP (PPSSPP):** a `SAVEDATA/<GAMEID…>` folder. **Vita (Vita3K):** a `savedata/<id>` folder. `<id>` is the game's `INSTALL_DIR_SAVEDATA` from its `param.sfo`, else its title ID, so some games save under another title's ID [VERIFIED]. Encrypted saves from a real PS Vita (they contain `sce_pfs/files.db`) are refused; Vita3K's own "Import from PS Vita" handles those.
- **Wii U (Cemu):** a `<tidLow>` save folder with `user/<persistentId>/`, `user/common/` and `meta/`. The PC account ID is mapped to the Thor's; both default to `80000001`, which Cemu creates when no account exists [VERIFIED].
- **GameCube and Wii (Dolphin)**
  - A `.gci` goes into the Card A folder when Dolphin uses GCI-folder mode, which is the default on Android [VERIFIED].
  - A raw card replaces `MemoryCardA.<region>.raw` as a whole card.
  - If the PC and Thor modes differ, the app explains how to switch Dolphin's Slot A setting.
  - Wii: copy the `title/00010000/<hex>/data` folder.
- **RetroArch:** `.srm` files are renamed to the target's ROM name and placed in the right core folder.

### 5.6 PC games
The owner's bottles live in GameHub Lite / BannerHub, the first target. Winlator Cmod and Ludashi use the same code with other paths. Official GameHub and GameNative are locked (end of this section).

**Picking the bottle**
- GameHub Lite / BannerHub: one bottle per game at `files/usr/home/virtual_containers/<id>/`, plus `files/usr/home/containers/<n>/`. `drive_c` sits directly inside, with no `.wine` level, and the Wine user is `steamuser` [LIKELY, §8]. Whether `<id>` is a Steam app ID or GameHub's own catalog ID is open [GUESS: catalog ID]. So the app labels each bottle by, in order:
  1. a nickname the user sets: it always wins;
  2. the game it finds inside: a Steam-emulator `<appid>` folder, or a save folder that matches the chosen backup;
  3. GameHub's per-game settings, if the provider exposes them;
  4. the bottle's own folder name.
- Winlator Cmod and Ludashi: `files/imagefs/home/xuser-<N>/.wine/`, named by the `name` field of each container's `.container` JSON. Games are linked through `.desktop` shortcuts in the container's Desktop folder [VERIFIED]. A container holds several games, so it keeps its name (or the user's nickname) and the games found inside are listed under it.
- The app suggests the bottle that already holds this game's save folder.

**Route A: Ludusavi backups** (games that save through their own code: Documents, AppData, Saved Games)
1. On the PC: `ludusavi backup --force --path <DIR> "<Game Title>"`. Adding `--format zip` gives one file per game. `ludusavi find --steam-id <appid>` prints the exact title [VERIFIED]. The user copies the game's backup folder, or its zip, to the Thor.
2. SaveSwap finds each game by its `mapping.yaml` and its `name` field [VERIFIED].
3. The newest state is the last full backup in `backups`, plus the last entry of its `children` if there is one [VERIFIED]:
   - Differentials are cumulative against their own full backup, not chained.
   - In a differential, a missing key means "unchanged from the full backup", and `~` means "file removed, don't restore it".
   - A mapping with `drives` but no `backups` (older Ludusavi) counts as one full backup named `.`.
4. Where the files are [VERIFIED]:
   - A backup named `.` sits directly in the game folder; any other backup sits in `<game>/<backup name>/`.
   - A backup whose name ends in `.zip` is a zip with `drive-C/...` entries at its root.
   - `drive-C/<rest>` holds the file `C:/<rest>`; the `drives` map gives each folder's drive.
   - Every file is checked against the SHA-1 and size in `mapping.yaml` once extracted.
5. Each Windows path is mapped by Ludusavi's own Wine rule, v0.32.0 [VERIFIED]:
   - `C:/Users/Public/<rest>` → `drive_c/users/Public/<rest>`.
   - `C:/Users/<anyone>/<rest>` → `drive_c/users/<bottle user>/<rest>`. The bottle user is the one non-system folder in `drive_c/users` (`steamuser` on GameHub Lite, `xuser` on Winlator). If there isn't exactly one, it's `steamuser`.
   - `C:/ProgramData/<rest>` → `drive_c/ProgramData/<rest>`.
   - `C:/Program Files (x86)/Steam/userdata/<id>/<appid>/remote/<rest>`, from a store copy of the game on the PC → the bottle's Steam-emulator folder for that app ID, when the bottle has one (route B) [GUESS: that the emulator keeps the same files under `<appid>/remote/`; read-only until the on-device check].
   - Any other `C:/<rest>` → `drive_c/<rest>`, but only if `<rest>`'s top folder already exists in the bottle. Otherwise it is skipped.
   - Other drives, network paths and registry data are skipped, and each one is listed.
6. The preview lists every mapped and skipped file. The write then runs through the same backup, write and verify steps as §5.4, where the unit is the set of target files.

**Route B: Steam-emulator saves** (any cracked or pre-installed release; only games that save through the Steam API — games that save to Documents/AppData/LocalLow go through route A whatever the crack)
- In each bottle, the app looks for folders named by a Steam app ID under these roots. The list is catalog data, so it can grow without a code change [LIKELY; the on-device check confirms which exist]:
  - `drive_c/users/Public/Documents/Steam/CODEX/`
  - `drive_c/users/Public/Documents/Steam/RUNE/`
  - `drive_c/users/<user>/AppData/Roaming/Steam/CODEX/`
  - `drive_c/users/<user>/AppData/Roaming/Goldberg SteamEmu Saves/`
  - `drive_c/users/<user>/AppData/Roaming/GSE Saves/` [VERIFIED, gbe_fork `local_storage.cpp`: `saves_folder_name = "GSE Saves"` under CSIDL_APPDATA]
  - `drive_c/users/Public/Documents/EMPRESS/`, `drive_c/users/Public/Documents/CPY_SAVES/`, `drive_c/users/<user>/AppData/Roaming/SmartSteamEmu/` [GUESS: community knowledge]
  - Portable saves inside the game folder: GSE's `steam_settings/configs.user.ini` `[user::saves] local_save_path=` (absolute, or relative to the dll) makes the emulator ignore the global folder [VERIFIED, gbe_fork example config]; original Goldberg's `local_save.txt` does the same [LIKELY]. The app reads these files in the bottle's game folder and follows the path.
  - `drive_c/users/Public/Documents/OnlineFix/`
- The root list is not trusted to be complete. Discovery also scans the bottle's `drive_c/users/` for any folder named by a 4–8 digit number that holds files, shows the ones outside known roots as "Unknown emulator", and lets the user pair any bottle folder with a PC folder by hand. A new root found this way is a catalog addition, not a code change.
- Each `<appid>` folder is one unit. On the PC the same release keeps the same folder under the same root (for CODEX, `C:\Users\Public\Documents\Steam\CODEX\<appid>\`), so the user copies that folder, or a zip of it.
- Matching is by app ID. A source folder named with digits only is an app ID, and so is a zip or folder holding exactly one such folder under a known root. If the bottle has no folder for that app ID yet, the user picks the bottle and the root, under the "add" rules of §5.4.
- Names: the app reads `steam_appid.txt` or the emulator's `.ini` in the bottle's game folder when it can reach it. Otherwise it shows the app ID and a nickname.

**Walking rules**
- Never list from a provider's root.
- Never follow `dosdevices` (its `z:` points at `/`), or the `imagefs/home` or `home/xuser` links.
- Before writing into a profile folder (Documents, AppData, Saved Games), check that it is a real folder: Wine can turn these into links to Android folders. A link is skipped and listed.
- The bottle must not be running, because Wine rewrites its registry files while it runs.

**Ludashi** has its own per-game save zips in `/storage/emulated/0/Winlator/Saves/<shortcut>/`, with a Restore button. v1 writes directly through the provider. That zip folder is the fallback when the user has turned the provider off.

**Locked PC apps**
- **Official GameHub:** no provider. The app suggests running save-sensitive games in GameHub Lite / BannerHub instead, and points to GameHub's own "PC Game Data Backup/Restore". Where that stores its backups is open (§8).
- **GameNative:** no provider.
  - Its Steam, GOG and Epic games carry PC saves through each store's cloud sync.
  - Its "Import saves" exists for Steam games only. It takes a zip holding `manifest.json` (`version` 5, `steamAppId`, `gameName`, `exportedAt`, and `roots` of `{rootId, path}`), with the files under `files/<rootId>/` [VERIFIED, `SteamSaveTransfer.kt`].
  - The `rootId`s come from Steam's per-game cloud rules, which SaveSwap doesn't have offline. Building these zips is therefore a later add-on, starting from a GameNative export as the template.

### 5.7 Backups, Undo, Export
- **Where:**
  - Backups go to `/storage/emulated/0/SaveSwap/Backups/<emulator id>/<unit key>/<yyyy-MM-dd_HH-mm-ss>.zip`.
  - Each backup adds one line to `history.json`: what, where, when, and from which source.
  - Backups sit on shared storage, so they survive uninstalling SaveSwap or clearing its data.
- **Kept:** v1 never deletes backups by itself. The Backups screen lists them, with Restore and Delete.
- **Undo** restores the newest backup of that unit through the same steps, which first back up the current state.
- **Export** zips one unit into `/storage/emulated/0/SaveSwap/Exports/`. This is also how a Thor save goes back to the PC.

### 5.8 Game names
- Read from the save itself wherever possible:
  - Wii U: `meta.xml`
  - PS3 and PSP: `PARAM.SFO`
  - Vita: the installed game's `ux0/app/<TITLEID>/sce_sys/param.sfo`, not the save folder [VERIFIED]
  - GameCube: the `.gci` header (game code and comment)
  - Wii: `banner.bin` (magic `WIBN`, UTF-16BE name at offset 0x20) [LIKELY]
  - PC Steam-emulator saves: as in §5.6
  - DS, RetroArch and PS1: file names
- Switch: a title-ID-to-name list built from blawar/titledb when the app is built (confirm the licence first).
- 3DS: the title ID, unless a name list with a usable licence turns up.
- Any game: the user can set a nickname.

### 5.9 "On your PC"
For the game's system, the app lists the PC emulators, each with its default Windows save path and the menu item that opens it. These hints are catalog data (Appendix B). An emulator is listed only when its path has been checked against source. For PC games it shows the Ludusavi command, or the Steam-emulator folder.

### 5.10 Safety rules (hard rules)
1. No verified backup (or, for a new save, a recorded empty state), no write.
2. Writes and deletes happen only inside the target unit. Nothing is ever deleted anywhere else.
3. Never follow symlinks or walk from a provider's root. Skip `dosdevices`.
4. The emulator must be closed: checked with Shizuku when available, otherwise confirmed by the user.
5. Everything the user picks is untrusted input. The app guards against zip path tricks (zip-slip), caps sizes and file counts, and checks formats. Unknown formats are refused, never guessed.
6. Any failure after the first write triggers an automatic restore from the backup.
7. No INTERNET permission in v1.
8. A route that hasn't passed the on-device check (§8) is read-only: list and export, no writes.

### 5.11 Shape of the code
- Kotlin and Jetpack Compose, one activity. minSdk 30, targetSdk 34.
- One file-access interface with three implementations, all offering the same operations:
  - plain files, for All files access;
  - DocumentsContract, for provider grants;
  - a Shizuku UserService, running as shell.
- Layers: catalog (JSON) → locators (list units) → converters (detect and normalise the source) → pipeline (plan, back up, write, verify, recover) → UI.
- Small parsers: `PARAM.SFO`, `meta.xml`, `profiles.dat`, `config.ini`, the `.gci` header, the DeSmuME footer, and Ludusavi's `mapping.yaml` (via snakeyaml-engine, about 300 KB with no dependencies; my call).
- Zips: Android 13's `java.util.zip` has no zip-slip guard, so the app checks every entry name itself. Ludusavi zips use ZIP64 fields; a real one is tested on day one (§8).
- Tests:
  - JVM unit tests with small fixture files for every converter and parser.
  - Before release, an on-device checklist with throwaway saves for every emulator route.

## 6. Who decided what
- **The owner:**
  - an Android app that finds each emulator's saves and makes replacing them easy;
  - Retro Game Corps' Thor setup as the baseline;
  - PC, Switch, PS2, PS3, DS and 3DS called out as the worst;
  - the newer saves come from their PC;
  - PC-game apps on the Thor: official GameHub, GameHub Lite / BannerHub and GameNative;
  - PC games: usually pre-installed cracked releases with mixed Steam emulators ("its not limited to codex files"), plus GOG or Epic, and installers or copied folders;
  - the PC-game route was left to me.
- **My calls** (worth checking while reading):
  - Ludusavi backups for PC games.
  - The working name "SaveSwap".
  - Kotlin and Compose, minSdk 30, targetSdk 34.
  - No root, and no `Android/data` picker trick.
  - Backups on shared storage, never deleted automatically.
  - PS2 swaps whole cards in v1.
  - 3DS extdata shown as separate items.
  - Ludashi written through its provider.
  - No INTERNET permission.
  - Game names taken from the saves first; bundled lists only where the licence allows.
  - v1 also adds saves for games the Thor has no save for yet (§5.4).
  - Routes that haven't passed the on-device check ship read-only.
  - ARMSX3 added for PS3 (it was in the research but missing from the first table).
  - GameHub Lite / BannerHub as the first bottle target. Winlator kept, since the same code covers it and the guide's readers use it.
  - A second PC route for Steam-emulator saves, matched by app ID.
  - GameNative covered by store cloud sync; its Import-saves zip is a later add-on.
  - Official GameHub: point to GameHub Lite / BannerHub for save-sensitive games.
  - Ryujinx title ID read from `ExtraData0`, so copying the 16-digit folder needs no pick.
  - snakeyaml-engine for YAML, and `<queries>` instead of `QUERY_ALL_PACKAGES`.
- **The owner, at plan time:** the build route (Android SDK on this Mac, or a private GitHub repo that builds the APK), where the signing key lives and how it's backed up, and whether SaveSwap goes public.

## 7. Left to the builder
- Package and class structure, and UI styling.
- The exact catalog JSON schema.
- Test tooling.
- How many PC emulators to list per system in "On your PC": only those with checked paths.

## 8. Still to confirm on the Thor (first day of the build)
- The security patch level and DocumentsUI version, only to confirm that the `Android/data` picker trick is blocked.
- GameHub Lite / BannerHub:
  - which package the owner's BannerHub uses, and its provider authority;
  - the provider's document IDs (`<pkg>/data/...`);
  - whether `virtual_containers/<id>` is a Steam app ID or a catalog ID, and whether GameHub's per-game settings can be read to label bottles.
- In the owner's bottles: which Steam-emulator folders exist, and whether Steam-API saves sit in `<appid>/remote/`.
- Whether profile folders (Documents, AppData, Saved Games) stay real folders after a bottle's first boot in GameHub Lite, Cmod and Ludashi.
- Official GameHub: where "PC Game Data Backup" writes its backups.
- A real Ludusavi zip (ZIP64 fields) read by Android's zip code.
- Whether the Thor's Eden build uses the newer `user/save/account/...` layout.
- DraStic: whether it loads the footer `.dsv`, a raw `.sav`, or both.
- DuckStation, and the NetherSX2 test build: whether each exposes a DocumentsProvider.
- Every provider route on real data: grant, list, write, delete, rename.
- Which Appendix A emulators are installed: SaveSwap's home screen detects them on day one, and testing starts with the systems the owner named (PC, Switch, PS2, PS3, DS, 3DS).

## Appendix A: v1 coverage on a stock Thor

| Emulator | Package ids | Route | Save unit | Game key |
|---|---|---|---|---|
| Eden / Eden Duo / Citron Neo / Lemon | `dev.eden.eden_emulator`, `com.miHoYo.Yuanshen`\*, `dev.legacy.eden_emulator` (+ `.nightly`), `dev.igawa6.edenduo`, `org.citron.citron_emu`, `dev.lemon.lemon_emulator` (+ `.lite`), `dev.ironlemon.ironlemon_emulator`, `com.antutu.ABenchMark`\* | Provider `<pkg>.user` | folder `user/save/0000000000000000/<profile>/<TITLEID>/` | title ID (16 hex, upper case) |
| Azahar / Azahar RF | `org.azahar_emu.azahar`, `io.github.lime3ds.android`, `io.github.rfandango.azahar` | All files (user folder) | folder `title/00040000/<tidLow>/data/00000001` + `.metadata`; extdata folders | title ID |
| Citra MMJ | `org.citra.emu`, `com.antutu.ABenchMark`\* | Shizuku (`Android/data`) or All files (`/storage/emulated/0/citra-emu`) | same as Azahar | title ID |
| melonDS / WatermelonDS | `me.magnum.melonds` (+ `.nightly`), `me.magnum.melondualds` | All files (ROM folders); Shizuku for the `Android/data` fallback | file `<ROM>.sav` (or `.srm`) | ROM name |
| DraStic | `com.dsemu.drastic` | Provider `com.dsemu.drastic.provider` | file `backup/<game>.dsv` | ROM name |
| Cemu / WatermelonU | `info.cemu.cemu`, `info.cemu.cemu.watermelonu` | Provider | folder `mlc01/usr/save/00050000/<tidLow>/` | title ID low |
| Dolphin | `org.dolphinemu.dolphinemu` | Provider `org.dolphinemu.dolphinemu.user` | file `GC/<region>/Card A/*.gci`; card `MemoryCardA.<region>.raw`; folder `Wii/title/00010000/<hex>/data` | game code / title ID |
| NetherSX2 (+ Turnip builds) | `xyz.aethersx2.android`, `xyz.aethersx2.tturnip`, `xyz.aethersx2.cturnip` | Shizuku (a provider exists only in a test build) | card `memcards/Mcd001.ps2` | whole card |
| ARMSX2 | `com.armsx2` (+ `.nightly`) | Shizuku (default) or All files (custom shared folder) | card `memcards/mcd001.ps2`; per-game `<SERIAL>.ps2`; folder cards | serial (per-game cards) |
| aPS3e | `aenu.aps3e` (+ `.premium`) | Provider `aenu.aps3e.provider` | folder `dev_hdd0/home/00000001/savedata/<SAVE_DIR>` | SAVE_DIR |
| RPCSX | `net.rpcsx` | Provider `net.rpcsx.documents` | folder `dev_hdd0/home/<user>/savedata/<SAVE_DIR>` | SAVE_DIR |
| ARMSX3 | `com.armsx3`, `com.armsx3.play` | Shizuku (default, `Android/data`) or All files (a system folder chosen on shared storage) | folder `config/dev_hdd0/home/<user>/savedata/<SAVE_DIR>` | SAVE_DIR |
| DuckStation | `com.github.stenzek.duckstation` | Shizuku | file `memcards/<Title>_1.mcd` (one card per game by default) | title |
| PPSSPP | `org.ppsspp.ppsspp` (+ `ppssppgold`, `ppsspplegacy`) | All files (memstick folder) | folder `PSP/SAVEDATA/<GAMEID…>` | game ID |
| Vita3K | `org.vita3k.emulator` | Shizuku | folder `ux0/user/00/savedata/<TITLEID>` | title ID |
| RetroArch | `com.retroarch.aarch64`, `com.retroarch`, `com.retroarch.ra32` | All files (website builds); Shizuku (Play builds, `Android/data`) | file `saves/[<core>/]<rom>.srm` | ROM name + core |
| GameHub Lite / BannerHub | `gamehub.lite`, `com.antutu.ABenchMark`\*, `com.antutu.benchmark.full`, `com.ludashi.aibench`, `com.tencent.ig`\* | Provider `<pkg>.MTDataFilesProvider` (confirm on device) | bottle files (Ludusavi restore); Steam-emulator `<appid>` folders | bottle + game |
| Winlator Cmod / Ludashi | `com.winlator.cmod` (Cmod and default Ludashi), other Ludashi ids | Provider `<pkg>.core.WinlatorFilesProvider` | bottle files (Ludusavi restore); Steam-emulator `<appid>` folders | container + game |

\* Package ids shared with other builds or borrowed from other apps: detect these by provider and label, not by package id.

Every route in this table ships read-only until it passes the on-device check in §8.

**Locked without root** (the app shows the workaround instead):
- **GameNative** (`app.gamenative`): Steam, GOG and Epic cloud sync carry PC saves. Its own Import saves works for Steam games only. After a manual swap, use "Force upload local" so the cloud doesn't overwrite it.
- **Official GameHub** (`com.xiaoji.egggame`): run save-sensitive games in GameHub Lite / BannerHub instead, or use its own PC Game Data Backup/Restore.
- **Official Winlator** (`com.winlator`): its in-app file manager.
- **Play!** (`com.virtualapplications.play`): its Export/Import Data Files.

**Not researched:** Kenji-NX and other Ryujinx-based Android emulators. Their saves use Ryujinx's layout (`0/` and `1/` plus `ExtraData` files), which needs its own write path. If one is installed, the home screen lists it as "Not supported yet".

## Appendix B: where saves live on the PC

Default Windows locations, from the PC-side check. `<root>` changes when the emulator runs portable (a `portable`, `user` or `User` folder, or `portable.txt`, next to the program); the app's hint mentions it. Tags apply to the whole row.

| System | PC emulator | Save location on Windows | Menu item that opens it | What to copy to the Thor | Tag |
|---|---|---|---|---|---|
| Switch | Ryujinx (Ryubing) | `%APPDATA%\Ryujinx\bis\user\save\<save ID, 16 hex>\` (portable: `<exe>\portable\`) | right-click the game › "Open User Save Directory" (opens `…\0`) | the 16-hex folder (it carries the title ID), or its `0` folder | [VERIFIED] |
| Switch | Eden | `%APPDATA%\eden\nand\user\save\0000000000000000\<profile>\<TITLEID>\` (portable: `<exe>\user\`) | right-click the game › "Open Save Data Location" | the `<TITLEID>` folder | [VERIFIED] |
| 3DS | Azahar | `%APPDATA%\Azahar\sdmc\Nintendo 3DS\<32 zeros>\<32 zeros>\title\00040000\<tidLow>\data\` (portable: `<exe>\user\`) | right-click the game › Open › "Save Data Location" ("Extra Data Location" for extdata) | the `data` folder, which keeps `00000001.metadata` | [VERIFIED layout; root LIKELY] |
| DS | melonDS | next to the ROM, `<ROM name>.sav`, unless Config › Path settings › "Save files path" is set | none; File › "Open melonDS directory" | the `.sav` | [VERIFIED path; labels LIKELY] |
| DS | DeSmuME | `<exe folder>\Battery\<ROM name>.dsv` | none; "Export Backup Memory..." | the `.dsv` | [VERIFIED] |
| Wii U | Cemu | `%APPDATA%\Cemu\mlc01\usr\save\00050000\<tidLow>\` (portable: `<exe>\portable\`) | right-click the game › "Save directory" | the `<tidLow>` folder | [VERIFIED layout; root LIKELY] |
| GC / Wii | Dolphin | `%APPDATA%\Dolphin Emulator\` (older installs: `Documents\Dolphin Emulator\`; portable: `<exe>\User\`), then `GC\<USA/EUR/JAP>\Card A\` or `Wii\title\00010000\<lo>\data\` | right-click the game › "Open GameCube Save Folder" / "Open Wii Save Folder" | the `.gci`, or the `data` folder | [VERIFIED labels; root LIKELY] |
| PS1 | DuckStation | `Documents\DuckStation\memcards\` if that folder exists, else `%LOCALAPPDATA%\DuckStation\memcards\` | right-click the game › "Edit Memory Cards..."; main menu "Open Data Directory..." | `<Title>_1.mcd` | [VERIFIED] |
| PS2 | PCSX2 | `Documents\PCSX2\memcards\` (portable: `<exe>\memcards\`) | right-click the game › "Open Memory Card Folder" (the whole folder) | `Mcd001.ps2`, the whole card | [VERIFIED] |
| PS3 | RPCS3 | `<RPCS3 folder>\dev_hdd0\home\00000001\savedata\<SAVE_DIR>\` (portable: `<RPCS3>\portable\dev_hdd0\`) | Manage › Save Data › Save Manager › "View Folder" | the save folder | [VERIFIED] |
| PSP | PPSSPP | `<exe folder>\memstick\PSP\SAVEDATA\` (installed builds: the path in `installed.txt`, else `Documents\PPSSPP\`) | game screen › "Savedata manager" | the save folder | [VERIFIED path; labels LIKELY] |
| Vita | Vita3K | `%APPDATA%\Vita3K\Vita3K\ux0\user\00\savedata\<id>\` (portable: `<exe>\portable\fs\`) | Save Data Manager › "View Folder" | the save folder | [VERIFIED path; labels LIKELY] |
| Any (RetroArch) | RetroArch | `<RetroArch folder>\saves\<core>\` (sorted by core by default since v1.16) | none | the `.srm` | [VERIFIED] |
| PC | Ludusavi | the folder given to `--path` | `ludusavi backup --force --path <DIR> "<Game Title>"` | the game's backup folder or zip | [VERIFIED] |
| PC | Cracked / pre-installed release | depends on the emulator: `%APPDATA%\GSE Saves\<appid>\` [VERIFIED], `C:\Users\Public\Documents\Steam\CODEX\<appid>\` [LIKELY], or the game folder via `local_save_path` (full list §5.6) | none | the `<appid>` folder | mixed |

Left out until checked against source: Citron, Sudachi and yuzu on PC (same layout as Eden, unverified), and RetroArch's Windows menu path to its save folder.
