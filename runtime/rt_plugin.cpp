// Native runtime plugins (.so), model after ProCraft's plugin system: manifest + digest trust in the app layer,
// here the loader that opens the trusted .so files, checks the API version, gates every host call by the manifest's
// permission bits, dispatches only the hooks the manifest listed, and switches a plugin off for good when one tick
// takes too long (a native plugin cannot be sandboxed like wasm: trusted plugins only).
#include "rt.h"
#include "rt_plugin_api.h"
#if defined(__ANDROID__)
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <dlfcn.h>
#include <string>
#include <vector>

namespace {
struct Plugin {
  std::string id, path;
  uint32_t manifestApi = 0, perms = 0, api = 0;
  bool wantTick = false, wantMap = false, wantRecruit = false, wantTalk = false, wantInput = false;
  void* so = nullptr;
  uint32_t (*apiFn)() = nullptr;
  const char* const* (*hooksFn)() = nullptr;
  int (*initFn)(const Rf4sHost*) = nullptr;
  void (*tickFn)(uint64_t) = nullptr;
  void (*eventFn)(const Rf4sEvent*) = nullptr;
  void (*codeFn)(uint32_t, Rf4sRegs*) = nullptr;
  bool hasTick = false, hasMap = false, hasRecruit = false, hasTalk = false, hasInput = false, disabled = false;
  Rf4sHost host{};
};
std::vector<Plugin> g_plug;
struct CodeHook { int pluginIndex = -1; uint32_t hookId = 0, rva = 0; bool active = false; };
std::vector<CodeHook> g_ch;   // hooks registered by rtplugin_preload (manifest "rvas"), id 100 + index
Plugin* g_cur = nullptr;
unsigned long long g_frame = 0;
bool g_haveMap = false;
uint32_t g_lastMap = 0;

u32 rd32(u64 a) { return greadable(a) ? *(u32*)a : 0; }
bool permitted(uint32_t m) { return g_cur && (g_cur->perms & m); }
int32_t h_read32(uint64_t a) { return (permitted(RF4S_PERM_MEM_READ) && greadable(a)) ? *(int32_t*)a : 0; }
int32_t h_write32(uint64_t a, int32_t v) { if (permitted(RF4S_PERM_MEM_WRITE) && greadable(a)) { *(int32_t*)a = v; return 1; } return 0; }
uint16_t h_read16(uint64_t a) { return (permitted(RF4S_PERM_MEM_READ) && greadable(a)) ? *(uint16_t*)a : 0; }
void h_write16(uint64_t a, uint16_t v) { if (permitted(RF4S_PERM_MEM_WRITE) && greadable(a)) *(uint16_t*)a = v; }
int32_t h_read8(uint64_t a) { return (permitted(RF4S_PERM_MEM_READ) && greadable(a)) ? *(uint8_t*)a : 0; }
void h_write8(uint64_t a, int32_t v) { if (permitted(RF4S_PERM_MEM_WRITE) && greadable(a)) *(uint8_t*)a = (uint8_t)v; }
uint64_t h_actor(int32_t i) {
  if (!permitted(RF4S_PERM_PARTY) || i < 0 || i > 4) return 0;
  uint64_t p = *(uint64_t*)(Recomp::BASE + 0xe15078 + 8 * (uint64_t)i);
  return (p && !(p & 3) && greadable(p)) ? p : 0;
}
void h_log(const char* s) { if (permitted(RF4S_PERM_LOG) && s) rlog("rtplugin: %s: %s", g_cur ? g_cur->id.c_str() : "?", s); }
uint64_t h_frame() { return g_frame; }
void h_toast(const char* s) { if (permitted(RF4S_PERM_UI) && s) host_toast(s); }
uint32_t h_buttons() { return permitted(RF4S_PERM_INPUT) ? pad_buttons() : 0; }
int64_t h_setting(const char* key, int64_t def) { return rtmods_setting(key ? key : "", (int)def); }
int64_t h_call(uint64_t rva, int argc, const uint64_t* a) {
  if (!permitted(RF4S_PERM_CALL)) return 0;
  auto A = [&](int i) -> u64 { return (a && i < argc) ? a[i] : 0; };
  u64 va = Recomp::BASE + rva;
  switch (argc < 0 ? 0 : argc > 6 ? 6 : argc) {
    case 0: return (int64_t)guest_call(va);
    case 1: return (int64_t)guest_call(va, {A(0)});
    case 2: return (int64_t)guest_call(va, {A(0), A(1)});
    case 3: return (int64_t)guest_call(va, {A(0), A(1), A(2)});
    case 4: return (int64_t)guest_call(va, {A(0), A(1), A(2), A(3)});
    case 5: return (int64_t)guest_call(va, {A(0), A(1), A(2), A(3), A(4)});
    default: return (int64_t)guest_call(va, {A(0), A(1), A(2), A(3), A(4), A(5)});
  }
}
double nowMs() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000.0 + t.tv_nsec / 1e6; }
u64 actorDirect(int i) { u64 p = *(u64*)(Recomp::BASE + 0xe15078 + 8 * (u64)i); return (p && !(p & 3) && greadable(p)) ? p : 0; }

