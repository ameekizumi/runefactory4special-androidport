#include "rt.h"
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <vector>
#ifdef __ANDROID__
#include <android/log.h>
#endif
Config cfg;
static std::recursive_mutex g_logm;
void rlog(const char* f, ...) {
  std::lock_guard<std::recursive_mutex> l(g_logm);
  va_list a;
#ifdef __ANDROID__
  va_start(a, f); __android_log_vprint(ANDROID_LOG_INFO, "rf4s", f, a); va_end(a);
#endif
  va_start(a, f); vfprintf(stderr, f, a); va_end(a); fputc('\n', stderr); fflush(stderr);
}
static Recomp* R;
static const u8* g_code;
static u32* g_table;
static std::vector<const Shim*> g_shim;

// ---- guest heap: size classes, four steps per doubling
static const u64 ARENA = 0x200000000ull;
static const size_t ARENA_SIZE = 3ull << 30;
static u8* g_cur; static u8* g_end;
static std::mutex g_heap;
static std::vector<void*> g_free[200];
struct Hdr { u64 size; u32 cls; u32 magic; };
static int clsOf(size_t n, size_t& sz) {
  if (n <= 64) { int c = (int)((n + 15) / 16); sz = c * 16; return c; }
  int b = 6; while ((size_t(2) << b) < n) b++;   // 2^b < n <= 2^(b+1)
  size_t step = size_t(1) << (b - 2), k = (n - (size_t(1) << b) + step - 1) / step;
  sz = (size_t(1) << b) + k * step;
  return 4 + (b - 6) * 4 + (int)k;
}
static size_t classSize(int c) {
  if (c <= 0) return 0;
  if (c <= 4) return (size_t)c * 16;
  int idx = c - 4, b = 6 + (idx - 1) / 4, k = (idx - 1) % 4 + 1;
  return (size_t(1) << b) + (size_t)k * (size_t(1) << (b - 2));
}
void* galloc(size_t n, size_t align) {
  if (align > 16) {  // over-allocate; the header in front of the aligned block points back
    u8* p = (u8*)galloc(n + align + 32);
    u8* q = (u8*)(((u64)p + 32 + align - 1) & ~(u64)(align - 1));
    Hdr* h = (Hdr*)(q - 16);
    h->size = (u64)p; h->cls = (u32)n; h->magic = 0xA11A11A1;
    return q;
  }
  size_t sz;
  int c = clsOf(n ? n : 1, sz);
  std::lock_guard<std::mutex> l(g_heap);
  if (!g_cur) { g_cur = (u8*)host_reserve(ARENA, ARENA_SIZE); g_end = g_cur + ARENA_SIZE; }
  // Reuse a free block of this class, or split a larger free block into this class plus a remaining free block.
  // (Reusing a big block whole for a tiny allocation trapped hundreds of KB in a small block and let the arena grow
  // to 1.5 GB; splitting keeps the memory usable.)
  size_t need = classSize(c);
  for (int c2 = c; c2 < 200; c2++) {
    if (g_free[c2].empty()) continue;
    void* p = g_free[c2].back();
    size_t cap = classSize(c2);
    if (c2 != c) {
      if (cap < need + 16) continue;
      size_t rem = cap - need - 16;
      int rc = -1; size_t rcap = 0;
      for (int q = c2; q >= 1; q--) { size_t qs = classSize(q); if (qs <= rem) { rc = q; rcap = qs; break; } }
      if (rc < 1) {
        if (cap - need <= 32) { g_free[c2].pop_back(); }
        else continue;
      } else {
        g_free[c2].pop_back();
        Hdr* rh = (Hdr*)((u8*)p + need);
        rh->size = (u64)rcap; rh->cls = (u32)rc; rh->magic = 0x6EA9;
        g_free[rc].push_back((void*)(rh + 1));
      }
    } else g_free[c2].pop_back();
    Hdr* h = ((Hdr*)p) - 1; h->size = n; h->cls = (u32)c; h->magic = 0x6EA9;
    return p;
  }
  if (g_cur + sz + 16 > g_end) fatal("guest heap exhausted (%zu bytes requested)", n);
  Hdr* h = (Hdr*)g_cur;
  h->size = n; h->cls = c; h->magic = 0x6EA9;
  g_cur += sz + 16;
  return h + 1;
}
size_t gsize(void* p) { Hdr* h = (Hdr*)p - 1; return h->magic == 0xA11A11A1 ? h->cls : (size_t)h->size; }
size_t gheapUsed() { return g_cur ? (size_t)((u64)g_cur - ARENA) : 0; }
void gfree(void* p) {
  if (!p) return;
  Hdr* h = (Hdr*)p - 1;
  if (h->magic == 0xA11A11A1) { h->magic = 0; gfree((void*)h->size); return; }
  if (h->magic != 0x6EA9) { rlog("free of unknown block %p", p); return; }
#ifndef __ANDROID__
  static const bool fill = getenv("RT_FILL");  // test: whatever still uses this block fails at once
  if (fill) { size_t n = h->cls <= 4 ? h->cls * 16 : (((size_t)64 << ((h->cls - 4) / 4)) / 4) * (4 + (h->cls - 4) % 4); memset(p, 0xDD, n); }
#endif
  std::lock_guard<std::mutex> l(g_heap);
  g_free[h->cls].push_back(p);
}
bool greadable(u64 p) { return (p >= ARENA && p < ARENA + ARENA_SIZE - 65536) || (R && p >= Recomp::BASE && p < Recomp::BASE + R->image.size() - 65536); }
const char* gstr(const char* s) {
  static std::mutex m; static std::unordered_map<std::string, char*> t;
  if (!s) return nullptr;
  std::lock_guard<std::mutex> l(m);
  auto& p = t[s];
  if (!p) { p = (char*)galloc(strlen(s) + 1); strcpy(p, s); }
  return p;
}

