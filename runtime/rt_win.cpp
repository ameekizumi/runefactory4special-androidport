// Windows system functions, file paths and the (absent) Steam client.
#include "rt.h"
#include <atomic>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <filesystem>
#include <mutex>
#include <thread>
#include <vector>
extern int g_frames;
namespace fs = std::filesystem;
// Guest view: C:\game\ is the folder the player picked (never written to), C:\user\ is the save folder.
static std::string g_cwd = "C:/game/";
static std::string lower(std::string s) { for (auto& c : s) c = (char)tolower((u8)c); return s; }
static fs::path resolve(const fs::path& p) {  // case-insensitive lookup for Android
  std::error_code ec;
  if (fs::exists(p, ec)) return p;
  fs::path cur = p.root_path();
  for (const auto& part : p.relative_path()) {
    fs::path n = cur / part;
    if (!fs::exists(n, ec) && fs::is_directory(cur, ec))
      for (const auto& e : fs::directory_iterator(cur, ec)) if (lower(e.path().filename().string()) == lower(part.string())) { n = e.path(); break; }
    cur = n;
  }
  return cur;
}
std::string hostPath(const char* w) {
  std::string s = w ? w : "";
  for (auto& c : s) if (c == '\\') c = '/';
  if (!(s.size() > 1 && s[1] == ':')) s = g_cwd + s;
  std::string norm;  // resolve . and .. so a guest path cannot leave its folder
  std::vector<std::string> parts;
  size_t i = 3;
  while (i <= s.size()) {
    size_t j = s.find('/', i);
    if (j == std::string::npos) j = s.size();
    std::string p = s.substr(i, j - i);
    if (p == "..") { if (parts.size() > 1) parts.pop_back(); } else if (!p.empty() && p != ".") parts.push_back(p);
    i = j + 1;
  }
  bool game = !parts.empty() && lower(parts[0]) == "game", user = !parts.empty() && lower(parts[0]) == "user";
  std::string root = game ? cfg.gameDir : cfg.saveDir;
  for (size_t k = (game || user) ? 1 : 0; k < parts.size(); k++) norm += "/" + parts[k];
  return resolve(fs::path(root + norm)).string();
}
static u32 g_err() { return *(u32*)(self()->teb + 0x68); }
static void setErr(u32 e) { *(u32*)(self()->teb + 0x68) = e; }
static u64 fileTime(const fs::path& p) {
  std::error_code ec;
  auto t = fs::last_write_time(p, ec);
  if (ec) return 0;
  auto d = std::chrono::duration_cast<std::chrono::seconds>(fs::file_time_type::clock::now() - t).count();
  return ((u64)std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count() - d + 11644473600ull) * 10000000ull;
}
static u32 attrs(const fs::path& p) {
  std::error_code ec;
  auto s = fs::status(p, ec);
  if (ec || !fs::exists(s)) { setErr(2); return ~0u; }
  return fs::is_directory(s) ? 0x10 : 0x80;
}
#pragma pack(push, 4)
struct FindData { u32 attr; u64 c, a, w; u32 hi, lo, r0, r1; char name[260], alt[14]; };
#pragma pack(pop)
struct Finder { std::vector<fs::path> v; size_t i = 0; };
static bool wild(const char* p, const char* s) {
  if (!*p) return !*s;
  if (*p == '*') return wild(p + 1, s) || (*s && wild(p, s + 1));
  return *s && (*p == '?' || tolower((u8)*p) == tolower((u8)*s)) && wild(p + 1, s + 1);
}
static int nextFile(Finder* f, FindData* d) {
  if (f->i >= f->v.size()) { setErr(18); return 0; }
  auto& p = f->v[f->i++];
  std::error_code ec;
  memset(d, 0, sizeof *d);
  bool dir = fs::is_directory(p, ec);
  d->attr = dir ? 0x10 : 0x80;
  u64 n = dir ? 0 : fs::file_size(p, ec);
  d->hi = (u32)(n >> 32); d->lo = (u32)n;
  d->c = d->a = d->w = fileTime(p);
  strncpy(d->name, p.filename().string().c_str(), 259);
  return 1;
}
struct Event { std::mutex m; std::condition_variable c; bool set, manual; };

