// Visual C++ runtime functions the game imports.
#include "rt.h"
#include "vfs.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <ctime>
#include <filesystem>
#include <mutex>
#include <unordered_set>
#include <thread>
#ifdef _WIN32
#define fseeko _fseeki64
#define ftello _ftelli64
#endif
// ---- printf / scanf with Windows va_list (an array of 8 byte slots)
static std::string fmtv(const char* f, const u64* ap) {
  std::string out;
  char b[512];
  for (; *f; f++) {
    if (*f != '%') { out += *f; continue; }
    if (f[1] == '%') { out += '%'; f++; continue; }
    std::string s = "%";
    f++;
    while (*f && strchr("-+ #0", *f)) s += *f++;
    if (*f == '*') { s += std::to_string((int)*ap++); f++; } else while (isdigit((u8)*f)) s += *f++;
    int prec = -1;
    if (*f == '.') { f++; prec = 0; if (*f == '*') { prec = (int)*ap++; f++; } else while (isdigit((u8)*f)) prec = prec * 10 + (*f++ - '0'); }
    int len = 4; bool wide = false;
    for (;;) {
      if (!strncmp(f, "I64", 3)) { len = 8; f += 3; }
      else if (!strncmp(f, "I32", 3)) { len = 4; f += 3; }
      else if (!strncmp(f, "ll", 2)) { len = 8; f += 2; }
      else if (*f == 'l') { wide = true; f++; }
      else if (*f == 'w') { wide = true; f++; }
      else if (!strncmp(f, "hh", 2)) { len = 1; f += 2; }
      else if (*f == 'h') { len = 2; f++; }
      else if (*f == 'z' || *f == 'j' || *f == 't' || *f == 'I') { len = 8; f++; }
      else if (*f == 'L') f++;
      else break;
    }
    if (!*f) break;
    std::string p = prec >= 0 ? "." + std::to_string(prec) : "";
    char c = *f;
    u64 v = *ap++;
    switch (c) {
      case 'd': case 'i': { long long x = len == 8 ? (long long)v : len == 2 ? (int16_t)v : len == 1 ? (int8_t)v : (int32_t)v; snprintf(b, sizeof b, (s + p + "lld").c_str(), x); out += b; break; }
      case 'u': case 'x': case 'X': case 'o': { unsigned long long x = len == 8 ? v : len == 2 ? (u16)v : len == 1 ? (u8)v : (u32)v; snprintf(b, sizeof b, (s + p + "ll" + c).c_str(), x); out += b; break; }
      case 'p': snprintf(b, sizeof b, "%016llX", (unsigned long long)v); out += b; break;
      case 'c': out += (char)v; break;
      case 'f': case 'F': case 'e': case 'E': case 'g': case 'G': case 'a': case 'A': { double d; memcpy(&d, &v, 8); snprintf(b, sizeof b, (s + p + c).c_str(), d); out += b; break; }
      case 's': case 'S': {
        std::string t;
        if (!v) t = "(null)";
        else if (wide || c == 'S') { for (const u16* w = (const u16*)v; *w && (prec < 0 || (int)t.size() < prec); w++) t += *w < 128 ? (char)*w : '?'; }
        else { const char* q = (const char*)v; size_t n = prec >= 0 ? strnlen(q, prec) : strlen(q); t.assign(q, n); }
        int w = 0; bool left = false;
        for (size_t i = 1; i < s.size(); i++) if (s[i] == '-') left = true; else if (isdigit((u8)s[i])) w = w * 10 + (s[i] - '0');
        if ((int)t.size() < w) t = left ? t + std::string(w - t.size(), ' ') : std::string(w - t.size(), ' ') + t;
        out += t;
        break;
      }
      case 'n': *(int*)v = (int)out.size(); break;
      default: out += s + c;
    }
  }
  return out;
}
static int scanv(const char* in, const char* f, const u64* ap) {
  const char* s = in;
  int got = 0;
  while (*f) {
    if (isspace((u8)*f)) { while (isspace((u8)*s)) s++; f++; continue; }
    if (*f != '%') { if (*s != *f) return got; s++; f++; continue; }
    f++;
    if (*f == '%') { if (*s != '%') return got; s++; f++; continue; }
    bool skip = false; int w = 0, len = 4;
    if (*f == '*') { skip = true; f++; }
    while (isdigit((u8)*f)) w = w * 10 + (*f++ - '0');
    for (;;) { if (!strncmp(f, "ll", 2)) { len = 8; f += 2; } else if (!strncmp(f, "I64", 3)) { len = 8; f += 3; } else if (*f == 'l') { if (strchr("fegEG", f[1])) len = 8; f++; } else if (!strncmp(f, "hh", 2)) { len = 1; f += 2; } else if (*f == 'h') { len = 2; f++; } else if (*f == 'z') { len = 8; f++; } else break; }
    char c = *f++;
    if (c == 'n') { if (!skip) *(int*)*ap++ = (int)(s - in); continue; }
    if (c != 'c' && c != '[') while (isspace((u8)*s)) s++;
    if (!*s) return got ? got : -1;
    if (strchr("diuxXo", c)) {
      char t[80]; size_t n = std::min<size_t>(w ? w : 79, 79); strncpy(t, s, n); t[n] = 0;
      char* e; unsigned long long v = c == 'd' || c == 'i' ? (unsigned long long)strtoll(t, &e, c == 'i' ? 0 : 10) : strtoull(t, &e, c == 'u' ? 10 : c == 'o' ? 8 : 16);
      if (e == t) return got;
      s += e - t;
      if (!skip) { memcpy((void*)*ap++, &v, len); got++; }
    } else if (strchr("fegEGaA", c)) {
      char t[80]; size_t n = std::min<size_t>(w ? w : 79, 79); strncpy(t, s, n); t[n] = 0;
      char* e; double v = strtod(t, &e);
      if (e == t) return got;
      s += e - t;
      if (!skip) { if (len == 8) *(double*)*ap++ = v; else *(float*)*ap++ = (float)v; got++; }
    } else {
      std::string set; bool neg = false;
      if (c == '[') { if (*f == '^') { neg = true; f++; } if (*f == ']') set += *f++; while (*f && *f != ']') { if (*f == '-' && f[1] != ']' && !set.empty()) { for (int k = (u8)set.back() + 1; k <= (u8)f[1]; k++) set += (char)k; f += 2; } else set += *f++; } if (*f) f++; }
      const char* b = s; int lim = w ? w : (c == 'c' ? 1 : 1 << 30);
      while (*s && lim-- > 0 && (c == 'c' || (c == 's' ? !isspace((u8)*s) : (set.find(*s) != std::string::npos) != neg))) s++;
      if (s == b) return got;
      if (!skip) { char* d = (char*)*ap++; memcpy(d, b, s - b); if (c != 'c') d[s - b] = 0; got++; }
    }
  }
  return got;
}

