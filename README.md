# SaveSwap

**Move your game saves from your PC to your Android handheld without digging through folders.**

You played on your PC, and now you want to keep going on your handheld. Normally that means finding the right
emulator folder buried somewhere in `Android/data`, guessing which file is the save, and hoping you don't break
it. SaveSwap does that part for you: it finds every emulator's saves, swaps in the newer one from your PC, and
**always takes a backup first**, so you can undo with one tap.

Built for the AYN Thor and other Android gaming handhelds, and set up for the common
[RGC Thor starter guide](https://youtu.be/lNfo6MkyPpk) layout. Works with a D-pad and gamepad, no touch needed.

![Home screen: every installed emulator with its status](docs/screenshots/home-list.png)

> **Early release (v0.1.0).** It's fully tested on a computer, but **not yet on a real device**. Your saves are
> backed up before every change, but keep your own copy of anything you can't lose until the first device
> reports are in.

---

## Download

1. Go to [**Releases**](../../releases/latest) and download `SaveSwap-0.1.0.apk`.
2. Open it on your handheld and allow installing from your browser or file manager when Android asks.
3. Open SaveSwap. It walks you through the permissions each emulator needs.

Needs Android 11 or newer. SaveSwap has **no internet permission**: nothing you do in it leaves your device.

---

## How it works

```mermaid
flowchart LR
    A["💻 Copy your save<br/>from the PC"] --> B["🎮 Pick the game<br/>in SaveSwap"]
    B --> C["👀 Check the preview<br/>From → To"]
    C --> D["📦 Backup is taken<br/>and checked"]
    D --> E["✅ New save written<br/>and checked"]
    E -.->|"changed your mind?"| F["↩️ Undo puts<br/>the old save back"]
```

### 1. Find your game

Pick an emulator, then a game. SaveSwap shows where its save lives on your handheld, and under **On your PC**
it tells you exactly which folder to copy from your PC emulator (Ryujinx, PCSX2, RPCS3, Dolphin and more).

![Game screen: where the save is and where to find it on your PC](docs/screenshots/game-main.png)

### 2. Check the preview

Tap **Replace with newer save…** and pick the file or folder you copied over (a zip works too). Before
anything changes, you get a ticket that says exactly what goes where, and where the backup will be saved.
If the save looks like it belongs to a different game, SaveSwap warns you and asks again.

![Replace preview: From, To and the backup location](docs/screenshots/apply-preview.png)

### 3. Replace

SaveSwap makes a backup, checks it, writes the new save, then checks every file it wrote. If anything goes
wrong partway, it puts your old save back on its own. When it's done, you get a receipt stub with the backup's
time. Tap it to open that backup.

![Done: the save was replaced and the backup stub is torn off](docs/screenshots/apply-done.png)

### 4. Undo any time

Every backup is listed on the **Backups** tab, newest first. Open one to restore it or delete it.

![Backups tab: every backup by emulator and time](docs/screenshots/backups-list.png)

---

## PC games (GameHub Lite, BannerHub, Winlator)

For Windows games running in a container ("bottle"), SaveSwap finds Steam-emulator saves (CODEX, Goldberg/GSE
and others) and can restore a full [Ludusavi](https://github.com/mtkennerly/ludusavi) backup from your PC.

![A bottle with its Steam-emulator saves](docs/screenshots/bottle.png)

---

## Supported emulators

| System | Emulators |
|---|---|
| Switch | Eden, Eden Duo, Citron Neo, Lemon |
| 3DS | Azahar, Azahar RF, Citra MMJ |
| DS | melonDS, WatermelonDS, DraStic |
| Wii U | Cemu, WatermelonU |
| GameCube / Wii | Dolphin |
| PS1 | DuckStation |
| PS2 | NetherSX2, NetherSX2 Turnip, ARMSX2 |
| PS3 | aPS3e, RPCSX, ARMSX3 |
| PSP | PPSSPP |
| PS Vita | Vita3K |
| Many systems | RetroArch |
| PC games | GameHub Lite / BannerHub, Winlator Cmod / Ludashi |

**Listed but locked:** GameHub (official), GameNative, Winlator and Play! keep their files where other apps
can't reach them without root, so SaveSwap shows them but can't change them.

---

## What the status badges mean

| Badge | Meaning | What to do |
|---|---|---|
| 🟢 **Ready** | SaveSwap can see the saves. | Nothing, you're set. |
| 🔵 **Tap to allow** | Android needs you to grant access to this emulator's folder once. | Tap it and choose **Use this folder**. |
| 🔵 **Needs Shizuku** | This emulator's folder can only be reached through [Shizuku](https://shizuku.rikka.app/). | Install Shizuku, start it, then tap the emulator. |
| 🔒 **Locked** | Android doesn't let other apps reach this folder. | Nothing SaveSwap can do without root. |

---

## Safety rules SaveSwap never breaks

- **No backup, no change.** The backup is written and checked before the first file is touched.
- **The emulator must be closed.** SaveSwap asks you to confirm it, and checks when it can.
- **It only touches that one save.** Nothing outside the game's own save folder or file is changed.
- **One change at a time.** A second change waits until the first is done.
- **Crash-safe.** If your device dies mid-write, SaveSwap tells you on the next start and keeps the backup ready.
- **Careful by default.** Folder routes that haven't been confirmed on real devices yet are read-only. You can
  turn on **Settings → Write through unchecked routes** if you're comfortable testing them.

Backups live in `SaveSwap/Backups` on your storage as plain zip files, so you can copy them to your PC too.

---

## Build it yourself

You need JDK 17 or newer and the Android SDK.

```bash
./gradlew :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Run the tests with:

```bash
./gradlew :core:test :app:testDebugUnitTest
```

The design behind it is in [`docs/2026-12-25-saveswap-design.md`](docs/2026-12-25-saveswap-design.md).

---

## Help it get better

The biggest help right now is **real-device reports**. If you try it, open an
[issue](../../issues) and say which emulator and app version you used, whether it showed **Ready**, and
whether a swap worked. Screenshots help a lot.

---

## License

SaveSwap is released under the [MIT License](LICENSE). The bundled Archivo font
([SIL Open Font License](app/src/main/assets/licenses/archivo-OFL.txt)) and Material Symbols icons
([Apache License 2.0](app/src/main/assets/licenses/material-symbols-LICENSE.txt)) keep their own licenses.
