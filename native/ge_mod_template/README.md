# Native DLL mod template

> You do not need this folder to use mods. If you already have a finished
> `.dll` or `.so` mod, import it in Goldeneyes and you are done.

This folder is for people who make their own mod. The template only logs that
it loaded; add your mod code in `ge_mod.c`.

Quest Unity games load native arm64 shared libraries. They can have a `.so`
or a `.dll` name; the file must be a 64-bit little-endian arm64 ELF shared
object.

## Build

Use the Android NDK on a computer:

```sh
aarch64-linux-android24-clang -shared -fPIC -O2 -o ge_mod_template.so ge_mod.c -llog
```

Rename the output to `ge_mod_template.dll` if you want a `.dll` file name.

## Load it with Goldeneyes

1. Copy the built file to the headset.
2. Open **DLL mods** in Goldeneyes and tap **import dll**.
3. Tap each file you want to pick. Picked files load in the order you pick them: the first pick loads first.
4. Tap **patch a game**, pick the game, and install the modded copy.
5. Start the patched game. The app log (logcat) shows `[ge] dll loaded` or
   `[ge] dll failed`; this template also logs `ge_mod_template`.

PC .NET mods (`.dll` files that start with `MZ`) do not work on Quest and are
skipped by the importer with a message.