void reg_win() {
  DEF("GetSystemTimeAsFileTime", [](u64* t) { *t = (u64)std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::system_clock::now().time_since_epoch()).count() / 100 + 116444736000000000ull; });
  // RT_VT (PC tests): game time follows the frame count, so that a slow test run still plays films and fades at their real pace
  DEF("QueryPerformanceCounter", [](i64* t) {
    static const bool vt = getenv("RT_VT") != nullptr; static std::atomic<i64> calls{0};
    *t = cheat_clock(vt ? 1000000000ll + g_frames * 166667ll + calls++ * 2 : std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count() / 100);
    return 1;
  });
  DEF("QueryPerformanceFrequency", [](i64* t) { *t = 10000000; return 1; });
  DEF("OutputDebugStringA", [](const char* s) { std::string t = s ? s : ""; while (!t.empty() && t.back() == '\n') t.pop_back(); rlog("game: %s", t.c_str()); });
  DEF("GetLastError", []() { return g_err(); });
  DEF("CreateDirectoryA", [](const char* p, u64) { std::error_code ec; if (fs::create_directory(hostPath(p), ec)) return 1; setErr(ec ? 3 : 183); return 0; });
  DEF("GetFileAttributesA", [](const char* p) { return attrs(hostPath(p)); });
  DEF("GetFileAttributesExA", [](const char* p, int, u32* o) {
    fs::path h = hostPath(p);
    u32 a = attrs(h);
    if (a == ~0u) return 0;
    std::error_code ec;
    u64 t = fileTime(h), n = a & 0x10 ? 0 : fs::file_size(h, ec);
    o[0] = a;
    for (int i = 0; i < 3; i++) memcpy(o + 1 + 2 * i, &t, 8);
    o[7] = (u32)(n >> 32); o[8] = (u32)n;
    return 1;
  });
  DEF("GetTempPathA", [](u32 n, char* b) -> u32 { const char* t = "C:\\user\\tmp\\"; std::error_code ec; fs::create_directories(cfg.saveDir + "/tmp", ec); if (n > strlen(t)) strcpy(b, t); return (u32)strlen(t); });
  DEF("DeleteFileA", [](const char* p) { std::error_code ec; std::string h = hostPath(p); if (h.rfind(cfg.gameDir, 0) == 0) { setErr(5); return 0; } return fs::remove(h, ec) ? 1 : (setErr(2), 0); });
  DEF("FindFirstFileA", [](const char* p, FindData* d) -> i64 {
    std::string s = p;
    size_t k = s.find_last_of("\\/");
    std::string dir = k == std::string::npos ? "" : s.substr(0, k + 1), pat = k == std::string::npos ? s : s.substr(k + 1);
    if (pat == "*.*") pat = "*";
    Finder* f = new Finder;
    std::error_code ec;
    for (auto& e : fs::directory_iterator(hostPath(dir.c_str()), ec)) if (wild(pat.c_str(), e.path().filename().string().c_str())) f->v.push_back(e.path());
    if (!nextFile(f, d)) { delete f; setErr(2); return -1; }
    return (i64)f;
  });
  DEF("FindNextFileA", [](Finder* f, FindData* d) { return nextFile(f, d); });
  DEF("FindClose", [](Finder* f) { delete f; return 1; });
  DEF("SetCurrentDirectoryA", [](const char* p) { std::string s = p; for (auto& c : s) if (c == '\\') c = '/'; if (!(s.size() > 1 && s[1] == ':')) s = g_cwd + s; if (s.back() != '/') s += '/'; g_cwd = s; return 1; });
  DEF("GetModuleFileNameW", [](u64, u16* b, u32 n) -> u32 { const char* s = "C:\\game\\RF4S.exe"; u32 i = 0; for (; s[i] && i + 1 < n; i++) b[i] = s[i]; if (n) b[i] = 0; return i; });
  DEF("SHGetFolderPathA", [](u64, int, u64, u32, char* b) { strcpy(b, "C:\\user"); return 0; });
  DEF("WideCharToMultiByte", [](u32, u32, const u16* w, int n, char* b, int bn, u64, u64) -> int {
    std::string o;
    for (int i = 0; n < 0 || i < n; i++) {
      u32 c = w[i];
      if (c >= 0xD800 && c < 0xDC00 && (n < 0 || i + 1 < n)) c = 0x10000 + ((c - 0xD800) << 10) + (w[++i] - 0xDC00);
      if (c < 0x80) o += (char)c;
      else if (c < 0x800) { o += (char)(0xC0 | c >> 6); o += (char)(0x80 | (c & 63)); }
      else if (c < 0x10000) { o += (char)(0xE0 | c >> 12); o += (char)(0x80 | (c >> 6 & 63)); o += (char)(0x80 | (c & 63)); }
      else { o += (char)(0xF0 | c >> 18); o += (char)(0x80 | (c >> 12 & 63)); o += (char)(0x80 | (c >> 6 & 63)); o += (char)(0x80 | (c & 63)); }
      if (n < 0 && !c) break;
    }
    if (bn == 0) return (int)o.size();
    if ((int)o.size() > bn) { setErr(122); return 0; }
    memcpy(b, o.data(), o.size());
    return (int)o.size();
  });
  // critical sections keep the host object in their first 8 bytes
  DEF("InitializeCriticalSectionAndSpinCount", [](void** c, u32) { *c = new std::recursive_mutex; return 1; });
  DEF("EnterCriticalSection", [](void** c) { ((std::recursive_mutex*)*c)->lock(); });
  DEF("LeaveCriticalSection", [](void** c) { ((std::recursive_mutex*)*c)->unlock(); });
  DEF("DeleteCriticalSection", [](void** c) { delete (std::recursive_mutex*)*c; *c = nullptr; });
  DEF("CreateEventW", [](u64, int man, int init, u64) { Event* e = new Event; e->set = init != 0; e->manual = man != 0; return e; });
  DEF("SetEvent", [](Event* e) { { std::lock_guard<std::mutex> l(e->m); e->set = true; } e->manual ? e->c.notify_all() : e->c.notify_one(); return 1; });
  DEF("ResetEvent", [](Event* e) { std::lock_guard<std::mutex> l(e->m); e->set = false; return 1; });
  DEF("WaitForSingleObjectEx", [](Event* e, u32 ms, int) -> u32 {
    std::unique_lock<std::mutex> l(e->m);
    if (ms == ~0u) e->c.wait(l, [&] { return e->set; });
    else if (!e->c.wait_for(l, std::chrono::milliseconds(ms), [&] { return e->set; })) return 258;
    if (!e->manual) e->set = false;
    return 0;
  });
  DEF("CloseHandle", [](u64) { return 1; });
  DEF("GetModuleHandleW", [](u16* n) -> u64 { return n ? 0x10000 : Recomp::BASE; });  // the handle only ever reaches GetProcAddress
  DEF("GetProcAddress", [](u64, const char*) -> u64 { return 0; });
  DEF("GetCurrentProcess", []() -> i64 { return -1; });
  DEF("GetCurrentProcessId", []() -> u32 { return 4242; });
  DEF("GetCurrentThreadId", []() -> u32 { return self()->id; });
  DEF("IsProcessorFeaturePresent", [](u32 f) { return f == 10 || f == 6 ? 1 : 0; });
  DEF("IsDebuggerPresent", []() { return 0; });
  DEF("GetStartupInfoW", [](void* p) { memset(p, 0, 104); *(u32*)p = 104; });
  DEF("InitializeSListHead", [](u64* p) { p[0] = p[1] = 0; });
  DEF("SetUnhandledExceptionFilter", [](u64) -> u64 { return 0; });
  for (const char* n : {"RtlCaptureContext", "RtlLookupFunctionEntry", "RtlVirtualUnwind", "UnhandledExceptionFilter", "DebugBreak"}) raw(n, [](Ctx* c) { c->gpr[0] = 0; });
  DEF("TerminateProcess", [](u64, u32 c) { fatal("game terminated itself (%x)", c); });
  DEF("CoCreateInstance", [](u64, u64, u32, u64, u64* o) -> int { if (o) *o = 0; return (int)0x80040154; });
  // There is no Steam client on Android. Report that truthfully: the game has its own path for running without one.
  DEF("SteamAPI_Init", []() -> u8 { return 0; });
  DEF("SteamAPI_IsSteamRunning", []() -> u8 { return 0; });
  DEF("SteamAPI_GetHSteamUser", []() { return 0; });
  DEF("SteamInternal_FindOrCreateUserInterface", [](int, const char*) -> void* { return nullptr; });
  DEF("SteamInternal_ContextInit", [](u64* ctx) -> u64* { return ctx + 2; });  // {init function, counter, interface pointers (left null)}
  for (const char* n : {"SteamAPI_RunCallbacks", "SteamAPI_Shutdown", "SteamAPI_RegisterCallback", "SteamAPI_UnregisterCallback", "SteamAPI_RegisterCallResult", "SteamAPI_UnregisterCallResult"}) raw(n, [](Ctx* c) { c->gpr[0] = 0; });
}