// ---- synchronisation objects: the guest object's first 8 bytes hold the host object
struct HMtx { std::recursive_timed_mutex m; };
static std::mutex g_lazy;
static HMtx* mtx(void** p) {
  if (!*p) { std::lock_guard<std::mutex> l(g_lazy); if (!*p) *p = new HMtx; }  // static std::mutex objects may be used before construction
  return (HMtx*)*p;
}
struct HThr { std::thread t; int code = 0; };
static std::mutex g_thm;
static std::unordered_map<u64, HThr*> g_thr;

// ---- runtime type information
struct RCol { u32 sig, off, cd; int type, hier, self; };
struct RHier { u32 sig, attr, n; int bases; };
struct RBase { int type; u32 n; int mdisp, pdisp, vdisp; u32 attr; };
static void* dynCast(void* p, int, void*, char* target, int isRef) {
  if (!p) return nullptr;
  RCol* col = ((RCol**)*(void**)p)[-1];
  u64 base = (u64)col - col->self;
  u8* whole = (u8*)p - col->off - (col->cd ? *(int*)((u8*)p - col->cd) : 0);
  RHier* h = (RHier*)(base + col->hier);
  int* arr = (int*)(base + h->bases);
  for (u32 i = 0; i < h->n; i++) {
    RBase* b = (RBase*)(base + arr[i]);
    if ((b->attr & 1) || strcmp((char*)(base + b->type) + 16, target + 16)) continue;
    u8* r = whole + b->mdisp;
    if (b->pdisp >= 0) { u8* vb = whole + b->pdisp; r += b->pdisp + *(int*)(*(u8**)vb + b->vdisp); }
    return r;
  }
  if (isRef) fatal("bad dynamic_cast");
  return nullptr;
}

