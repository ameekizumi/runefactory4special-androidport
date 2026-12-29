// PC test host: executes the translated ARM64 code in Unicorn, with guest memory mapped at the same addresses
// as in this process, so the runtime code is identical to the one used on Android.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include "rt.h"
#define SDL_MAIN_HANDLED
#include <SDL.h>
#include <algorithm>
#include <array>
#include <mutex>
#include <string>
#include <unicorn/unicorn.h>
#include <vector>
#include <atomic>
// The PC test host does not use the phone's frame rate / frameskip helpers; the shims need them to link.
std::atomic<int> g_fpsCap{60};
u32 pad_buttons() { return 0; }
void host_toast(const char* t) { rlog("toast: %s", t ? t : ""); }
std::atomic<bool> g_skipRender{false};
void host_tick_end() {}
u64 g_hostcallAddr, g_trapAddr;
struct Region { u64 a; size_t n; };
static std::vector<Region> g_regs;
static u64 g_magic;
static std::string g_shots = ".";
static int g_maxFrames = 0, g_every = 60;
static Recomp g_rec;
extern int g_frames;

void* host_reserve(u64 a, size_t n) {
  void* p = VirtualAlloc((void*)a, n, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE);
  if (!p) { fprintf(stderr, "cannot reserve %llx (%zu)\n", (unsigned long long)a, n); exit(2); }
  g_regs.push_back({(u64)p, n});
  return p;
}
void rt_exit(int c) { rlog("exit after %d frames", g_frames); fflush(stderr); TerminateProcess(GetCurrentProcess(), c); for (;;) {} }