// ---- threads
static thread_local Thread* t_self;
static std::atomic<u32> g_tid{1000};
static u32 tlsCallbacks(u32 reason) {
  for (auto& m : R->mods) {
    if (!m.tls) continue;
    u64* d = (u64*)(Recomp::BASE + m.tls);
    if (d[3]) for (u64* cb = (u64*)d[3]; *cb; cb++) guest_call(*cb, {Recomp::BASE + m.rva, reason, 0});
  }
  return 0;
}
Thread* self() {
  if (t_self) return t_self;
  Thread* t = new Thread{};
  t_self = t;
  t->id = g_tid++;
  t->ctx = (Ctx*)galloc(4096, 4096);
  memset(t->ctx, 0, 4096);
  const size_t SS = 2 << 20;
  t->stack = (u8*)galloc(SS, 4096);
  t->teb = (u8*)galloc(0x2000, 4096);
  memset(t->teb, 0, 0x2000);
  *(u64*)(t->teb + 0x08) = (u64)t->stack + SS;
  *(u64*)(t->teb + 0x10) = (u64)t->stack;
  *(u64*)(t->teb + 0x30) = (u64)t->teb;
  *(u64*)(t->teb + 0x48) = t->id;
  u64* slots = (u64*)galloc(64 * 8);
  memset(slots, 0, 64 * 8);
  *(u64*)(t->teb + 0x58) = (u64)slots;
  int ix = 0;
  for (auto& m : R->mods) {
    if (!m.tls) continue;
    u64* d = (u64*)(Recomp::BASE + m.tls);
    size_t n = d[1] - d[0], z = (u32)d[4];
    u8* b = (u8*)galloc(n + z + 16);
    memcpy(b, (void*)d[0], n); memset(b + n, 0, z);
    slots[ix] = (u64)b;
    *(u32*)d[2] = ix++;
  }
  Ctx* c = t->ctx;
  c->teb = (u64)t->teb;
  c->imageBase = Recomp::BASE; c->codeBase = (u64)g_code; c->table = (u64)g_table;
  c->hostcall = g_hostcallAddr; c->trap = g_trapAddr; c->hookOn = (u64)cheat_flags(); c->skip = 0;
  c->gpr[4] = (u64)t->stack + SS - 0x100;
  static std::atomic<bool> first{true};
  tlsCallbacks(first.exchange(false) ? 1 : 2);
  return t;
}
u64 rva(u64 va) { return va - Recomp::BASE; }
u64 guest_call(u64 va, std::initializer_list<u64> args) {
  Thread* t = self();
  Ctx* c = t->ctx;
  u64 off = rva(va);
  if (off >= Recomp::SPAN || !g_table[off]) fatal("call to address that is not translated code: %llx", (unsigned long long)va);
  u64 save[16]; u8 sx[16][16];
  memcpy(save, c->gpr, sizeof save); memcpy(sx, c->xmm, sizeof sx);
  static const int r[4] = {1, 2, 8, 9};
  u64 sp = ((c->gpr[4] - 0x80) & ~15ull) - 0x20 - 8 * ((args.size() + 1) & ~1ull);
  int i = 0;
  for (u64 a : args) { if (i < 4) c->gpr[r[i]] = a; else *(u64*)(sp + 8 * i) = a; i++; }
  sp -= 8;
  *(u64*)sp = 0;
  c->gpr[4] = sp;
  t->depth++;
  host_run(c, va, g_code + g_table[off], t->depth);
  t->depth--;
  u64 ret = c->gpr[0];
  memcpy(c->gpr, save, sizeof save); memcpy(c->xmm, sx, sizeof sx);
  return ret;
}

