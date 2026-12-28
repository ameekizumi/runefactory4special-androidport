// RF4S native plugin API v1 — header for a runtime plugin (.so) of the Android port.
// Modeled on ProCraft's plugin system: a manifest (rf4s-plugin.json) declares id/version/api/hooks/permissions,
// the app only loads plugins the player trusted (by SHA-256 digest) and only dispatches the hooks the manifest listed.
// A plugin is a normal arm64 shared library (C or C++), exported symbols below. Build example:
//   clang --target=aarch64-linux-android29 -shared -fPIC -O2 -Iruntime myplugin.c -o plugin.so
#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define RF4S_PLUGIN_API 2

// Permission bits (manifest "permissions": ["mem.read","mem.write","party","log"]).
#define RF4S_PERM_MEM_READ  1u
#define RF4S_PERM_MEM_WRITE 2u
#define RF4S_PERM_PARTY     4u
#define RF4S_PERM_LOG       8u
#define RF4S_PERM_UI        16u   // toast()
#define RF4S_PERM_INPUT     32u   // buttons()
#define RF4S_PERM_CALL      64u   // call(): run a game function (powerful, can crash)

// Host functions handed to the plugin in rf4s_plugin_init. Every call is checked against the manifest permissions:
// without the bit the function returns 0 / does nothing. Addresses are guest addresses (0x140000000 + RVA of RF4S.exe).
typedef struct Rf4sHost {
  uint32_t api;    // == RF4S_PLUGIN_API
  uint32_t perms;  // granted permission bits
  int32_t (*read32)(uint64_t guestAddr);
  int32_t (*write32)(uint64_t guestAddr, int32_t value);
  uint16_t (*read16)(uint64_t guestAddr);
  void (*write16)(uint64_t guestAddr, uint16_t value);
  int32_t (*read8)(uint64_t guestAddr);
  void (*write8)(uint64_t guestAddr, int32_t value);
  uint64_t (*actor)(int32_t index);  // g_playerActor[index]: 0 player, 1..4 companions (pointer or 0)
  void (*log)(const char* text);      // one line into the game log ("rtplugin: <id>: ...")
  uint64_t (*frame)(void);            // frame counter since start
  // ---- api 2 additions: only use when host->api >= 2
  void (*toast)(const char* text);                      // RF4S_PERM_UI: short Android toast on the game screen
  uint32_t (*buttons)(void);                            // RF4S_PERM_INPUT: held pad buttons (SDL_CONTROLLER_BUTTON n bits)
  int64_t (*setting)(const char* key, int64_t def);     // value of a mod.json setting (setting("key"))
  int64_t (*call)(uint64_t rva, int argc, const uint64_t* argv);  // RF4S_PERM_CALL: call the game function at RF4S.exe+rva
} Rf4sHost;

// Event handed to rf4s_plugin_event. hook = "mapchange" (a = old map, b = new map), "recruit" (a = slot 0..3, b = char id),
// "talk" (a = char id of the NPC talked to), "input" (a = newly pressed buttons, b = held buttons).
typedef struct Rf4sEvent {
  const char* hook;
  int64_t a, b;
} Rf4sEvent;

// Registers visible to a code hook (manifest "rvas"): same order as the x86-64 registers.
// r[0]=rax r[1]=rcx r[2]=rdx r[3]=rbx r[4]=rsp r[5]=rbp r[6]=rsi r[7]=rdi r[8..15]=r8..r15
typedef struct Rf4sRegs { uint64_t r[16]; } Rf4sRegs;

// Exported by the plugin:
//   uint32_t rf4s_plugin_api(void);                  REQUIRED, must return RF4S_PLUGIN_API
//   const char* const* rf4s_plugin_hooks(void);      optional: NULL-terminated names of the hooks it handles
//   int rf4s_plugin_init(const Rf4sHost* host);      optional: return 0 for ok
//   void rf4s_plugin_tick(uint64_t frame);           optional: every frame (only if manifest lists "tick")
//   void rf4s_plugin_event(const Rf4sEvent* ev);     optional: "mapchange" / "recruit" when listed
//   void rf4s_plugin_shutdown(void);                 optional
//   void rf4s_plugin_codehook(uint32_t hookId, Rf4sRegs* regs);   optional: manifest "rvas" hook (id = "id" of the entry);
//       called right before the instruction at that RVA, may change regs->r[] (takes effect for that instruction)

#ifdef __cplusplus
}
#endif