void host_code(u8*, size_t) {}
struct Cpu { uc_engine* uc; u64 sp; };
static thread_local Cpu* t_cpu;
static bool badMem(uc_engine* uc, uc_mem_type t, u64 a, int n, i64, void*) {
  u64 pc = 0, r[29];
  uc_reg_read(uc, UC_ARM64_REG_PC, &pc);
  for (int i = 0; i < 29; i++) uc_reg_read(uc, UC_ARM64_REG_X0 + i, &r[i]);
  Ctx* c = self()->ctx;
  memcpy(c->gpr, r, 128);
  u32 off = (u32)(pc - c->codeBase), best = 0;
  for (auto& m : g_rec.map) if (m.second <= off && m.first < Recomp::THUNKS && m.first) if (!best || m.second >= best) best = m.second;
  u32 va = 0;
  for (auto& m : g_rec.map) if (m.second == best) va = m.first;
  fatal("bad memory access type %d at %llx size %d, guest code %x", (int)t, (unsigned long long)a, n, va);
  return false;
}
static u64 g_wa, g_wn;
static void onWatch(uc_engine* uc, uc_mem_type, u64 a, int n, i64 v, void*) {
  if (g_wa && (a + n <= g_wa || a >= g_wa + g_wn)) return;
  static int cnt; if (cnt++ > 400) return;
  u64 pc; uc_reg_read(uc, UC_ARM64_REG_PC, &pc);
  u64 rsp; uc_reg_read(uc, UC_ARM64_REG_X4, &rsp);
  u32 off = (u32)(pc - self()->ctx->codeBase), best = 0, va = 0;
  for (auto& m : g_rec.map) if (m.second <= off && m.second >= best && m.first < Recomp::THUNKS) best = m.second, va = m.first;
  std::string st; int k = 0;
  for (u64 p = rsp; k < 8 && p < rsp + 4096; p += 8) { u64 q = *(u64*)p - Recomp::BASE; if (q > 0x1000 && q < 0x440000 && ((u8*)Recomp::BASE)[q - 5] == 0xE8) { char b[32]; snprintf(b, 32, " %llx", (unsigned long long)q); st += b; k++; } }
  if (va == 0x2c3930) { u64 x; uc_reg_read(uc, UC_ARM64_REG_X1, &x); float* f = (float*)x; float q[3]; for (int i = 0; i < 3; i++) { u8 b[16]; uc_reg_read(uc, UC_ARM64_REG_Q0 + i, b); q[i] = *(float*)b; } rlog("  inverse of %llx: %g %g %g / %g %g %g / %g %g %g / %g %g %g  xmm0-2 %g %g %g", (unsigned long long)x, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], q[0], q[1], q[2]); }
  rlog("write frame %d %llx size %d value %llx (%g) near guest %x stack%s", g_frames, (unsigned long long)a, n, (unsigned long long)v, (double)*(float*)&v, va, st.c_str());
}
// Unicorn grows its code buffer on demand through an exception handler that misses some faults on Windows,
// so commit the whole reservation up front.
static void commitReserved(size_t want) {
  MEMORY_BASIC_INFORMATION i;
  for (u8* p = nullptr; VirtualQuery(p, &i, sizeof i) == sizeof i; p = (u8*)i.BaseAddress + i.RegionSize)
    if (i.State == MEM_RESERVE && i.RegionSize >= want / 2 && i.RegionSize <= want && i.AllocationProtect == PAGE_EXECUTE_READWRITE) {
      bool ok = VirtualAlloc(i.BaseAddress, i.RegionSize, MEM_COMMIT, PAGE_EXECUTE_READWRITE) != nullptr;
      rlog("code buffer %p +%zx committed: %d", i.BaseAddress, i.RegionSize, ok);
    }
}
static Cpu* cpu() {
  if (t_cpu) return t_cpu;
  Cpu* c = new Cpu{};
  if (uc_open(UC_ARCH_ARM64, UC_MODE_ARM, &c->uc)) fatal("uc_open");
  uc_err te = uc_ctl_set_tcg_buffer_size(c->uc, 256u << 20);
  if (te) rlog("tcg buffer: %s", uc_strerror(te));
  static std::mutex m;
  std::lock_guard<std::mutex> l(m);
  for (auto& r : g_regs) { uc_err e = uc_mem_map_ptr(c->uc, r.a, r.n, UC_PROT_ALL, (void*)r.a); if (e) fatal("map %llx: %s", (unsigned long long)r.a, uc_strerror(e)); }
  uc_ctl_exits_enable(c->uc);
  u64 ex[3] = {g_magic, g_magic + 16, g_magic + 32};
  uc_ctl_set_exits(c->uc, ex, 3);
  u64 fp = 3 << 20;
  uc_reg_write(c->uc, UC_ARM64_REG_CPACR_EL1, &fp);
  commitReserved(256u << 20);
  uc_hook h;
  uc_hook_add(c->uc, &h, UC_HOOK_MEM_INVALID, (void*)badMem, nullptr, 1, 0);
  // run/watch.txt holds "address length" in hex: log every guest store there
  if (FILE* f = fopen("run/watch.txt", "r")) { static uc_hook wh; if (fscanf(f, "%llx %llx", &g_wa, &g_wn) == 2) uc_hook_add(c->uc, &wh, UC_HOOK_MEM_WRITE, (void*)onWatch, nullptr, 1, 0); fclose(f); }
  c->sp = (u64)galloc(1 << 20, 4096) + (1 << 20) - 64;
  return t_cpu = c;
}
void host_watch(u64 a, u64 n) { static uc_hook wh; rlog("watch %llx", (unsigned long long)a); uc_hook_add(cpu()->uc, &wh, UC_HOOK_MEM_WRITE, (void*)onWatch, nullptr, 1, 0); g_wa = a; g_wn = n; uc_ctl_remove_cache(cpu()->uc, 0, ~0ull); uc_ctl_flush_tb(cpu()->uc); }
static bool onHostStack(u64) { return true; }
void host_run(Ctx* ctx, u64 entry, const void* code, int) {
  Cpu* c = cpu();
  uc_engine* uc = c->uc;
  u64 keepSp = c->sp, sp = keepSp - 256, lr = g_magic + 32, x0 = (u64)ctx, x1 = (u64)code, pc = ctx->codeBase + g_rec.enterOff;
  uc_reg_write(uc, UC_ARM64_REG_SP, &sp);
  uc_reg_write(uc, UC_ARM64_REG_LR, &lr);
  uc_reg_write(uc, UC_ARM64_REG_X0, &x0);
  uc_reg_write(uc, UC_ARM64_REG_X1, &x1);
  (void)entry; (void)onHostStack;
  for (;;) {
    uc_err e = uc_emu_start(uc, pc, 0, 0, 0);
    uc_reg_read(uc, UC_ARM64_REG_PC, &pc);
    if (e) { u64 s; uc_reg_read(uc, UC_ARM64_REG_SP, &s); fatal("emulation error %s at code offset %llx", uc_strerror(e), (unsigned long long)(pc - ctx->codeBase)); }
    if (pc == g_magic + 32) break;
    u64 a1, saved[12], s;
    uc_reg_read(uc, UC_ARM64_REG_X1, &a1);
    uc_reg_read(uc, UC_ARM64_REG_LR, &lr);
    uc_reg_read(uc, UC_ARM64_REG_SP, &s);
    for (int i = 0; i < 10; i++) uc_reg_read(uc, UC_ARM64_REG_X19 + i, &saved[i]);
    uc_reg_read(uc, UC_ARM64_REG_X29, &saved[10]);
    c->sp = s & ~15ull;
    if (pc == g_magic) rt_hostcall(ctx, (u32)a1);
    else if (pc == g_magic + 16) rt_trap(ctx, a1);
    else fatal("emulation stopped at unexpected address %llx", (unsigned long long)pc);
    for (int i = 0; i < 10; i++) uc_reg_write(uc, UC_ARM64_REG_X19 + i, &saved[i]);
    uc_reg_write(uc, UC_ARM64_REG_X29, &saved[10]);
    uc_reg_write(uc, UC_ARM64_REG_X28, &ctx);
    uc_reg_write(uc, UC_ARM64_REG_SP, &s);
    pc = lr;
  }
  c->sp = keepSp;
}
#include <atomic>
#include <thread>
extern std::atomic<u32> g_touchButtons;
void rt_where();
static void watchdog() {  // a minute with hardly any new frames: say what every thread is doing
  int last = 0;
  for (int k = 0;; k++) { Sleep(20000); if (g_frames - last < 20) { rlog("slow: frame %d, %d new in 20 s, t %d", g_frames, g_frames - last, k * 20); if (k % 3 == 2) rt_where(); } last = g_frames; }
}
static bool g_shotNow = false;
void host_frame(SDL_Window* w) {
  static bool wd = (std::thread(watchdog).detach(), true); (void)wd;
  static std::vector<std::array<int, 3>> keys = [] { std::vector<std::array<int, 3>> k; if (FILE* f = fopen(getenv("RT_KEYS") ? getenv("RT_KEYS") : "run/keys.txt", "r")) { std::array<int, 3> a; while (fscanf(f, "%d %d %d", &a[0], &a[1], &a[2]) == 3) k.push_back(a); fclose(f); } return k; }();
  static const char* nin = getenv("RT_NINTENDO"); if (nin) cfg.nintendoLayout = g_frames >= atoi(nin);  // frame at which the layout changes
  u32 b = 0; for (auto& k : keys) if (g_frames >= k[0] && g_frames < k[0] + k[2]) b |= 1u << k[1];
  if (const char* live = getenv("RT_LIVE")) {  // a file with "button frames" lines drives the game while it runs; button -1 saves a picture and the task list
    static std::vector<std::pair<int, int>> q; static size_t qi = 0; static int left = 0;
    if (qi >= q.size()) if (FILE* f = fopen(live, "r")) { q.clear(); qi = 0; int a, n; while (fscanf(f, "%d %d", &a, &n) == 2) q.push_back({a, n}); fclose(f); remove(live); if (!q.empty()) left = q[0].second; }
    if (qi < q.size()) {
      if (q[qi].first == -1) { g_shotNow = true; left = 0; } else if (q[qi].first >= 0) b |= 1u << q[qi].first;
      if (--left <= 0) { if (++qi < q.size()) left = q[qi].second; }
    }
  }
  g_touchButtons = b;
  static u64 t0 = SDL_GetTicks64();
  if (g_shotNow) { extern std::string comp_tree(); std::string t = comp_tree(); if (FILE* f = fopen((g_shots + "/tree" + std::to_string(g_frames) + ".txt").c_str(), "wb")) { fwrite(t.data(), 1, t.size(), f); fclose(f); }
    extern std::string comp_state(); std::string c = comp_state(); if (FILE* f = fopen((g_shots + "/state" + std::to_string(g_frames) + ".txt").c_str(), "wb")) { fwrite(c.data(), 1, c.size(), f); fclose(f); } }
  if (g_frames <= 3 || g_frames % g_every == 0 || g_shotNow) {
    g_shotNow = false;
    int x, y;
    SDL_GL_GetDrawableSize(w, &x, &y);
    std::vector<u8> b(x * y * 4);
    ((void(__stdcall*)(int, int, int, int, u32, u32, void*))SDL_GL_GetProcAddress("glReadPixels"))(0, 0, x, y, 0x1908, 0x1401, b.data());
    for (int r = 0; r < y / 2; r++) std::swap_ranges(b.begin() + r * x * 4, b.begin() + (r + 1) * x * 4, b.begin() + (y - 1 - r) * x * 4);
    SDL_Surface* s = SDL_CreateRGBSurfaceFrom(b.data(), x, y, 32, x * 4, 0xff, 0xff00, 0xff0000, 0);
    char n[512];
    snprintf(n, sizeof n, "%s/frame%05d.bmp", g_shots.c_str(), g_frames);
    SDL_SaveBMP(s, n);
    SDL_FreeSurface(s);
    rlog("frame %d at %.1f s (%dx%d)", g_frames, (SDL_GetTicks64() - t0) / 1000.0, x, y);
  }
  if (getenv("RT_COMP")) {  // second screen data: log it now and then
    extern std::atomic<bool> g_compOn; extern std::string comp_state(); extern void comp_tick(int);
    g_compOn = true; extern std::atomic<bool> g_escape; if (remove("run/escape.txt") == 0) g_escape = true; comp_tick(g_frames); cheat_tick(); rtmods_tick(); rtplugin_tick(); textpatch_tick(); devmenu_tick(); if (FILE* f = fopen("run/cheat.txt", "r")) { int a, b; while (fscanf(f, "%d %d", &a, &b) == 2) cheat_set(a, b); fclose(f); remove("run/cheat.txt"); }
    if (FILE* f = fopen("run/call.txt", "r")) {  // "rva a b c" in hex: calls a function of the game, for tests
      unsigned long long v[5]; std::vector<std::array<u64, 5>> l;
      while (fscanf(f, "%llx %llx %llx %llx %llx", v, v + 1, v + 2, v + 3, v + 4) == 5) l.push_back({v[0], v[1], v[2], v[3], v[4]});
      fclose(f); for (auto& c : l) rlog("call %llx = %llx", (unsigned long long)c[0], (unsigned long long)guest_call(Recomp::BASE + c[0], {c[1], c[2], c[3], c[4]}));
      remove("run/call.txt");
    }
    if (g_frames % g_every == 0) { std::string s = comp_state(); rlog("comp %d\n%s", g_frames, s.c_str()); if (FILE* f = fopen((g_shots + "/comp" + std::to_string(g_frames) + ".txt").c_str(), "wb")) { fwrite(s.data(), 1, s.size(), f); fclose(f); } }
  }
  if (g_maxFrames && g_frames >= g_maxFrames) rt_exit(0);
}
static LONG WINAPI onCrash(EXCEPTION_POINTERS* e) {
  auto* r = e->ExceptionRecord;
  HMODULE m = nullptr; char n[300] = "?";
  GetModuleHandleExA(6, (char*)r->ExceptionAddress, &m);
  if (m) GetModuleFileNameA(m, n, 300);
  extern u32 g_lastImport;
  rlog("host crash %lx at %s+%llx, address %llx, last import %s", r->ExceptionCode, n, (u64)r->ExceptionAddress - (u64)m, r->NumberParameters > 1 ? (u64)r->ExceptionInformation[1] : 0, g_rec.imports[g_lastImport].name.c_str());
  fatal("host crash");
}
int main(int c, char** v) {
  PROCESS_POWER_THROTTLING_STATE pt{PROCESS_POWER_THROTTLING_CURRENT_VERSION, PROCESS_POWER_THROTTLING_EXECUTION_SPEED, 0};  // full speed also in the background
  SetProcessInformation(GetCurrentProcess(), ProcessPowerThrottling, &pt, sizeof pt); SetPriorityClass(GetCurrentProcess(), ABOVE_NORMAL_PRIORITY_CLASS);
  SetUnhandledExceptionFilter(onCrash);
  if (c < 4) { printf("usage: rf4host <game folder> <save folder> <screenshot folder> [max frames] [every] [trace]\n"); return 1; }
  SDL_SetMainReady();
  cfg.gameDir = v[1]; cfg.saveDir = v[2]; g_shots = v[3];
  if (c > 4) g_maxFrames = atoi(v[4]);
  if (c > 5) g_every = atoi(v[5]);
  cfg.trace = c > 6 && !strcmp(v[6], "trace");
  extern bool g_glTrace; extern int g_traceFrame;
  if (c > 6 && v[6][0] == 'g') { g_glTrace = true; g_traceFrame = atoi(v[6] + 1); }
  g_magic = (u64)host_reserve(0, 65536);
  g_hostcallAddr = g_magic; g_trapAddr = g_magic + 16;
  extern bool g_es; extern std::string g_shaderDump; g_es = getenv("RT_GLES") != nullptr; if (g_es) g_shaderDump = "run/shaders";
  SDL_setenv("SDL_AUDIODRIVER", "dummy", 1);
  std::string err;
  if (!g_rec.load({cfg.gameDir + "/RF4S.exe", cfg.gameDir + "/emotedriver.dll"}, err)) { printf("%s\n", err.c_str()); return 1; }
  if (const char* pic = getenv("RT_PIC")) {  // test of the picture reader
    extern bool comp_picture(const std::string&, int&, int&, std::vector<u8>&); extern std::atomic<bool> g_compReady; g_compReady = true; int w, h; std::vector<u8> px;
    extern bool comp_art(const std::string&, bool, int, std::vector<int>&);
    std::string list = pic;  // name[:trim][:times], separated by commas, written to run/art/
    for (size_t i = 0; i < list.size();) {
      size_t e = list.find(',', i); if (e == std::string::npos) e = list.size(); std::string n = list.substr(i, e - i); i = e + 1; bool tr = false; int k = 1;
      size_t c = n.find(':'); if (c != std::string::npos) { tr = n[c + 1] == 't'; k = atoi(n.c_str() + c + 2); n = n.substr(0, c); }
      std::vector<int> o; if (!comp_art(n, tr, k, o)) { printf("no %s\n", n.c_str()); continue; }
      if (FILE* f = fopen(("run/art/" + n + ".argb").c_str(), "wb")) { fwrite(o.data(), 4, o.size(), f); fclose(f); }
    }
    return 0;
  }
  if (const char* pf = getenv("RT_PATCHES")) recomp_patches(g_rec, pf);  // code mods, the same patch file the app builds
  cheat_hooks(g_rec);
  g_rec.translate();
  galloc(16);  // create the guest heap before any processor is set up
  if (const char* s = getenv("RT_CHEATS")) cheat_start(s);
  if (!rt_start(g_rec, err)) { rlog("%s", err.c_str()); return 1; }
  rt_exit(0);
}