// ---- calls out of translated code
static void dumpState(Ctx* c) {
  static const char* n[16] = {"rax", "rcx", "rdx", "rbx", "rsp", "rbp", "rsi", "rdi", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15"};
  char b[1024]; int k = 0;
  for (int i = 0; i < 16; i++) k += snprintf(b + k, sizeof b - k, "%s=%llx ", n[i], (unsigned long long)c->gpr[i]);
  rlog("%s", b);
  u64 top = (u64)self()->stack + (2 << 20);
  k = snprintf(b, sizeof b, "possible callers:");
  int cnt = 0;
  for (u64 p = c->gpr[4] & ~7ull; p >= (u64)self()->stack && p < top && cnt < 24; p += 8) {
    u64 v = *(u64*)p - Recomp::BASE;
    if (v < Recomp::THUNKS && v > 5 && g_table[v] && (((u8*)Recomp::BASE)[v - 5] == 0xE8 || ((u8*)Recomp::BASE)[v - 6] == 0xFF || ((u8*)Recomp::BASE)[v - 2] == 0xFF || ((u8*)Recomp::BASE)[v - 3] == 0xFF)) { k += snprintf(b + k, sizeof b - k, " %llx", (unsigned long long)v); cnt++; }
  }
  rlog("%s", b);
}
void fatal(const char* f, ...) {
  va_list a; va_start(a, f); char b[2048]; vsnprintf(b, sizeof b, f, a); va_end(a);
  rlog("FATAL: %s", b);
  if (t_self && t_self->ctx) dumpState(t_self->ctx);
  fflush(stderr);
  std::_Exit(3);
}
std::unordered_map<std::string, Shim>& shims() { static std::unordered_map<std::string, Shim> s; return s; }
static std::vector<std::atomic<u32>>* g_count;
u32 g_lastImport;
// Which system function each thread is in (top bit: still inside it) and who called it; printed when the picture stops
struct Where { std::atomic<u32> imp{0}, from{0}, n{0}; };
static Where g_where[256];
void rt_where() {
  for (int i = 0; i < 256; i++) if (u32 n = g_where[i].n) { u32 m = g_where[i].imp; rlog("thread %d: %s %s from %x, %u calls", i, m >> 31 ? "inside" : "after", R->imports[m & 0x7fffffff].name.c_str(), g_where[i].from.load(), n); }
}
extern "C" void rt_hostcall(Ctx* c, u32 i) {
  if (i >= 0x10000) return cheat_hook(c, i - 0x10000);
  g_lastImport = i;
  if (i >= g_shim.size()) fatal("bad import index %u", i);
  const Import& m = R->imports[i];
  if (cfg.trace && (*g_count)[i]++ < 3) rlog("[%u] %s (from %llx)", self()->id, m.name.c_str(), (unsigned long long)(*(u64*)c->gpr[4] - Recomp::BASE));
  if (!g_shim[i]) fatal("missing function %s!%s", m.dll.c_str(), m.name.c_str());
  Where& w = g_where[self()->id & 255]; w.n++; w.from = (u32)(*(u64*)c->gpr[4] - Recomp::BASE); w.imp = i | 1u << 31;
  (*g_shim[i])(c);
  w.imp = i;
}
extern "C" void rt_trap(Ctx* c, u64 va) {
  u64 o = rva(va);
  if (o < Recomp::THUNKS) { u8* p = (u8*)va; fatal("translated code stopped at %llx (bytes %02x %02x %02x %02x)", (unsigned long long)o, p[0], p[1], p[2], p[3]); }
  fatal("jump to bad address %llx", (unsigned long long)va);
}

bool rt_start(Recomp& r, std::string& err) {
  R = &r;
  u8* img = (u8*)host_reserve(Recomp::BASE, Recomp::SPAN);
  if ((u64)img != Recomp::BASE) { err = "cannot place the game image"; return false; }
  memcpy(img, r.image.data(), r.image.size());
  // the game shows a big "Connected: ..." / "Disconnected: ..." banner for controllers; the app shows its own small one
  for (const char* gs : {"Connected: %s", "Disconnected: %s", "Connected controller %s", "Disconnected controller %s"}) {
    size_t gl = strlen(gs);
    for (size_t i = 0; i + gl < r.image.size(); i++)
      if (!memcmp(img + i, gs, gl) && img[i + gl] == 0) { img[i] = 0; rlog("muted game text: %s", gs); }
  }
  g_table = (u32*)galloc((size_t)Recomp::SPAN * 4, 4096);
  for (auto& m : r.map) g_table[m.first] = m.second;
  size_t codeLen = (r.code.size() * 4 + 65535) & ~size_t(65535);  // whole pages: the Android host makes them read and execute only
  u8* code = (u8*)galloc(codeLen, 65536);
  memcpy(code, r.code.data(), r.code.size() * 4);
  host_code(code, codeLen);
  g_code = code;
  trace_set_code(code, codeLen);  // the sampler needs the address range of the translated code
  extern void reg_video(), video_hook(Recomp&);
  reg_crt(); reg_win(); reg_gfx(); reg_video(); video_hook(r);
  g_count = new std::vector<std::atomic<u32>>(r.imports.size());
  int missing = 0;
  for (auto& m : r.imports) {
    auto it = shims().find(m.name);
    if (it == shims().end()) { rlog("no implementation yet: %s!%s", m.dll.c_str(), m.name.c_str()); missing++; }
    g_shim.push_back(it == shims().end() ? nullptr : &it->second);
  }
  rlog("imports %zu, not implemented %d", r.imports.size(), missing);
  self();
  if (!cfg.codeTrace.empty()) { trace_init(r); trace_begin(cfg.codeTrace.c_str()); }  // diagnostic code trace (Android)
  if (!cfg.modSettings.empty()) rtmods_settings(cfg.modSettings.c_str());  // mod settings for the setting() builtin
  if (!cfg.textPatch.empty()) textpatch_load(cfg.textPatch.c_str());  // per-ID text patch (applied when the archive is in memory)
  if (!cfg.modSaves.empty()) rtmods_modsaves(cfg.modSaves.c_str());  // per-mod save data folder (only enabled mods are read)
  if (!cfg.rtMods.empty()) rtmods_load(cfg.rtMods.c_str());  // runtime mods: nothing is active without a mod file
  if (!cfg.plugins.empty()) rtplugin_load(cfg.plugins.c_str());  // trusted native plugins (the app checks digest/trust)
  for (size_t k = r.mods.size(); k-- > 1;) {
    u64 ok = guest_call(Recomp::BASE + r.mods[k].entry, {Recomp::BASE + r.mods[k].rva, 1, 0});
    if (!(u32)ok) { err = "library start failed: " + r.mods[k].path; return false; }
    rlog("started %s", r.mods[k].path.c_str());
  }
  u64 code0 = guest_call(Recomp::BASE + r.mods[0].entry);
  if (!cfg.codeTrace.empty()) trace_end();
  rlog("game returned %llu", (unsigned long long)code0);
  return true;
}

// ---- code mods: patches to the game's own machine code (the executable Recomp loaded), applied before translation.
// Patch file, one patch per line: <rva in hex> <expected bytes in hex, or - to skip the check> <new bytes in hex>.
// A line starting with '#' names a mod and starts a new block: the whole block is applied only when every expected
// byte matches this game version, so a mod written for another version is skipped instead of half-applied.
int recomp_patches(Recomp& r, const std::string& path) {
  FILE* f = fopen(path.c_str(), "r");
  if (!f) { rlog("code mods: cannot open %s", path.c_str()); return 0; }
  struct P { u32 rva; std::vector<u8> exp, neu; };
  std::vector<P> block;
  std::string name = "mod";
  int applied = 0, skipped = 0, bad = 0;
  auto hex = [](const char* s, std::vector<u8>& o) {
    o.clear();
    size_t n = strlen(s);
    if (n == 0 || (n & 1)) return false;
    for (size_t i = 0; i < n; i += 2) {
      int v = 0;
      for (int k = 0; k < 2; k++) {
        char ch = s[i + k];
        int d = ch >= '0' && ch <= '9' ? ch - '0' : ch >= 'a' && ch <= 'f' ? ch - 'a' + 10 : ch >= 'A' && ch <= 'F' ? ch - 'A' + 10 : -1;
        if (d < 0) return false;
        v = v * 16 + d;
      }
      o.push_back((u8)v);
    }
    return true;
  };
  auto flush = [&]() {
    if (block.empty()) return;
    bool ok = true;
    for (auto& p : block)
      if (p.rva > r.image.size() || p.neu.size() > r.image.size() - p.rva || p.exp.size() != p.neu.size() ||
          (!p.exp.empty() && memcmp(&r.image[p.rva], p.exp.data(), p.exp.size()) != 0)) { ok = false; break; }
    if (ok) { for (auto& p : block) memcpy(&r.image[p.rva], p.neu.data(), p.neu.size()); applied += (int)block.size(); rlog("code mods: %s: %zu patch(es)", name.c_str(), block.size()); }
    else { skipped++; rlog("code mods: %s needs another game version (expected bytes differ), skipped", name.c_str()); }
    block.clear();
  };
  char line[4096];
  while (fgets(line, sizeof line, f)) {
    char* p = line;
    while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p);
    while (e > p && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ' || e[-1] == '\t')) *--e = 0;
    if (!*p) continue;
    if (*p == '#') { flush(); name = p + 1; size_t a = name.find_first_not_of(" \t"); name = a == std::string::npos ? "mod" : name.substr(a); continue; }
    char rv[64] = "", ex[2048] = "", nw[2048] = "";
    if (sscanf(p, "%63s %2047s %2047s", rv, ex, nw) != 3) { bad++; continue; }
    P q; q.rva = (u32)strtoul(rv, nullptr, 16);
    if (!hex(nw, q.neu) || (strcmp(ex, "-") != 0 && !hex(ex, q.exp))) { bad++; continue; }
    block.push_back(q);
  }
  flush();
  fclose(f);
  rlog("code mods: %d patch(es) applied, %d block(s) skipped, %d bad line(s)", applied, skipped, bad);
  return applied;
}
