// Diagnostic: trace of the game's machine code that actually runs. For mod development (finding where the logic
// lives) the app samples the program counter of the game thread 250 times a second: a small helper thread sends
// SIGUSR2, the signal handler stores the PC in a lock-free ring buffer, and every 5 s (and at the end) the samples
// are turned into a readable summary: which RVAs of RF4S.exe ran, how often, and inside which function (the PE
// exception table .pdata gives the function starts).
//
// The summary goes to its OWN file (code-trace.txt, passed as codetrace=<path>), never mixed with the game log:
// every line of that file starts with "##" (comment/header) or is "<rva-hex> <hits> <pct> <func-hex>+<off>".
// The main log only gets two marked lines:  codetrace: ## enabled ...  and  codetrace: ## stopped ...
#include "rt.h"
#if defined(__ANDROID__)
#include <pthread.h>
#include <signal.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
const size_t RING = 1 << 16;         // last 65536 PC samples kept (about 4 minutes at 250 Hz)
const long PERIOD_NS = 4000000;      // 4 ms -> 250 samples per second
const double DUMP_EVERY = 5.0;       // rewrite the summary file every 5 s
std::atomic<bool> g_run{false};
std::atomic<u64> g_pos{0}, g_total{0};
u32 g_ring[RING];
u8* g_codeLo = nullptr;
size_t g_codeLen = 0;
std::vector<u32> g_offs, g_rvas;     // code byte offset -> RVA of the guest instruction (sorted by offset)
std::vector<u32> g_fnB, g_fnE;       // function starts/ends from .pdata (sorted by start)
std::string g_path;
pthread_t g_gameThread, g_thread;
struct timespec g_start{};
struct sigaction g_old{};
bool g_installed = false;

double nowSec() {
  struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec + t.tv_nsec * 1e-9;
}

void onSample(int, siginfo_t*, void* vp) {
  u64 pc = (u64)((ucontext_t*)vp)->uc_mcontext.pc;
  g_total.fetch_add(1, std::memory_order_relaxed);
  if (pc < (u64)g_codeLo || pc >= (u64)g_codeLo + g_codeLen) return;  // runtime / host code
  u64 i = g_pos.fetch_add(1, std::memory_order_relaxed);
  g_ring[i & (RING - 1)] = (u32)(pc - (u64)g_codeLo);
}

u32 rvaOfOffset(u32 off) {
  auto it = std::upper_bound(g_offs.begin(), g_offs.end(), off);
  if (it == g_offs.begin()) return 0;
  return g_rvas[(it - g_offs.begin()) - 1];
}

int fnOfRva(u32 rva) {
  auto it = std::upper_bound(g_fnB.begin(), g_fnB.end(), rva);
  while (it != g_fnB.begin()) {
    --it;
    int i = (int)(it - g_fnB.begin());
    if (rva < g_fnE[i]) return i;
  }
  return -1;
}

void dumpFile() {
  u64 pos = g_pos.load(std::memory_order_relaxed);
  u64 n = std::min<u64>(pos, RING), first = pos - n;
  std::unordered_map<u32, u32> cnt, fnCnt;
  cnt.reserve(2048); fnCnt.reserve(512);
  for (u64 i = first; i < pos; i++) {
    u32 rv = rvaOfOffset(g_ring[i & (RING - 1)]);
    if (!rv) continue;
    cnt[rv]++;
    int f = fnOfRva(rv);
    fnCnt[f < 0 ? rv : g_fnB[f]] += 1;
  }
  std::vector<std::pair<u32, u32>> top(cnt.begin(), cnt.end()), topFn(fnCnt.begin(), fnCnt.end());
  auto byHits = [](const std::pair<u32, u32>& a, const std::pair<u32, u32>& b) {
    return a.second != b.second ? a.second > b.second : a.first < b.first;
  };
  std::sort(top.begin(), top.end(), byHits);
  std::sort(topFn.begin(), topFn.end(), byHits);
  std::string tmp = g_path + ".tmp";
  FILE* f = fopen(tmp.c_str(), "w");
  if (!f) return;
  double sec = nowSec() - g_start.tv_sec - g_start.tv_nsec * 1e-9;
  u64 total = g_total.load(std::memory_order_relaxed);
  fprintf(f, "## rf4s code trace — the game machine code that runs (diagnostic sampling)\n");
  fprintf(f, "## This file is separate from the game log (log.txt). Every line starts with '##' (header/comment)\n");
  fprintf(f, "## or is data:  <rva> <hits> <pct> <func>+<offset>   (addresses are offsets inside RF4S.exe)\n");
  fprintf(f, "## sampled %d Hz, uptime %.1f s, samples taken %llu, samples in this summary %llu, unique code %zu\n",
          250, sec, (unsigned long long)total, (unsigned long long)n, cnt.size());
  fprintf(f, "## top executed code (rva hits pct function+offset)\n");
  size_t lim = std::min<size_t>(top.size(), 400);
  for (size_t i = 0; i < lim; i++) {
    u32 rv = top[i].first; u32 hits = top[i].second;
    int fi = fnOfRva(rv);
    fprintf(f, "%x %u %.2f %%", rv, hits, n ? hits * 100.0 / n : 0.0);
    if (fi >= 0) fprintf(f, " %x+%x\n", g_fnB[fi], rv - g_fnB[fi]); else fprintf(f, " %x+0\n", rv);
  }
  fprintf(f, "## functions (the function that contains the executed code: rva hits pct size)\n");
  lim = std::min<size_t>(topFn.size(), 200);
  for (size_t i = 0; i < lim; i++) {
    u32 fb = topFn[i].first; u32 hits = topFn[i].second;
    int fi = fnOfRva(fb);
    fprintf(f, "%x %u %.2f %%", fb, hits, n ? hits * 100.0 / n : 0.0);
    if (fi >= 0) fprintf(f, " %x\n", g_fnE[fi] - g_fnB[fi]); else fprintf(f, " -\n");
  }
  fclose(f);
  rename(tmp.c_str(), g_path.c_str());
}

