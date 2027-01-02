<p align="center">
  <img src="docs/images/banner.png" alt="Rune Factory 4 Special, Android port with dual screen support" width="100%">
</p>

<p align="center">
  <a href="https://github.com/aziib/runefactory4special-androidport/releases/latest"><img src="https://img.shields.io/github/v/release/aziib/runefactory4special-androidport?style=for-the-badge&color=2f9e6e&label=Download" alt="Download"></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20%C2%B7%20ARM64-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 10 or newer, ARM64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-3b7ddd?style=for-the-badge" alt="GPLv3"></a>
  <a href="https://github.com/sponsors/aziib"><img src="https://img.shields.io/badge/Sponsor-GitHub-ea4aaa?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="GitHub Sponsors"></a>
  <a href="https://ko-fi.com/megaaziib"><img src="https://img.shields.io/badge/Donate-Ko--fi-ff5e5b?style=for-the-badge&logo=kofi&logoColor=white" alt="Ko-fi"></a>
</p>

> [!NOTE]
> **👋 This is my first recompilation project!**
> If you enjoy it and want to help me make more recomp projects, you can [become my GitHub sponsor](https://github.com/sponsors/aziib) or [donate on Ko-fi](https://ko-fi.com/megaaziib). Thank you! 💚

This is an unofficial Android port of the **PC (Steam) version of Rune Factory 4 Special**. It is not a Windows emulator such as Wine or Box64. The app translates the game's own x86-64 code to ARM64, and replaces the Windows, graphics, sound and controller parts with Android ones.

> [!IMPORTANT]
> **You need your own copy of the game.** No game data or game program is included. [Buy Rune Factory 4 Special on Steam](https://store.steampowered.com/app/1580240/Rune_Factory_4_Special/).

## 🎮 Dual screen support

The second screen works like the bottom screen of the Nintendo 3DS version. It is made for dual screen handhelds such as the **Retroid Pocket Duo**, **AYN Thor** and **AYANEO Pocket DS**.

<p align="center">
  <img src="docs/images/dual-screen-devices.png" alt="Illustration of the port on the Retroid Pocket Duo, AYN Thor and AYANEO Pocket DS" width="100%">
</p>

<p align="center"><sub>Real pictures from the port, placed in simple drawings of the devices. These are not photos.</sub></p>

The Retroid Pocket Duo is the device used for testing. The AYN Thor and AYANEO Pocket DS use the same standard Android second display, but I have not tested them myself yet. If you own one, please [tell me how it runs](https://github.com/aziib/runefactory4special-androidport/issues).

<p align="center">
  <img src="docs/images/second-screen.png" alt="Second screen showing an item, an option and a request" width="100%">
</p>

- **Live map** with you and the townspeople on it, plus date, time, money, HP and RP
- **Bag, notebook and Escape** as touch buttons (Escape teleports you back to town)
- **Descriptions** of the item, option or request you have selected
- **Dark theme with the logo** on the title screen, in videos and in cutscenes

While you type a name, the second screen hides so that the Android keyboard stays visible.

No second screen? The game plays normally on one screen.

## ✨ Features

- Runs from your own Steam game folder, or from one compressed `.sqsh` image (SquashFS with zstd or gzip blocks) read directly without unpacking it
- Import and export saves from the start screen or from the full settings screen: saves travel as a .zip with the slot file(s) (rf4_s01.sav ... rf4_s20.sav) and the one rf4_sys.sav (which records the used slots and their names); a used slot offers cancel / overwrite / next empty slot, and export writes one zip with every slot and rf4_sys.sav into Download
- Backup of the app settings (Export / Import app settings): control layout, control positions, screen boxes, theme, language and more, saved as a text file in Download
- Xbox or Nintendo button layout, with matching button pictures in the game
- Touch buttons that hide when a gamepad is connected, with adjustable opacity
- Press Android **Back** while playing to open the port's settings
- Optional frame rate display, kept clear of the phone's rounded screen corners
- **Render resolution** slider (40%–100%, in Appearance and in the in-game pause menu next to the screen orientation): below 100% the game draws into an offscreen buffer of that size which is stretched over the picture at swap time with sharp pixels (nearest neighbour, no blur) — less GPU work and less heat on long sessions, while touches and the game's own coordinates stay exact
- **FPS limit** (settings → Controls, right under *Show frame rate*, and in the pause menu): **Auto** (the default), 60, 45, 30 or 15 fps. Frameskip keeps the game logic at 60 ticks per second on a fixed wall clock grid (normal game speed), only the picture is drawn and shown less often (45 → 3 of 4 ticks, 30 → every second, 15 → 1 of 4). **Auto** holds 60 fps and shows 30 fps only while the loop cannot keep the 60 Hz pace for two 5 s windows in a row (at any render resolution — the resolution is never changed), then tests 60 fps again; a fixed value always shows that many frames
- Game files are read from the `.sqsh` image in runs: every run of blocks a read needs is fetched with one system read (up to 8 MB) instead of a 1 MB window per block, and the decompressed block cache keeps 64 MB, so the slow card is read far less and the stutters while the game streams its data are shorter. `vfs: slow read …` lines in the log name any read that took 25 ms or more, and the 5 s `perf:` line shows `rd` (MB actually read from the card) next to `mb` (MB given to the game)
- The second screen draws its small sprites with sharp pixels (nearest neighbour), no smoothing blur
- The `.sqsh` reader fetches a 1 MB read-ahead window and keeps a 20 MB block cache, so a slow memory card costs far fewer small reads during map/asset loads
- Total play time in the pause menu (it only counts while the game really runs, not while the emulator's own menu is open)
- **Keep running in background** (on by default): a small notification keeps the paused game in memory while you open other apps (optional foreground service)
- **Export log** in the full settings screen for bug reports (performance, image and error lines)
- Built-in cheats, all off by default, for every start or only while playing ([list](#-cheats))
- **Mods from .zip files** (Nexus Mods, translations, ...): install them in the settings, switch each one on or off, move them up/down with ▲ ▼ (the mod higher in the list wins when two mods carry the same file), or remove them. In game the changes wait for a restart: a card above the list offers Restart game (keep the changes) or Cancel changes. The Indonesian translation mod is installed the same way; its files are no longer packed in the app

## 🪄 Cheats

There are two ways to turn cheats on:

- **On the start screen:** open **Cheats** and choose what should be on. The app remembers it, and the game starts with those cheats.
- **While playing:** press Android **Back** and open **Cheats**. These changes count until you close the game. Money, points, materials and item amounts can only be changed here.

| Group | Cheats |
| --- | --- |
| Player | God mode, infinite HP, infinite RP, infinite HP for companions, one hit kill, damage multiplier |
| Time | Freeze the time of day, time of day speed, game speed |
| Money and materials | Set money, Prince/Princess Points, lumber, material stone, compost level and tourists |
| Items and farm | Items are not used up, amount of a backpack item, infinite fodder, infinite water in the watering can |
| Experience | Max or multiplied experience and skill experience |
| Friendship | Max or multiplied friendship with villagers and monsters |

> [!WARNING]
> What you gain with a cheat is saved with your game. Use **Export saves to a zip** first, so that you can go back.

## 📱 Setup

**You need:** an ARM64 device with Android 10 or newer and OpenGL ES 3.2, and the Steam version of the game.

### 1. Copy the game to your device

1. Install Rune Factory 4 Special on your PC with Steam.
2. In Steam, right-click the game, then choose **Manage → Browse local files**.
3. Copy the whole `Rune Factory 4 Special` folder to your device's storage or memory card. The folder must contain `RF4S.exe`, `emotedriver.dll` and the `Bundle` folder.

### 2. Install the app and choose the folder

1. Download the APK from the [latest release](https://github.com/aziib/runefactory4special-androidport/releases/latest) and install it. Android may ask you to allow installing from this source.
2. Open the app and tap **Choose the PC game folder**.
3. Allow file access when Android asks. The app reads the game straight from your folder.
4. Tap **Choose the PC game folder** again if needed, and select the folder you copied. A checkmark shows **Game folder loaded**.

#### Or use a `.sqsh` image instead of the folder

The game files can live in one SquashFS image and be read block by block, without unpacking it. Only `zstd` and `gzip` blocks are supported (an `lz4`, `xz`, `lzo` or `lzma` image is refused with a message). For example on a phone with Termux and `squashfs-tools`:

```
mksquashfs "Rune Factory 4 Special" rf4s.sqsh -comp zstd -Xcompression-level 4 -b 128K -no-xattrs -no-exports
```

(`gensquashfs -c zstd -X level=4 -b 131072 -D "Rune Factory 4 Special" rf4s.sqsh` from `squashfs-tools-ng` makes the same kind of image.) On the start screen (or in the in-game settings) tap **Choose game file**, then **.sqsh game file** in the little pop-up, and pick the image. Mods keep working: their files are laid over the image from a small folder in app storage, so the image is never changed. The game writes saves and settings to the usual save folder.

#### Mods

Mods are ordinary `.zip` files (for example the Indonesian translation or a mod from Nexus Mods). In the settings open **Mods → Install mod from .zip** and pick the archive; its files are unpacked into app storage and laid over the game under `Bundle/00_mods`, without touching the game files or the `.sqsh` image. Every installed mod has a switch (on/off) and a new or changed mod needs a new start of the game, so the game asks to restart (in game) or uses it the next time it starts. Long-press a mod to remove it. Text archives (`.jpn`) answer every language name the game asks for, and `.bntx`/`.bfres` pictures answer every localized name, so most PC and Switch mods work as they are.

##### Code mods (patches to the game's machine code)

A mod can also change how the game itself behaves — for example the party limit. Put a file named `rf4s-patches.txt` in the mod zip (anywhere; it is not laid over `Bundle`). It is a plain text file, one patch per line:

```
# Example block name — starts a new block
1ea010 80fa02 80fa04
1ea02d 80f902 80f904
```

Each line has three hex fields: the address inside `RF4S.exe` (its RVA, `0x` optional), the bytes the unmodified game has there, and the bytes to put there instead. (The two lines above are real addresses from RF4S.exe 1.0 — they only lift the 2-slot checks inside the companion recruit function; a complete mod needs every other place listed in the party notes.) A `#` line names a mod and starts a block; a block is applied only when **every** expected byte of that block matches the game's own `RF4S.exe`, so a patch written for another game version is skipped whole instead of half-applied. `-` as expected bytes skips the check. Enabled code mods are merged in the mod list order (the mod highest in the list wins) and applied when the game starts, before the recompiler translates the code; the log shows `code mods: … patch(es) applied, … block(s) skipped`. A code mod is installed, switched on/off, moved and removed exactly like any other mod, and needs the same restart.

### 3. Import your save (optional)

1. On your PC, press <kbd>Win</kbd> + <kbd>R</kbd> and open `%APPDATA%\Rune Factory 4 Special`.
2. Put the `.sav` files in a zip. They have names like `rf4_s00.sav` and `rf4_sys.sav`.
3. Copy the zip to your device and tap **Import saves from a zip**.

Saves with the same name are replaced, and the old ones are kept as `.bak` files. **Export saves to a zip** lets you make a backup or take your progress back to the PC.

> [!WARNING]
> Uninstalling the app can delete its saves. Export them first.

### 4. Play

1. Set **Button layout** to Xbox or Nintendo.
2. On a dual screen device, turn **Second screen** on.
3. Tap **Start game**.

## 🔨 Build it yourself

You need:

| Tool | Version |
| --- | --- |
| JDK | 11 or newer (17 used) |
| CMake and Ninja | CMake 3.20 or newer |
| Android SDK build-tools | 36.0.0 |
| Android SDK platform | 36 |
| Android NDK | 28.2.13676358 |
| Bash | Git Bash on Windows, or the normal shell on Linux and macOS |

With Android's `sdkmanager` you can install the Android parts like this:

```bash
sdkmanager "build-tools;36.0.0" "platforms;android-36" "ndk;28.2.13676358"
```

Then build:

```bash
git clone https://github.com/aziib/runefactory4special-androidport
cd runefactory4special-androidport
export ANDROID_HOME=/path/to/android-sdk
bash android/build.sh
```

The script downloads SDL 2.32.10 from its official release, checks it, and writes the app to `dist/runefactory4s.apk`. No game files are needed to build. I have only built it on Windows so far.

The first build makes your own signing key, `android/debug.keystore`. Android does not install your build over the released APK, because the keys differ. Export your saves, uninstall the old app, then install yours.

### What is in the source

| Folder | What it does |
| --- | --- |
| `recomp/` | Reads the PC program and translates its x86-64 code to ARM64 |
| `runtime/` | Stands in for Windows, Direct3D, sound, video and controllers |
| `android/` | Launcher, settings, touch buttons, second screen and the build script |
| `third_party/` | Zydis, bcdec and the zstd decoder (for the `.sqsh` image reader) |

## 🐞 Known limits

- This is an early version. Only part of the story has been tested, so keep backups of your saves.
- The app is made for the Steam version of the game. Other versions may not work.
- The intro video uses Android's own video decoder since 0.5. If it lags or looks wrong, please open an issue with your device name.

## 💚 Support

This is my first recompilation project, and I would love to make more. If you want to support that:

- [Become my GitHub sponsor](https://github.com/sponsors/aziib)
- [Donate on Ko-fi](https://ko-fi.com/megaaziib)
- Star the repository and report problems you find

## 📄 License and credits

The source code of this port is under the [GNU GPL v3](LICENSE). It uses [SDL](https://www.libsdl.org/) (zlib), [Zydis](https://github.com/zyantific/zydis) (MIT) and [bcdec](https://github.com/iOrange/bcdec) (see its license file). The cheats follow the ideas of FLiNG's PC trainer, rebuilt for this port. No part of the trainer is included.

This is a fan project. It is not made, approved or supported by Marvelous, XSEED Games or Valve. Rune Factory 4 Special, its logo, its artwork and the game pictures shown here belong to Marvelous Inc. and its licensors, and are not covered by the GPL.

#### Game code trace (for mod development)

Settings → **Diagnostics (mod development) → Game code trace** (off by default, needs a game restart): the app samples the program counter of the game thread 250 times a second during play, so the code of `RF4S.exe` that really runs can be seen without a debugger. The samples are written to their **own file** `code-trace.txt` next to `log.txt` (never mixed into the game log): every line starts with `##` (header) or is `<rva> <hits> <pct> <function>+<offset>`, where the function start and size come from the program's exception table (`.pdata`). The summary shows the hottest instructions and the hottest functions and is rewritten every 5 seconds while the game runs. The main log gets just two marked lines (`codetrace: ## enabled …` and `codetrace: ## stopped …`). **Export log** adds the trace after a clearly marked `===== CODE TRACE =====` banner.

#### Runtime mods (a small script the app runs)

A mod can also add a behaviour that lives in the app runtime. Put a file named `rf4s-runtime.txt` in the mod zip; the app joins the enabled mods' files (list order) and hands them to its script interpreter. With no such mod the app runs with no runtime behaviour at all.

```
# comment
on mapchange:                       # once when the player's map id changes (player actor +0x54)
on tick every 12:                   # every N frames ("on tick:" = every frame)
on recruit:                         # when a companion joins slot/char (globals slot, char)
  statements...
end
```

Statements: `name = expr`, `x.y = expr` (field write), `if cond: ... else: ... end`, `for v in a, b, ...: ... end`, `while cond: ... end`, `break`, `continue`, calls such as `log("text", value)`.

Expressions: numbers, `"strings"`, variables, `+ - * / %`, `== != < <= > >=`, `&& || !`, unary `-`, field access on an actor pointer: `.x .y .z .map .char` (actor+0x58 / 0x5c / 0x60 / 0x54 / 0x08). Builtins: `player()`, `party(i)` (g_playerActor index, 0 player, 1..4 companions), `tiles(n)` (1 tile = 8 script units = 8<<12 world units), `dist2(a, b)`, `abs`, `min`, `max`, `peek8/16/32(addr)`, `poke8/16/32(addr, value)`. Every event body has a step limit so a wrong script cannot hang the game. The mod zip of this project ships:

```
on mapchange:
  map = player().map
  n = 0
  for s in 3, 4:
    p = party(s)
    if p != 0:
      if p.map != map:
        p.map = map
      end
      if dist2(p, player()) > tiles(8) * tiles(8):
        if n == 0:
          p.x = player().x + tiles(1)
        else:
          p.x = player().x - tiles(1)
        end
        p.y = player().y
        p.z = player().z
        n = n + 1
      end
      ch = p.char
      if ch < 48:
        rec = peek64(guest(0xe9c490) + 8 * ch)
        if rec != 0:
          poke16(rec + 188, map)
          poke32(rec + 192, p.x)
          poke32(rec + 196, p.y)
        end
      end
    end
  end
end
```

#### Native plugins (.so) — runtime API v1

Besides the script (`rf4s-runtime.txt`), a mod zip may carry an arm64 native plugin: `rf4s-plugin.json` (manifest) and `plugin.so`. Both are kept hidden in the mod folder and never laid over `Bundle`. The manifest is:

```json
{ "id": "com.example.party4", "name": "Party 4 runtime", "version": "1.0.0", "api": 1,
  "description": "…", "hooks": ["tick", "mapchange"], "permissions": ["party", "mem.read", "mem.write", "log"] }
```

`hooks` gates what the app dispatches (`tick`, `mapchange`, `recruit`); `permissions` gates the host functions (`mem.read`, `mem.write`, `party`, `log`). The library exports `rf4s_plugin_api` (must return 1), optionally `rf4s_plugin_hooks`, `rf4s_plugin_init(const Rf4sHost*)`, `rf4s_plugin_tick(uint64_t)`, `rf4s_plugin_event(const Rf4sEvent*)` — the exact structs are in `runtime/rt_plugin_api.h`. Build: `clang --target=aarch64-linux-android29 -O2 -fPIC -Iruntime -c plugin.c -o plugin.o` and link as a shared library with lld.

Modelled on ProCraft's plugin system: **trust by digest** (a plugin is listed in Mods but not loaded until the player taps *Trust this plugin*, which stores the SHA-256 of manifest + library; a changed plugin needs approval again — restricted mode by default), **specified hooks only**, **api version check**, **permission-gated host calls**, and a **slow tick is stopped** (a tick longer than 100 ms switches the plugin off for the session). A native library runs inside the app process and cannot be sandboxed like ProCraft's WebAssembly, so only trust plugins you know.

#### Runtime script — more of the language (0.10.26)

- **Top-level code** runs once at start (an init block) before any event: set up arrays, call `modvar`, log.
- **Functions**: `func add(a, b): return a + b end` (parameters are plain variables). `return` works anywhere.
- **Arrays**: `arr = [1, 2, 3]`, `arr[0]`, `arr[0] = 5`, `len(arr)`, `push(arr, v)`, `pop(arr)`, and `for x in arr:`.
- **More hooks**: `on talk:` (talking to an NPC; global `talk` = char id), `on input:` (a pad button pressed; globals `input` = newly pressed bit mask, `input_all` = held mask; button index = SDL_CONTROLLER_BUTTON n), alongside `on mapchange:` (`map`, `map_old`), `on tick [every N]:`, `on recruit:` (`slot`, `char`).
- **More builtins**: `btn()` (held buttons), `toast(text, ...)` (short Android message on the game screen), `modvar("name")` / `modvar("name", value)` (a number remembered across runs in the mod's own save file `files/mod_saves/<mod>.sav`, see 0.10.32), `guest(rva)`, `peek8/16/32/64`, `poke8/16/32`, `len`, `push`, `pop`.
- **Character stats**: `.hp`, `.hpmax`, `.rp`, `.rpmax` on an actor pointer (writable: `hp`, `rp`).

#### Mod manifest (mod.json) and per-mod settings (0.10.27)

A mod zip may carry a `mod.json`:

```json
{ "name": "Party 4", "version": "1.0", "author": "…", "description": "…",
  "requires": ["mod-bahasa-indonesia"],
  "settings": [ { "key": "gap", "label": "Tile distance", "type": "number", "def": 1, "min": 1, "max": 8, "step": 1 },
                { "key": "autoteleport", "label": "Teleport after map change", "type": "bool", "def": 1 } ] }
```

The Mods page shows the manifest name, version, description and a warning when a required mod (`requires`, matched by mod folder id or name) is missing or switched off. **Mod settings** opens the switches/numbers; choices are stored as `modset.<mod>.<key>`. A runtime script reads them with `setting("key")` (or `setting("key", default)`). Script expressions also accept bitwise `&` and `|` and comparisons (`a & 8 != 0`).

#### Per-ID text patch (rf4s-text.txt, 0.10.28)

A mod can replace single entries of a game text archive without shipping the whole 5 MB file. Put `rf4s-text.txt` in the mod zip:

```
count = 113348          # the archive to patch, chosen by its number of entries (the main dialogue/UI text rf3mc has 113348)
# file = rf3mc.eng      # optional label only
123 = Halo, dunia       # entry id = new text (\n for a new line)
```

`count` selects the archive (its TEXT header stores that count); `file` is a comment. When the game has loaded an archive with that count, the runtime rewrites the index entry of each patched id to a string allocated in the guest heap (the archive's own offset field, so no extra hooks are needed). The matching entry count can be found with the code trace / a small script. Text archives are not modified on disk.

#### Native plugin API v2 (0.10.28)

`RF4S_PLUGIN_API` is now **2** (plugins built for api 1 still load). `Rf4sHost` gained, after the api 1 fields (use only when `host->api >= 2`):

| Field | Permission | What it does |
|---|---|---|
| `toast(const char* text)` | `ui` | short Android toast on the game screen |
| `buttons()` | `input` | held pad buttons (bit n = SDL_CONTROLLER_BUTTON n) |
| `setting(const char* key, int64_t def)` | — | value of a `mod.json` setting (`setting("key")` in scripts) |
| `call(rva, argc, argv)` | `call` | runs the game function at `RF4S.exe + rva` (win64 args, up to 6), returns RAX — powerful and able to crash; only for trusted plugins |

New hooks for `rf4s_plugin_hooks` / manifest `hooks`: **`talk`** (event `a` = char id of the NPC talked to) and **`input`** (event `a` = newly pressed buttons, `b` = held). Add the matching strings to the manifest `permissions` (`ui`, `input`, `call`).

#### Plugin code hooks (manifest "rvas") and script events (0.10.29)

A plugin can run code right before a game instruction by listing hooks in `rf4s-plugin.json`:

```json
{ "rvas": [ { "rva": "0x1ea0e2", "expect": "6683ff30", "id": 1 } ] }
```

The app checks the expected bytes (a mismatch skips that hook, so a hook for another game version never fires), registers it with the recompiler before translation and calls the plugin's `void rf4s_plugin_codehook(uint32_t id, Rf4sRegs* regs)` (id = the `id` from the manifest; `regs->r[0..15]` = rax, rcx, rdx, rbx, rsp, rbp, rsi, rdi, r8..r15). Register changes take effect for that instruction. The plugin must export `rf4s_plugin_codehook` (use `Rf4sRegs` from `runtime/rt_plugin_api.h`, API 2). `call()` (v2 host) plus a code hook is the full replacement for a C++ hot patch.

Scripts got a tiny **event bus**: `emit(id, a, b)` runs every `on event:` handler; they read globals `ev` (id), `ev_a`, `ev_b`. Recursion is limited (4 levels).

#### Developer test menus (＊) — setting (0.10.30)

The script archive `rf3.mc` still contains the developers' own test menus: choice lists whose items start with `＊` (e.g. `＊Skip 1`, `＊Cheating Conversation`, `＊Invite`, the 34-choice test menu in banks 252/292). The official Steam update of **17 Dec 2021** removed the *exe-side* debug functions (the `debugMenuEnabled` config and friends), but the script data was never cleaned; with the modified party script some of those condition talks became reachable again.

Settings → **Diagnostics (mod development)** → **Developer test menus (＊)** (default **off**): off hides them by replacing each of those `PROMPT_CHOICE` statements — plus every entry point of the two developer banks (252, 292: their map-enter scenes show `＊Debug Start after OP ends` and force `SetPlayerMale 0`) — in the script image that the game already loaded (guest heap) with `RET` (0xFFFF); on leaves the data untouched. The patch works on the script bytes only: the app carries the offset tables of the script with this project's party patch and of the stock `rf3.mc`; for any other script version/most other script mods the bytes do not match and nothing is changed. On disk nothing changes; the setting takes effect on the next start.


#### Mod save data, script code hooks and fixes (0.10.32)

- **Mod save data (separate from the game saves):** every enabled mod gets its own small save file in `files/mod_saves/<mod id>.sav` (`key value` lines). The runtime reads and writes the data of the enabled mods only (the mod's `#!mod <id>` line in the merged runtime file names its active mods); a mod that is switched off keeps its data on disk but nothing of it is loaded. `modvar("k")` / `modvar("k", v)` now read and write this per-mod save. Settings → **Mod save data** → **Export mod saves** / **Import mod saves** packs or restores every mod's file as `Download/rf4s-mod-saves-<date>.txt` (`@mod <id>` sections). Importing in game asks to restart so the new data is loaded.
- **Script code hooks (generic bridge):** a runtime script can run before a game instruction:
  ```
  hook 0x1daf50 skip 0x1db06e:
    ...statements...   # reg(i), setreg(i, v), skip(), call(rva, a0..a3), peek/poke64, farmidx(mid), farmactor(fidx)
  end
  ```
  `#!mod`-aware script handlers all get the usual language and builtins; `skip()` jumps to the hook's skip address. Hooks are registered before translation (ids 60..89) and a hook for another game version simply never fires (the mod supplies the matching code patches).
- **`on load:`** fires on the next game tick after the game opened a save slot (`rf4_sNN.sav`) for reading, so a mod can restore its own state after a load.
- **Party 4 mod (updated zip in Download):** companions 3/4 are staged and restored by the mod's script over the code-hook bridge when the game's scene object (2 companion slots only) stages companions for festivals/scenes (loop bounds patched 2→4 at 0x1db072, 0x1dc724, 0x1dd473). The party roster of companions 3/4 is stored in the mod's save file (`pc3/pf3/pc4/pf4`), brought back after a game load, and monsters that are no longer in the party get their stale farm "party" bit cleared (no more party-member dialog for a barn monster).
- **Restart in landscape fixed:** restarting the game no longer kills the freshly started game process (force close). `GameActivity.restartGame()` ends the `:game` process right after asking the launcher to restart, and `LauncherActivity` waits until the old `:game` process is gone before starting the new game.
- **Performance:** decoded-pixel cache (48 MB LRU) for software-unpacked BC7/S3TC textures (they were decoded again on every scene load; Mali-G52 has no hardware BC7/S3TC), up to 5 threads for big decodes, larger SquashFS block cache (96 MB data / 2 MB metadata), and steadier auto frameskip (windows with a big one-off stall are ignored, 3 slow windows needed, longer waits before retrying 60 fps).


#### Save import/export fixes (0.10.33)

- **Slot checksum:** a slot save file (`rf4_sNN.sav`) starts with the CRC32 (IEEE, little endian) of the next `0x223A4` bytes; the game refuses a slot whose CRC does not match ("corrupt save"). Import now rebuilds that CRC when a slot file was edited/transferred with an old checksum (logged as `saves: repaired slot checksum ...`).
- **rf4_sys.sav merge:** importing no longer replaces the whole system save with the zip's copy. The current system save (its other slot records and settings) stays; the slot metadata record (`0x4F0 + (slot-1)*0xA4`) of every imported slot is copied from the zip's system save — also when the slot keeps its number (Overwrite, previously not updated) — the slot bitmap is synced to the slot files on disk and the CRC32 at offset 4 from offset 8 is rebuilt. A renamed slot takes the metadata record of its source slot.
- **Loading/export wait:** import and export now run in the background with a non-cancelable "Importing/Exporting saves…" progress dialog; the result, the slot records notice, and the "Restart the game?" question appear only after the files are closed and synced to disk (export waits 250 ms after the zip is finished), so the game is never forced to restart during an unfinished import/export. The fixed save zip `Download/rf4s-saves-fixed-20270101.zip` was rebuilt with a correct slot CRC (Tara/Follo barn flags cleared to `0x1004`).


#### Mod save loading + party mod restore (0.10.34)

- **Save load event fixed:** the runtime now recognises a save slot being opened for reading with the correct file name (`rf4_sNN.sav` is 11 characters, not 12) and logs `rtmods: save slot opened -> on load`; previously `on load:` never fired, so a mod could not restore its saved data after a game load.
- **Mod-owned save data:** each mod has its own file `files/mod_saves/<mod id>.sav` with a `#!mod <mod id>` owner header; only the enabled mod with that id loads and writes it (another mod's file is refused, logged as `belongs to mod ... skipped`). `modvar()` / new alias `modsave()` are the script commands that ask the runtime (app storage layer) to store/load a mod's own data; the app only provides the storage, per-mod isolation, export and import (headers are restored on import). Saved values are kept untouched until a game save is actually loaded — a new run no longer wipes them before loading.
- **Party mod updated (rf4_saves zip):** `update_roster` only forgets companion 3/4 when they were in the party in this session and then left; `on load:` restores saved companions; for a monster companion whose field actor is not spawned after load the script calls the game's own farm monster spawn pass (`0x1e4540` with the farm manager) once and retries on the next map change.


#### Scene staging restore hardening (0.10.35)

- Companion 3/4 scene staging no longer loses the companions: the staged snapshot stays valid until the companion is
  really back in a party slot (`party_has(char)`), the restore tries the farm spawn pass for monsters when the field
  actor is missing, and a tick fallback restores staged companions once the scene flag is cleared (or after 30 s).
  Roster saving skips staged slots and waits 4 checks before forgetting a companion that left, so a scene can no
  longer wipe the mod save data of companions 3/4.
- After a scene ends and on every map change the visibility bit of all companions (slots 1..4) is set again, fixing
  companions 0/1 staying invisible until talked to after festivals / morning scenes.
- Mod script log budget raised to 1200 lines; the verbose per-map-change companion log was removed so stage/restore
  diagnostics stay visible.


#### Safe main save + mod overlay (0.10.36)

- **Main save stays clean from the Party 4 mod:** before the game copies its barn array into the save buffer
  (memcpy inside the save packer at `0x7e535`), the mod's script hook temporarily clears the party/staged bits
  (`0x1a0`, `0x800`, `0x100000`) of the farm records of companions 3/4 and puts the barn bit (`0x4`) back, then
  restores the live flags right after the copy. The main save therefore always holds only the game's native two
  companions; the extra two stay normal barn monsters (usable when the mod is switched off). Companions 3/4 live
  only in the mod's own save file (overlay).
- **Generic pre-save backup:** whenever the game opens a slot save file for writing, the runtime copies the previous
  file to `<slot>.sav.pre` first (independent of any mod). The generic `on load` event and this backup happen in the
  runtime, not in mod code.
- **Companion visibility fix reverted:** forced visibility pokes on map change / scene end were removed (they made the
  engine skip loading the companion models, so all companions looked invisible until spoken to or fighting).
- **Repaired save + overlay file:** `Download/rf4s-saves-fixed-20270101-1700.zip` (slot checksum valid; main party
  Kuroku + Tara, Silpel & Onobi set back to normal barn flags `0x1005`) and
  `Download/rf4s-mod-saves-fixed-20270101.txt` (mod overlay: companion 3 = Silpel 79/farm 5, companion 4 = Onobi 153/farm 7).


#### Mod save data never erased on transitions (0.10.37)

- The mod save roster is no longer cleared when companion slots are empty for a moment. Saving, going to the title,
  loading, menus and scenes clear the party arrays temporarily; the old debounce could still erase `pc3/pc4` during a
  save > title > load test. Now the saved values are only replaced when a new companion really occupies that slot.
- `farmspecies(species)` fallback: when a monster companion's barn index is not stored in its actor field (it was
  saved as `pf=200`), the barn record is found by species id (preferring a record still marked as party). Fixes
  companions that could not be restored after a load.
- `restore_one` checks `party_has(char)` (any slot) instead of the exact slot, and skips a companion that the game
  already restored, so pending restores finish and never land twice.
- Repaired save + overlay for the reported save: `Download/rf4s-saves-fixed-20270101-1720.zip` (native party Silpel +
  Tara; Kuroku and Onobi restored to normal barn flags) and `Download/rf4s-mod-saves-fixed-20270101-1720.txt`
  (overlay: companion 3 = Kuroku 97/farm 0, companion 4 = Onobi 153/farm 7).


#### Cutscene companion visibility + long-session memory (0.10.38)

- Party 4 mod (script 0.10.42 in `Mod Party 4 RF4S.zip`): companion 3/4 visibility now mirrors the native
  companions (slots 0/1): when the game hides the native two for a cutscene / bathhouse / story event / festival
  (`hidden flag 4` or opacity 0 at `actor+0x244`), the extra companions are hidden the same way, and when the
  native companions are shown again the extras are shown too (opacity 1.0, hidden bit cleared). Previously the
  script forced them visible all the time, so they stayed on screen during cutscenes.
- Guest heap allocator: when the exact size class has no free block it now reuses the next larger free class
  instead of growing the arena; long sessions were pushing the guest heap from 730 MB to 1.26 GB, causing
  Android page reclaim/swap and the slowdown seen after ~40 minutes.
- Smaller warm caches: decoded texture cache 32 MB (dropped when the app goes to background) and SquashFS block
  cache 512 data blocks (64 MB) / 192 metadata blocks.
- Reminder: the diagnostic "Game code trace" (250 Hz thread sampling) should stay off for normal play; it costs CPU
  and jitter over a long session.


#### Mod save snapshot on game save (0.10.40)

- New generic runtime event `on save:` (fired on the next game tick after the game closes a slot save file it opened
  for writing; detected in the runtime `fclose`, independent of any mod). Runtime mods also get `on load:` as before.
- Party 4 mod script 0.10.44 uses `on save:` to record the actual contents of companion slots 3/4 at the moment the
  player saves: companions sent back to the barn leave the slots empty, so the mod save file is emptied too and a
  reload no longer brings back dismissed companions. Transient empty slots during save > title > load transitions
  never touch the file because only a real game save writes the snapshot.
- Reset helper: `Download/rf4s-mod-saves-reset-20270102.txt` (all zeros) to clear an old roster once.