std::vector<std::string> splitCsv(const std::string& s) {
  std::vector<std::string> o; size_t i = 0;
  while (i <= s.size()) { size_t j = s.find(',', i); if (j == std::string::npos) j = s.size();
    std::string t = s.substr(i, j - i); if (!t.empty() && t != "-") o.push_back(t); i = j + 1; }
  return o;
}
template <class T> T sym(void* so, const char* n) { return (T)dlsym(so, n); }
}  // namespace

void rtplugin_load(const char* indexPath) {
  g_plug.clear();
  if (!indexPath || !*indexPath) return;
  FILE* f = fopen(indexPath, "r");
  if (!f) { rlog("rtplugin: cannot read plugin list %s", indexPath); return; }
  char line[2048];
  while (fgets(line, sizeof line, f)) {
    char* p = line; while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p); while (e > p && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ')) *--e = 0;
    if (!*p || *p == '#') continue;
    if (*p == 'H') continue;   // hook line, already read by rtplugin_preload
    char tag[4] = "";
    char id[128] = "", api[16] = "", hk[256] = "", pm[256] = "", path[1024] = "";
    if (sscanf(p, "%3s %127s %15s %255s %255s %1023s", tag, id, api, hk, pm, path) != 6 || strcmp(tag, "P") != 0) { rlog("rtplugin: bad line: %s", p); continue; }
    Plugin q; q.id = id; q.path = path; q.manifestApi = (uint32_t)atoi(api);
    if (q.manifestApi > RF4S_PLUGIN_API) { rlog("rtplugin: %s needs plugin api %u, this app has %d — skipped", id, q.manifestApi, RF4S_PLUGIN_API); continue; }
    for (auto& h : splitCsv(hk)) { if (h == "tick") q.wantTick = true; else if (h == "mapchange") q.wantMap = true; else if (h == "recruit") q.wantRecruit = true;
      else if (h == "talk") q.wantTalk = true; else if (h == "input") q.wantInput = true; }
    for (auto& x : splitCsv(pm)) {
      if (x == "mem.read") q.perms |= RF4S_PERM_MEM_READ; else if (x == "mem.write") q.perms |= RF4S_PERM_MEM_WRITE;
      else if (x == "party") q.perms |= RF4S_PERM_PARTY; else if (x == "log") q.perms |= RF4S_PERM_LOG;
      else if (x == "ui") q.perms |= RF4S_PERM_UI; else if (x == "input") q.perms |= RF4S_PERM_INPUT; else if (x == "call") q.perms |= RF4S_PERM_CALL;
    }
    q.so = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!q.so) { rlog("rtplugin: %s: dlopen failed: %s", id, dlerror()); continue; }
    q.apiFn = sym<uint32_t(*)()>(q.so, "rf4s_plugin_api");
    if (!q.apiFn || (q.apiFn() != 1 && q.apiFn() != 2)) { rlog("rtplugin: %s: not a plugin for api 1/2 — skipped", id); dlclose(q.so); continue; }
    q.api = q.apiFn();
    q.hooksFn = sym<const char* const*(*)()>(q.so, "rf4s_plugin_hooks");
    if (q.hooksFn) { for (const char* const* h = q.hooksFn(); h && *h; h++) {
        if (!strcmp(*h, "tick")) q.hasTick = true; else if (!strcmp(*h, "mapchange")) q.hasMap = true; else if (!strcmp(*h, "recruit")) q.hasRecruit = true;
        else if (!strcmp(*h, "talk")) q.hasTalk = true; else if (!strcmp(*h, "input")) q.hasInput = true; } }
    q.hasTick = q.hasTick && q.wantTick; q.hasMap = q.hasMap && q.wantMap; q.hasRecruit = q.hasRecruit && q.wantRecruit;
    q.hasTalk = q.hasTalk && q.wantTalk; q.hasInput = q.hasInput && q.wantInput;
    q.tickFn = q.hasTick ? sym<void(*)(uint64_t)>(q.so, "rf4s_plugin_tick") : nullptr;
    q.eventFn = (q.hasMap || q.hasRecruit || q.hasTalk || q.hasInput) ? sym<void(*)(const Rf4sEvent*)>(q.so, "rf4s_plugin_event") : nullptr;
    q.initFn = sym<int(*)(const Rf4sHost*)>(q.so, "rf4s_plugin_init");
    q.host = {RF4S_PLUGIN_API, q.perms, h_read32, h_write32, h_read16, h_write16, h_read8, h_write8, h_actor, h_log, h_frame,
              h_toast, h_buttons, h_setting, h_call};
    q.host.api = q.api;   // the api the plugin was built for
    int myIndex = (int)g_plug.size();
    q.codeFn = sym<void(*)(uint32_t, Rf4sRegs*)>(q.so, "rf4s_plugin_codehook");
    for (auto& hc : g_ch) if (hc.pluginIndex == myIndex && q.codeFn) hc.active = true;
    g_plug.push_back(q);
    Plugin& b = g_plug.back();
    g_cur = &b;
    int rc = b.initFn ? b.initFn(&b.host) : 0;
    g_cur = nullptr;
    if (rc != 0) { rlog("rtplugin: %s: init returned %d — disabled", id, rc); b.disabled = true; continue; }
    rlog("rtplugin: %s loaded (api %u, hooks%s%s%s%s%s, perms 0x%x)", id, b.manifestApi,
         b.hasTick ? " tick" : "", b.hasMap ? " mapchange" : "", b.hasRecruit ? " recruit" : "", b.hasTalk ? " talk" : "", b.hasInput ? " input" : "", b.perms);
  }
  fclose(f);
  g_haveMap = false;
  rlog("rtplugin: %zu native plugin(s)", g_plug.size());
}

