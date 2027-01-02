// Runtime that stands in for Windows underneath the translated game. Shared by the PC test host and the Android app.
#pragma once
#include "../recomp/recomp.h"
#include <atomic>
#include <cstdint>
#include <cstring>
#include <functional>
#include <initializer_list>
#include <string>
#include <type_traits>
#include <unordered_map>
typedef uint8_t u8; typedef uint16_t u16; typedef uint32_t u32; typedef uint64_t u64; typedef int64_t i64;

struct Config {
  std::string gameDir, saveDir;   // host directories
  std::string codeTrace;          // when not empty: diagnostic file for the sampled game code trace (Android)
  std::string rtMods;             // when not empty: runtime-mod rules file (rf4s-runtime.txt of the enabled mods)
  std::string plugins;            // when not empty: list of trusted native plugins (.so) to load (one per line)
  std::string modSettings;        // when not empty: "<key> <value>" lines with the mod settings (builtin setting())
  std::string modSaves;           // when not empty: folder holding one save data file per mod (files/mod_saves)
  // runtime mod script code hooks (registered before translate by rtmods_preload)
  std::string textPatch;          // when not empty: per-ID text patch file (rf4s-text.txt of the enabled mods)
  bool suppressDevMenu = false;   // hide the game's developer test menus ('*' choice lists) in the loaded script
  bool nintendoLayout = false;    // swap A/B and X/Y
  bool trace = false;
};
extern Config cfg;

void rlog(const char* fmt, ...);
[[noreturn]] void fatal(const char* fmt, ...);

// guest-visible memory
void* galloc(size_t n, size_t align = 16);
void gfree(void* p);
size_t gheapUsed();  // bytes of the guest heap handed out so far (for the performance log)
bool greadable(u64 p);  // in the memory of the game, so reading it cannot fail
size_t gsize(void* p);
const char* gstr(const char* s);  // interned copy in guest memory

// host specific layer
void* host_reserve(u64 wantAddr, size_t n);       // fixed-address, zeroed, readable and writable
void host_run(Ctx* c, u64 entry, const void* code, int depth);  // call the translator's enter stub
void host_code(u8* code, size_t n);                 // the translated code is in place
extern u64 g_hostcallAddr, g_trapAddr;
extern "C" void rt_hostcall(Ctx* c, u32 index);
extern "C" void rt_trap(Ctx* c, u64 guestAddr);

// guest threads and calls
struct Thread { Ctx* ctx; int depth; u32 id; u8* stack; u8* teb; int err; };
Thread* self();  // attaches the calling host thread when needed
u64 guest_call(u64 va, std::initializer_list<u64> args = {});
u64 rva(u64 va);
bool rt_start(Recomp& r, std::string& err);  // loads the image and starts the game on this thread
[[noreturn]] void rt_exit(int code);
std::string hostPath(const char* win);

typedef std::function<void(Ctx*)> Shim;
std::unordered_map<std::string, Shim>& shims();
void reg_crt(); void reg_win(); void reg_gfx();

