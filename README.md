# NativeFridaInjector

A Frida script loader / executor for the **Meta Quest 3** (Android). Pair with the
headset's own Wireless Debugging bridge — **no PC required** — then spawn a game with your
scripts loaded from the first frame, or inject into it while it's running.

Made by **Native.py** · Discord `Native.py` (`1340057337251237948`)

## Features
- On-device **wireless ADB** pairing (LADB-style, via [libadb-android]) — guided setup, no computer.
- Load unlimited **`.js` / `.ts`** scripts, reorder them, toggle each on/off. `.ts` is transpiled best-effort.
- Add scripts from **Pastebin / GitHub raw / gist** links — downloaded with a "are you sure?" preview before trusting.
- Executor box to paste-and-run code on top of your library.
- Three ways to run: **Launch with scripts**, **Inject** into the running game, or **Launch + delayed inject** (0–100 s, for games that break when scripts load at startup).
- **App browser** with icons — pick the target game to spawn or attach to.
- Optional **frida-il2cpp-bridge** (Unity games) — prepended automatically. Version 0.14.0 is built in ([MIT](app/src/main/assets/frida-il2cpp-bridge.LICENSE), by vfsfitvnm); upload your own build to replace it, or reset back. Only works when the game's IL2CPP symbols match the bridge build.
- Two modes: **frida-gadget** (no root) or **root** (`frida-inject` via `su`).
- **In-app updates** — checks GitHub Releases on launch and offers to install new versions.

## Install
Sideload the APK from [Releases](../../releases/latest):
```
adb install -r NativeLoader.apk
```
No special flags needed.

## Setup (in-app)
1. Meta Quest phone app → enable **Developer Mode** for the headset.
2. Headset → Settings → System → Developer → **Wireless debugging** → on.
3. **Pair device with pairing code** → enter the port + code in the app's Setup tab.
4. Read the device's connect port and press **Connect** (or Auto / mDNS).
5. Pick a target in **Apps**, add scripts in **Scripts**, then **Launch** or **Execute** in **Run**.

## Build
Android Studio, or:
```
./gradlew assembleDebug
```

> For use only on apps and devices you own or are authorised to test.

[libadb-android]: https://github.com/MuntashirAkon/libadb-android


## Notes

yes i know it looks ai generated. because it is. if other tools add this and people complain it is ai and they use ai. tell them to complain about me, not the other tool's developers. I am the skid here not them. I made this just for me really because i was annoyed to keep plugging my headset into my pc. I will maintain this for however long i feel motivated so dont get angry it it randomly becomes unsupported by frida or deprecated.
