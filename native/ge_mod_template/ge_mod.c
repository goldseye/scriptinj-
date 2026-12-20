// Minimal native DLL mod template for Goldeneyes (arm64 Quest games).
// Build with the Android NDK:
//   aarch64-linux-android24-clang -shared -fPIC -O2 -o ge_mod_template.so ge_mod.c -llog
// Rename it to ge_mod_template.dll if you want a .dll file name; the loader
// accepts both .so and .dll for arm64 ELF shared libraries.

#include <android/log.h>
#include <dlfcn.h>

#define TAG "ge_mod_template"

// The dll loader loads this library after the game engine is up, so this
// constructor runs once the game has started.
__attribute__((constructor))
static void ge_mod_on_load(void) {
    void *engine = dlopen("libil2cpp.so", RTLD_NOW | RTLD_NOLOAD);
    __android_log_print(ANDROID_LOG_INFO, TAG, "loaded, libil2cpp=%s", engine ? "yes" : "no");
    if (engine) dlclose(engine);

    // Add your mod code here. Use dlsym on a library handle for exports such
    // as il2cpp_domain_get, or install hooks with your preferred native method.
}