void* sampler(void*) {
  double last = nowSec();
  struct timespec pause{0, PERIOD_NS};
  while (g_run.load(std::memory_order_relaxed)) {
    nanosleep(&pause, nullptr);
    pthread_kill(g_gameThread, SIGUSR2);
    double t = nowSec();
    if (t - last >= DUMP_EVERY) { last = t; dumpFile(); }
  }
  return nullptr;
}

void parsePdata(const Recomp& r) {
  const std::vector<uint8_t>& im = r.image;
  auto rd16 = [&](size_t o) -> u32 { return o + 2 <= im.size() ? (im[o] | (u32)im[o + 1] << 8) : 0; };
  auto rd32 = [&](size_t o) -> u32 {
    return o + 4 <= im.size() ? ((u32)im[o] | (u32)im[o + 1] << 8 | (u32)im[o + 2] << 16 | (u32)im[o + 3] << 24) : 0;
  };
  if (im.size() < 0x40) return;
  size_t pe = rd32(0x3c);
  if (pe + 0x18 > im.size()) return;
  size_t opt = pe + 24;
  size_t dd = opt + (rd16(opt) == 0x20b ? 112 : 96);
  u32 exRva = rd32(dd + 3 * 8), exSize = rd32(dd + 3 * 8 + 4);
  if (!exRva || exRva + (size_t)exSize > im.size()) return;
  std::vector<std::pair<u32, u32>> fs;
  for (size_t o = exRva; o + 12 <= exRva + (size_t)exSize; o += 12) {
    u32 b = rd32(o), e = rd32(o + 4);
    if (b && e > b) fs.push_back({b, e});
  }
  std::sort(fs.begin(), fs.end());
  g_fnB.reserve(fs.size()); g_fnE.reserve(fs.size());
  for (auto& p : fs) { g_fnB.push_back(p.first); g_fnE.push_back(p.second); }
}

void buildMaps(const Recomp& r) {
  std::vector<std::pair<u32, u32>> om;  // (code byte offset, rva)
  om.reserve(r.map.size());
  for (auto& m : r.map) om.push_back({m.second, m.first});
  std::sort(om.begin(), om.end());
  g_offs.clear(); g_rvas.clear();
  g_offs.reserve(om.size()); g_rvas.reserve(om.size());
  for (auto& p : om) { g_offs.push_back(p.first); g_rvas.push_back(p.second); }
  parsePdata(r);
}
}  // namespace

void trace_set_code(const u8* lo, size_t len) { g_codeLo = (u8*)lo; g_codeLen = len; }
void trace_init(const Recomp& r) { buildMaps(r); }

bool trace_begin(const char* path) {
  if (!path || !*path) return false;
  if (g_run.load()) return true;
  g_path = path;
  pthread_t self = pthread_self();
  struct sigaction sa{};
  sa.sa_sigaction = onSample;
  sa.sa_flags = SA_SIGINFO | SA_RESTART | SA_ONSTACK;
  sigemptyset(&sa.sa_mask);
  if (sigaction(SIGUSR2, &sa, &g_old) != 0) { rlog("codetrace: ## cannot install the sample signal"); return false; }
  g_installed = true;
  g_gameThread = self;
  g_pos.store(0); g_total.store(0);
  memset(g_ring, 0, sizeof g_ring);
  clock_gettime(CLOCK_MONOTONIC, &g_start);
  g_run.store(true);
  if (pthread_create(&g_thread, nullptr, sampler, nullptr) != 0) {
    g_run.store(false);
    rlog("codetrace: ## cannot start the sampler thread"); return false;
  }
  rlog("codetrace: ## enabled, sampling 250 Hz -> %s (every line of that file starts with '##' or is code-trace data)", path);
  return true;
}

void trace_end() {
  if (!g_run.load()) return;
  g_run.store(false);
  pthread_join(g_thread, nullptr);
  dumpFile();
  if (g_installed) { sigaction(SIGUSR2, &g_old, nullptr); g_installed = false; }
  rlog("codetrace: ## stopped, %llu samples -> %s", (unsigned long long)g_total.load(), g_path.c_str());
}
#else
// other hosts (the PC test build) do not use the Android sampler: kept as empty functions so the runtime links
void trace_set_code(const u8*, size_t) {}
void trace_init(const Recomp&) {}
bool trace_begin(const char*) { return false; }
void trace_end() {}
#endif