static std::mutex g_saveFileM;
static std::unordered_set<FILE*> g_saveFiles;  // slot save files opened for writing (on save event at close)
void reg_crt() {
  // heap and memory
  DEF("malloc", [](size_t n) { void* p = galloc(n); memset(p, 0, n); return p; });  // zeroed: the game reads some fields it never set (its network check does)
  DEF("free", [](void* p) { gfree(p); });
  DEF("calloc", [](size_t n, size_t m) { void* p = galloc(n * m); memset(p, 0, n * m); return p; });
  DEF("realloc", [](void* p, size_t n) -> void* { if (!p) return galloc(n); if (!n) { gfree(p); return nullptr; } void* q = galloc(n); memcpy(q, p, std::min(n, gsize(p))); gfree(p); return q; });
  DEF("_aligned_malloc", [](size_t n, size_t a) { return galloc(n, a); });
  DEF("_aligned_free", [](void* p) { gfree(p); });
  DEF("_callnewh", [](size_t) { return 0; });
  DEF("_set_new_mode", [](int) { return 0; });
  DEF("memcpy", [](void* d, const void* s, size_t n) {
    static const bool dbg = getenv("RT_CPY") != nullptr; static int cnt;
    if (dbg && n >= 12 && n <= 256 && (fabsf(*(float*)s - 7.5f) < 0.01f || (fabsf(*(float*)s + 1) < 0.01f && fabsf(((float*)s)[1]) < 0.01f)) && cnt++ < 60) {
      std::string st; int k = 0; u64 rsp = self()->ctx->gpr[4];
      for (u64 p = rsp; k < 10 && p < rsp + 4096; p += 8) { u64 q = *(u64*)p - Recomp::BASE; if (q > 0x1000 && q < 0x440000 && ((u8*)Recomp::BASE)[q - 5] == 0xE8) { char b[32]; snprintf(b, 32, " %llx", (unsigned long long)q); st += b; k++; } }
      const float* f = (const float*)s; rlog("cpy %p <- %p %zu ret %llx [%g %g %g %g] stack%s", d, s, n, (unsigned long long)(*(u64*)rsp - Recomp::BASE), f[0], f[1], f[2], f[3], st.c_str());
    }
    return memmove(d, s, n); });
  DEF("memmove", [](void* d, const void* s, size_t n) { return memmove(d, s, n); });
  DEF("memset", [](void* d, int v, size_t n) { return memset(d, v, n); });
  DEF("memcmp", [](const void* a, const void* b, size_t n) { return memcmp(a, b, n); });
  DEF("memchr", [](const void* a, int c, size_t n) { return (void*)memchr(a, c, n); });
  // strings
  DEF("strchr", [](const char* a, int c) { return (char*)strchr(a, c); });
  DEF("strrchr", [](const char* a, int c) { return (char*)strrchr(a, c); });
  DEF("strstr", [](const char* a, const char* b) { return (char*)strstr(a, b); });
  DEF("strcmp", [](const char* a, const char* b) { return strcmp(a, b); });
  DEF("strncmp", [](const char* a, const char* b, size_t n) { return strncmp(a, b, n); });
  DEF("strncpy", [](char* a, const char* b, size_t n) { return strncpy(a, b, n); });
  DEF("strncpy_s", [](char* d, size_t dn, const char* s, size_t n) { if (!d || !dn) return 22; size_t l = strnlen(s, n); if (l >= dn) { if (n != (size_t)-1) { d[0] = 0; return 34; } l = dn - 1; } memcpy(d, s, l); d[l] = 0; return 0; });
  DEF("strtok", [](char* s, const char* d) -> char* { static thread_local char* nx; if (s) nx = s; if (!nx) return nullptr; nx += strspn(nx, d); if (!*nx) { nx = nullptr; return nullptr; } char* r = nx; nx += strcspn(nx, d); if (*nx) *nx++ = 0; else nx = nullptr; return r; });
  DEF("isspace", [](int c) { return c >= 0 && c < 128 ? isspace(c) : 0; });
  DEF("isalpha", [](int c) { return c >= 0 && c < 128 ? isalpha(c) : 0; });
  DEF("isalnum", [](int c) { return c >= 0 && c < 128 ? isalnum(c) : 0; });
  DEF("tolower", [](int c) { return c >= 'A' && c <= 'Z' ? c + 32 : c; });
  DEF("strtoul", [](const char* s, char** e, int b) -> u32 { return (u32)strtoul(s, e, b); });
  DEF("strtol", [](const char* s, char** e, int b) -> int32_t { long long v = strtoll(s, e, b); return (int32_t)(v > INT32_MAX ? INT32_MAX : v < INT32_MIN ? INT32_MIN : v); });
  DEF("_strtoui64", [](const char* s, char** e, int b) -> u64 { return strtoull(s, e, b); });
  DEF("_strtoi64", [](const char* s, char** e, int b) -> i64 { return strtoll(s, e, b); });
  DEF("strtod", [](const char* s, char** e) { return strtod(s, e); });
  DEF("atof", [](const char* s) { return atof(s); });
  DEF("atoi", [](const char* s) { return atoi(s); });
  // math
#define M1(n) DEF(#n, [](double x) { return n(x); });
#define F1(n) DEF(#n, [](float x) { return n(x); });
  M1(ceil) M1(exp) M1(sqrt) M1(cos) M1(log) M1(floor) M1(sin)
  F1(roundf) F1(sinf) F1(sqrtf) F1(cosf) F1(acosf) F1(ceilf) F1(floorf) F1(atanf) F1(logf)
  DEF("modff", [](float x, float* i) { return modff(x, i); });
  DEF("atan2f", [](float a, float b) { return atan2f(a, b); });
  DEF("ldexp", [](double a, int b) { return ldexp(a, b); });
  DEF("fmodf", [](float a, float b) { return fmodf(a, b); });
  DEF("powf", [](float a, float b) { return powf(a, b); });
  DEF("fmod", [](double a, double b) { return fmod(a, b); });
  DEF("pow", [](double a, double b) { return pow(a, b); });
  DEF("__setusermatherr", [](u64) {});
  // Windows rand(): keep the original generator so that game behaviour matches
  static thread_local u32 seed = 1;
  DEF("srand", [](u32 s) { seed = s; });
  DEF("rand", []() -> int { seed = seed * 214013 + 2531011; return (seed >> 16) & 0x7fff; });
  DEF("qsort", [](u8* b, size_t n, size_t w, u64 f) {  // heap sort through a guest comparison
    if (n < 2) return;
    u8* t = (u8*)galloc(w);
    auto sift = [&](size_t i, size_t m) { for (;;) { size_t c = 2 * i + 1; if (c >= m) return; if (c + 1 < m && (int)guest_call(f, {(u64)(b + c * w), (u64)(b + (c + 1) * w)}) < 0) c++; if ((int)guest_call(f, {(u64)(b + i * w), (u64)(b + c * w)}) >= 0) return; memcpy(t, b + i * w, w); memcpy(b + i * w, b + c * w, w); memcpy(b + c * w, t, w); i = c; } };
    for (size_t i = n / 2; i-- > 0;) sift(i, n);
    for (size_t m = n - 1; m > 0; m--) { memcpy(t, b, w); memcpy(b, b + m * w, w); memcpy(b + m * w, t, w); sift(0, m); }
    gfree(t);
  });
  // stdio; all of these go through the virtual file layer, so the game can read its files from a .sqsh image
  DEF("__acrt_iob_func", [](u32 i) { return i == 0 ? stdin : i == 1 ? stdout : stderr; });
  DEF("fopen", [](const char* p, const char* m) -> FILE* {
    std::string h = hostPath(p);
    // Opening a save slot for writing: keep a copy of the previous main save as .pre (generic safety net,
    // independent of any mod). Opening one for reading queues the runtime mods' 'on load' event.
    size_t sl = h.find_last_of("/\\");
    std::string base = sl == std::string::npos ? h : h.substr(sl + 1);
    for (auto& c : base) if (c >= 'A' && c <= 'Z') c = (char)(c + 32);
    // "rf4_s01.sav" .. "rf4_s20.sav" (rf4_sys.sav carries the slot list, not a save being loaded)
    bool slotSave = base.size() == 11 && base.compare(0, 5, "rf4_s") == 0 && base.compare(7, 4, ".sav") == 0 &&
                    base[5] >= '0' && base[5] <= '9' && base[6] >= '0' && base[6] <= '9';
    bool saveWrite = slotSave && m && (m[0] == 'w' || m[0] == 'a' || strchr(m, '+'));
    if (saveWrite) {
      std::error_code ec;
      if (std::filesystem::exists(h, ec)) std::filesystem::copy_file(h, h + ".pre", std::filesystem::copy_options::overwrite_existing, ec);
    }
    if (slotSave && m && m[0] == 'r' && !strchr(m, '+')) rtmods_event_load();
    FILE* f = vfs_open(h, strchr(m, 'b') ? m : (std::string(m) + "b").c_str());
    if (f && saveWrite) { std::lock_guard<std::mutex> l(g_saveFileM); g_saveFiles.insert(f); }
    if (cfg.trace) rlog("fopen %s %s -> %s", p, m, f ? "ok" : "missing");
    return f;
  });
  DEF("fclose", [](FILE* f) {
    bool wasSave = false;
    { std::lock_guard<std::mutex> l(g_saveFileM); wasSave = g_saveFiles.erase(f) != 0; }
    int r = vfs_close(f);
    if (wasSave) rtmods_event_save();  // save slot finished writing: runtime mods get the 'on save' event next tick
    return r;
  });
  DEF("fread", [](void* b, size_t s, size_t n, FILE* f) { return s ? vfs_read(b, s * n, f) / s : 0; });
  DEF("fwrite", [](const void* b, size_t s, size_t n, FILE* f) { return s ? vfs_write(b, s * n, f) / s : 0; });
  DEF("fseek", [](FILE* f, int o, int w) -> int { return vfs_seek(f, o, w) ? 0 : -1; });
  DEF("_fseeki64", [](FILE* f, i64 o, int w) -> int { return vfs_seek(f, o, w) ? 0 : -1; });
  DEF("ftell", [](FILE* f) -> int { return (int)vfs_tell(f); });
  DEF("_ftelli64", [](FILE* f) -> i64 { return vfs_tell(f); });
  DEF("feof", [](FILE* f) { return vfs_eof(f) ? 1 : 0; });
  DEF("_set_fmode", [](int) { return 0; });
  DEF("__p__commode", []() { static int* p = (int*)galloc(16); *p = 0; return p; });
  DEF("__stdio_common_vsprintf", [](u64 opt, char* b, size_t n, const char* f, u64, const u64* ap) -> int {
    std::string s = fmtv(f, ap);
    if (b && n) { size_t k = std::min(s.size(), n - 1); memcpy(b, s.data(), k); if (s.size() < n || (opt & 2) || (opt & 1)) b[k] = 0; else if (s.size() == n) b[n - 1] = s[n - 1]; else b[n - 1] = s[n - 1]; }
    if (s.size() >= n && b && !(opt & 2)) return s.size() == n && !(opt & 1) ? (int)n : -1;
    return (int)s.size();
  });
  DEF("__stdio_common_vsnprintf_s", [](u64, char* b, size_t n, size_t mx, const char* f, u64, const u64* ap) -> int { std::string s = fmtv(f, ap); size_t k = std::min({s.size(), n ? n - 1 : 0, mx}); if (b && n) { memcpy(b, s.data(), k); b[k] = 0; } return k < s.size() ? -1 : (int)k; });
  DEF("__stdio_common_vfprintf", [](u64, FILE* o, const char* f, u64, const u64* ap) -> int { std::string s = fmtv(f, ap); if (o == stdout || o == stderr) { while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back(); rlog("game: %s", s.c_str()); } else vfs_write(s.data(), s.size(), o); return (int)s.size(); });
  DEF("__stdio_common_vsscanf", [](u64, const char* b, size_t, const char* f, u64, const u64* ap) { return scanv(b, f, ap); });
  // start-up and shutdown
  DEF("_initterm_e", [](u64* a, u64* b) -> int { for (; a < b; a++) if (*a) { int r = (int)guest_call(*a); if (r) return r; } return 0; });
  DEF("_initterm", [](u64* a, u64* b) { for (; a < b; a++) if (*a) guest_call(*a); });
  DEF("_get_narrow_winmain_command_line", []() { return gstr(""); });
  DEF("_errno", []() { return (int*)(self()->teb + 0x1800); });
  for (const char* n : {"_set_app_type", "_seh_filter_exe", "_seh_filter_dll", "_crt_atexit", "_register_onexit_function", "_initialize_onexit_table", "_execute_onexit_table", "_initialize_narrow_environment", "_configure_narrow_argv", "_controlfp", "_register_thread_local_exe_atexit_callback", "_cexit", "_c_exit", "_configthreadlocale", "__std_type_info_destroy_list"}) raw(n, [](Ctx* c) { c->gpr[0] = 0; });
  for (const char* n : {"exit", "_exit"}) DEF(n, [](int c) { rlog("exit(%d)", c); rt_exit(c); });
  for (const char* n : {"abort", "terminate", "__std_terminate", "_purecall", "_invalid_parameter_noinfo_noreturn", "?_Xlength_error@std@@YAXPEBD@Z", "?_Xout_of_range@std@@YAXPEBD@Z", "?_Xbad_alloc@std@@YAXXZ", "?_Xbad_function_call@std@@YAXXZ", "?_Throw_Cpp_error@std@@YAXH@Z", "?_Throw_C_error@std@@YAXH@Z", "longjmp", "__CxxFrameHandler3", "__C_specific_handler"}) { std::string s = n; raw(n, [s](Ctx*) { fatal("game called %s", s.c_str()); }); }
  raw("_CxxThrowException", [](Ctx* c) {
    std::string n = "?";
    if (u32* ti = (u32*)c->gpr[2]) { u64 b = Recomp::BASE; u32* arr = (u32*)(b + ti[3]); if (ti[3] && arr[0]) { u32* ct = (u32*)(b + arr[1]); n = (char*)(b + ct[1] + 16); } }
    fatal("C++ exception %s", n.c_str());
  });
  DEF("__intrinsic_setjmp", [](u64, u64) { return 0; });  // only used by error paths of the bundled decoders
  DEF("__std_exception_copy", [](u64* s, u64* d) { if ((u8)s[1] && s[0]) { char* p = (char*)galloc(strlen((char*)s[0]) + 1); strcpy(p, (char*)s[0]); d[0] = (u64)p; *(u8*)&d[1] = 1; } else { d[0] = s[0]; *(u8*)&d[1] = 0; } });
  DEF("__std_exception_destroy", [](u64* d) { if ((u8)d[1]) gfree((void*)d[0]); d[0] = 0; *(u8*)&d[1] = 0; });
  DEF("__RTDynamicCast", dynCast);
  DEF("setlocale", [](int, const char*) { return gstr("C"); });
  DEF("getenv", [](const char*) -> char* { return nullptr; });
  DEF("_time64", [](i64* p) -> i64 { i64 t = time(nullptr); if (p) *p = t; return t; });
  DEF("_wfullpath", [](u16* b, const u16* p, size_t n) -> u16* { size_t l = 0; while (p[l]) l++; if (!b) b = (u16*)galloc((l + 1) * 2); else if (l >= n) return nullptr; memcpy(b, p, (l + 1) * 2); return b; });
  // std::thread, mutex, condition_variable support
  DEF("_Mtx_init_in_situ", [](void** m, int) { *m = new HMtx; });
  DEF("_Mtx_destroy_in_situ", [](void** m) { delete (HMtx*)*m; *m = nullptr; });
  DEF("_Mtx_init", [](void*** m, int) { void** p = (void**)galloc(96); memset(p, 0, 96); *p = new HMtx; *m = p; return 0; });
  DEF("_Mtx_destroy", [](void** m) { if (m) { delete (HMtx*)*m; gfree(m); } });
  DEF("_Mtx_lock", [](void** m) { mtx(m)->m.lock(); return 0; });
  DEF("_Mtx_unlock", [](void** m) { mtx(m)->m.unlock(); return 0; });
  DEF("_Cnd_init", [](void*** c) { void** p = (void**)galloc(96); memset(p, 0, 96); *p = new std::condition_variable_any; *c = p; return 0; });
  DEF("_Cnd_destroy", [](void** c) { if (c) { delete (std::condition_variable_any*)*c; gfree(c); } });
  DEF("_Cnd_signal", [](void** c) { ((std::condition_variable_any*)*c)->notify_one(); return 0; });
  DEF("_Cnd_wait", [](void** c, void** m) { ((std::condition_variable_any*)*c)->wait(mtx(m)->m); return 0; });
  DEF("_Cnd_do_broadcast_at_thread_exit", []() {});
  DEF("_Thrd_yield", []() { std::this_thread::yield(); });
  DEF("_Thrd_id", []() -> u32 { return self()->id; });
  DEF("_Xtime_get_ticks", []() -> i64 { return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::system_clock::now().time_since_epoch()).count() / 100; });
  DEF("_Thrd_sleep", [](const i64* x) { i64 ns = x[0] * 1000000000ll + *(const int32_t*)&x[1]; auto now = std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::system_clock::now().time_since_epoch()).count(); if (ns > now) std::this_thread::sleep_for(std::chrono::nanoseconds(ns - now)); });
  DEF("_Thrd_start", [](u64* thr, u64 fn, u64 arg) {
    HThr* h = new HThr;
    static std::atomic<u32> ids{1};
    u64 key = 0x7000000000ull + 16 * ids++;
    std::atomic<u32> id{0};
    { std::lock_guard<std::mutex> l(g_thm); g_thr[key] = h; }
    h->t = std::thread([h, fn, arg, &id] { id = self()->id; h->code = (int)guest_call(fn, {arg}); });
    while (!id) std::this_thread::yield();
    thr[0] = key; *(u32*)&thr[1] = id;
    return 0;
  });
  auto take = +[](u64 k) -> HThr* { std::lock_guard<std::mutex> l(g_thm); auto i = g_thr.find(k); if (i == g_thr.end()) return nullptr; HThr* h = i->second; g_thr.erase(i); return h; };
  static HThr* (*tk)(u64) = take;
  DEF("_Thrd_join", [](u64* thr, int* code) { HThr* h = tk(thr[0]); if (!h) return 1; h->t.join(); if (code) *code = h->code; delete h; return 0; });
  DEF("_Thrd_detach", [](u64* thr) { HThr* h = tk(thr[0]); if (!h) return 1; h->t.detach(); return 0; });
}