// ---- Win64 calling convention glue: plain typed lambdas become shims
template <class T> T getArg(Ctx* c, int i) {
  T v{};
  if constexpr (std::is_floating_point_v<T>) {
    if (i < 4) memcpy(&v, c->xmm[i], sizeof v); else memcpy(&v, (void*)(c->gpr[4] + 8 + 8 * i), sizeof v);
  } else {
    static const int r[4] = {1, 2, 8, 9};
    u64 x = i < 4 ? c->gpr[r[i]] : *(u64*)(c->gpr[4] + 8 + 8 * i);
    if constexpr (std::is_pointer_v<T>) v = (T)x; else v = (T)x;
  }
  return v;
}
template <class R, class... A, size_t... K> void callShim(Ctx* c, R (*f)(A...), std::index_sequence<K...>) {
  if constexpr (std::is_void_v<R>) f(getArg<A>(c, K)...);
  else {
    R r = f(getArg<A>(c, K)...);
    if constexpr (std::is_floating_point_v<R>) { memset(c->xmm[0], 0, 16); memcpy(c->xmm[0], &r, sizeof r); }
    else if constexpr (std::is_pointer_v<R>) c->gpr[0] = (u64)r;
    else if constexpr (std::is_signed_v<R>) c->gpr[0] = sizeof(R) < 8 ? (u64)(u32)(int32_t)r : (u64)r;
    else c->gpr[0] = (u64)r;
  }
}
template <class R, class... A> void def(const char* n, R (*f)(A...)) {
  shims()[n] = [f](Ctx* c) { callShim(c, f, std::index_sequence_for<A...>{}); };
}
#define DEF(name, ...) def(name, +__VA_ARGS__)
inline void raw(const char* n, Shim s) { shims()[n] = std::move(s); }
// rt_cheat.cpp
void cheat_hooks(Recomp& r);
// rt_core.cpp: code mods, patches to the game's machine code (a text file of patches, applied before translation)
int recomp_patches(Recomp& r, const std::string& path);
// rt_mods.cpp: runtime mods (rules from rf4s-runtime.txt of the enabled mods, nothing runs without one)
void rtmods_load(const char* path);
void rtmods_tick();
void rtmods_event_recruit(int slot, int ch);
void rtmods_event_load();
void rtmods_event_save();
void rtmods_modsaves(const char* dir);
void rtmods_preload(Recomp& r, const char* path);  // before translate: script "hook" lines become code hooks
void rtmods_flags(u32* on);
void rtmods_codehook(Ctx* c, u32 i);
void rtmods_settings(const char* path);
int rtmods_setting(const char* key, int def);  // value of a mod.json setting (for plugins)
// rt_text.cpp: per-ID text patch of loaded TEXT archives
void textpatch_load(const char* path);
void textpatch_tick();
// host functions used by runtime mods / scripts
u32 pad_buttons();                 // held pad buttons (same bitmask as SDL_CONTROLLER_BUTTON n)
void host_toast(const char* text);   // short message on the game screen (Android toast)
// rt_plugin.cpp: native plugins (.so), api v1 (see rt_plugin_api.h)
void rtplugin_load(const char* indexPath);
void rtplugin_preload(Recomp& r, const char* indexPath);  // before translate: manifest "rvas" hooks
void rtplugin_codehook(Ctx* c, u32 i);
void rtplugin_flags(u32* on);   // turns the registered code hooks on in the hookOn table
// rt_devmenu.cpp: optional hiding of the game's developer test menus ('*' lists) in the script image
void devmenu_tick();
void rtplugin_tick();
void rtplugin_event_recruit(int slot, int ch);
// rt_trace.cpp: diagnostic sampling of the game machine code that runs (own file, lines start with '##')
void trace_set_code(const u8* lo, size_t len);  // the translated code range the sampler keeps (host address)
void trace_init(const Recomp& r);
bool trace_begin(const char* path);
void trace_end();
u32* cheat_flags();
void cheat_hook(Ctx* c, u32 id);
void cheat_tick();
bool cheat_show();
void cheat_set(int id, int v);
void cheat_start(const char* list);
// rt_es.cpp: offscreen render target for the render resolution setting (also called from Java through JNI)
extern "C" {
void esSetRenderScale(int percent);
void esResetRenderTarget();
void esPresentScaled(int drawableW, int drawableH);
int esEffectiveScale();          // render scale in percent (the player's setting)
bool esOnDefaultFramebuffer();   // the game draws to the screen (its own framebuffers must keep drawing on frameskip ticks)
void esTrimTextureCache();       // drops the decoded texture cache while the app is in the background
}
// Shown frame rate (host_android.cpp): the player's setting Auto/15/30/45/60 fps, frameskip keeps the game speed normal
extern std::atomic<int> g_fpsCap;      // the frame rate the frameskip shows right now (15/30/45/60)
extern std::atomic<bool> g_skipRender; // this game tick draws nothing and does not present (frameskip keeps the game speed normal)
int cheat_get(int id);
i64 cheat_clock(i64 t);