// Called BEFORE the recompiler translates the game code (host_android SDL_main): reads the hook lines of the plugin
// list and adds them to the recompiler as hooks 100+k, so a plugin's code hook fires before the instruction at that RVA.
void rtplugin_preload(Recomp& r, const char* indexPath) {
  g_ch.clear();
  if (!indexPath || !*indexPath) return;
  FILE* f = fopen(indexPath, "r");
  if (!f) return;
  char line[2048];
  while (fgets(line, sizeof line, f)) {
    char* p = line; while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p); while (e > p && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ')) *--e = 0;
    if (*p != 'H') continue;
    int pi = -1; unsigned hid = 0, rva = 0; char ex[256] = "";
    if (sscanf(p, "H %d %u %x %255s", &pi, &hid, &rva, ex) != 4) { rlog("rtplugin: bad hook line: %s", p); continue; }
    bool ok = true;
    if (strcmp(ex, "-") != 0) {
      size_t n = strlen(ex);
      if (n % 2 || rva + n / 2 > r.image.size()) ok = false;
      else for (size_t i = 0; ok && i < n; i += 2) { unsigned v = 0; sscanf(ex + i, "%2x", &v); if (r.image[rva + i / 2] != (uint8_t)v) ok = false; }
    }
    if (!ok) { rlog("rtplugin: hook for plugin #%d at %x: expected bytes differ in this game — skipped", pi, rva); continue; }
    int idx = (int)g_ch.size();
    g_ch.push_back({pi, hid, rva, false});   // active becomes true when that plugin's .so has the callback
    r.hooks.push_back({rva, 0, (u32)(100 + idx)});
  }
  fclose(f);
  rlog("rtplugin: %zu code hook(s) registered before translation", g_ch.size());
}

void rtplugin_flags(u32* on) {
  for (size_t i = 0; i < g_ch.size() && 100 + i < 128; i++) on[100 + i] = 1;
}

void rtplugin_codehook(Ctx* c, u32 k) {
  if (k >= g_ch.size()) return;
  CodeHook& h = g_ch[k];
  if (!h.active || h.pluginIndex < 0 || h.pluginIndex >= (int)g_plug.size()) return;
  Plugin& p = g_plug[h.pluginIndex];
  if (p.disabled || !p.codeFn) return;
  Rf4sRegs regs;
  for (int i = 0; i < 16; i++) regs.r[i] = c->gpr[i];
  g_cur = &p;
  p.codeFn(h.hookId, &regs);
  g_cur = nullptr;
  for (int i = 0; i < 16; i++) c->gpr[i] = regs.r[i];
}

