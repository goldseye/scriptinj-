# Native DLL mod template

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
2. Open **dll loader** in Goldeneyes and tap **import dll**.
3. Pick the file so it shows in the list. Picked files load in list order.
4. Tap **patch a game**, pick the game, and install the modded copy.
5. Start the patched game. The loader logs `[ge] dll loaded` or
   `[ge] dll failed` in logcat; this template also logs `ge_mod_template`.

Managed .NET assemblies (`.dll` files that start with `MZ`) are not native
libraries and are refused by the importer.