void rtplugin_tick() {
  if (g_plug.empty()) return;
  g_frame++;
  u64 p = actorDirect(0);  // the host itself, not permission-gated
  if (p) {
    uint32_t map = *(uint16_t*)(p + 0x54);
    if (!g_haveMap || map != g_lastMap) {
      uint32_t old = g_lastMap; g_lastMap = map; g_haveMap = true;
      Rf4sEvent ev{"mapchange", (int64_t)old, (int64_t)map};
      for (auto& b : g_plug) if (!b.disabled && b.hasMap && b.eventFn) { g_cur = &b; b.eventFn(&ev); g_cur = nullptr; }
    }
  }
  // talk: g_currentInteractionNpc pointer change -> event a = char id
  static u64 lastTalk = 0;
  u64 talk = *(u64*)(Recomp::BASE + 0xe3cb30);
  if (talk != lastTalk) {
    lastTalk = talk;
    if (talk && greadable(talk)) {
      Rf4sEvent tev{"talk", (int64_t)rd32(talk + 8), 0};
      for (auto& b : g_plug) if (!b.disabled && b.hasTalk && b.eventFn) { g_cur = &b; b.eventFn(&tev); g_cur = nullptr; }
    }
  }
  // input: newly pressed pad buttons
  static u32 lastBtn = 0;
  u32 btn = pad_buttons(), press = btn & ~lastBtn;
  lastBtn = btn;
  if (press) {
    Rf4sEvent iev{"input", (int64_t)press, (int64_t)btn};
    for (auto& b : g_plug) if (!b.disabled && b.hasInput && b.eventFn) { g_cur = &b; b.eventFn(&iev); g_cur = nullptr; }
  }
  for (auto& b : g_plug) {
    if (b.disabled || !b.hasTick || !b.tickFn) continue;
    double t0 = nowMs();
    g_cur = &b; b.tickFn(g_frame); g_cur = nullptr;
    double ms = nowMs() - t0;
    if (ms > 100.0) {   // a tick that long stalls the game: switch the plugin off for good (like ProCraft's stop)
      b.disabled = true;
      rlog("rtplugin: %s took %.0f ms in tick — disabled for this session", b.id.c_str(), ms);
    }
  }
}

void rtplugin_event_recruit(int slot, int ch) {
  if (g_plug.empty()) return;
  Rf4sEvent ev{"recruit", (int64_t)slot, (int64_t)ch};
  for (auto& b : g_plug) if (!b.disabled && b.hasRecruit && b.eventFn) { g_cur = &b; b.eventFn(&ev); g_cur = nullptr; }
}
#else
void rtplugin_preload(Recomp&, const char*) {}
void rtplugin_flags(u32*) {}
void rtplugin_codehook(Ctx*, u32) {}
void rtplugin_load(const char*) {}
// Called BEFORE the recompiler translates the game code (host_android SDL_main): reads the hook lines of the plugin
// list and adds them to the recompiler as hooks 100+k, so a plugin's code hook fires before the instruction at that RVA.
void rtplugin_preload(Recomp& r, const char* indexPath) {
  g_ch.clear();
  if (!indexPath || !*indexPath) return;
  FILE* f = fopen(indexPath, "r");
  if (!f) return;
  char line[2048];
  while (fgets(line, sizeof line, f)) {
    char* p = line; while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p); while (e > p && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ')) *--e = 0;
    if (*p != 'H') continue;
    int pi = -1; unsigned hid = 0, rva = 0; char ex[256] = "";
    if (sscanf(p, "H %d %u %x %255s", &pi, &hid, &rva, ex) != 4) { rlog("rtplugin: bad hook line: %s", p); continue; }
    bool ok = true;
    if (strcmp(ex, "-") != 0) {
      size_t n = strlen(ex);
      if (n % 2 || rva + n / 2 > r.image.size()) ok = false;
      else for (size_t i = 0; ok && i < n; i += 2) { unsigned v = 0; sscanf(ex + i, "%2x", &v); if (r.image[rva + i / 2] != (uint8_t)v) ok = false; }
    }
    if (!ok) { rlog("rtplugin: hook for plugin #%d at %x: expected bytes differ in this game — skipped", pi, rva); continue; }
    int idx = (int)g_ch.size();
    g_ch.push_back({pi, hid, rva, false});   // active becomes true when that plugin's .so has the callback
    r.hooks.push_back({rva, 0, (u32)(100 + idx)});
  }
  fclose(f);
  rlog("rtplugin: %zu code hook(s) registered before translation", g_ch.size());
}

void rtplugin_flags(u32* on) {
  for (size_t i = 0; i < g_ch.size() && 100 + i < 128; i++) on[100 + i] = 1;
}

void rtplugin_codehook(Ctx* c, u32 k) {
  if (k >= g_ch.size()) return;
  CodeHook& h = g_ch[k];
  if (!h.active || h.pluginIndex < 0 || h.pluginIndex >= (int)g_plug.size()) return;
  Plugin& p = g_plug[h.pluginIndex];
  if (p.disabled || !p.codeFn) return;
  Rf4sRegs regs;
  for (int i = 0; i < 16; i++) regs.r[i] = c->gpr[i];
  g_cur = &p;
  p.codeFn(h.hookId, &regs);
  g_cur = nullptr;
  for (int i = 0; i < 16; i++) c->gpr[i] = regs.r[i];
}

void rtplugin_tick() {}
void rtplugin_event_recruit(int, int) {}
#endif
