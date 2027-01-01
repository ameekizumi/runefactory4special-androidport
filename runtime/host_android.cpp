// Android host: the translated ARM64 code runs directly on the processor.
#include "rt.h"
#include "vfs.h"
#include "sqfs.h"
#include <SDL.h>
#include <atomic>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <csignal>
#include <cstring>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <jni.h>
#include <mutex>
#include <vector>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>
u64 g_hostcallAddr = (u64)rt_hostcall, g_trapAddr = (u64)rt_trap;
extern int g_frames;
extern bool g_es;
static Recomp g_rec;
static u8* g_codeAt; static size_t g_codeLen;

void* host_reserve(u64 a, size_t n) {
  void* p = mmap((void*)a, n, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE | 0x100000 /* MAP_FIXED_NOREPLACE */, -1, 0);
  if (p == MAP_FAILED || (u64)p != a) fatal("cannot place memory at %llx (%zu bytes): %s", (unsigned long long)a, n, strerror(errno));
  return p;
}
void host_code(u8* p, size_t n) {
  if (mprotect(p, n, PROT_READ | PROT_EXEC)) fatal("cannot make the translated code executable: %s", strerror(errno));
  __builtin___clear_cache((char*)p, (char*)p + n);
  g_codeAt = p; g_codeLen = n;
}
void host_run(Ctx* c, u64, const void* code, int) { ((void (*)(Ctx*, const void*))(c->codeBase + g_rec.enterOff))(c, code); }
static double now() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
static float g_fps;
static double g_startTime;
static long g_totalFrames = 0;
static float g_worstFrameMs = 0;
void rt_exit(int c) {
  double el = now() - g_startTime;
  rlog("perf: summary frames=%ld time=%.1fs avg_fps=%.1f worst=%.1fms", g_totalFrames, el, el > 0 ? g_totalFrames / el : 0, g_worstFrameMs);
  rlog("vfs: %s", vfs_summary().c_str());
  rlog("exit after %d frames", g_frames);
  _exit(c);
}
extern std::atomic<bool> g_paused;
void comp_tick(int frame);
// ---- shown frame rate with frameskip. The game loop always runs 60 ticks per second: the ticks that are skipped
// still run the game logic and drop only their drawing (the screen draw calls are dropped in rt_gfx).
//   fps.limit "auto" (0): hold 60 fps; when the loop misses the 60 Hz tick budget in two 5 s windows in a row, show 30
//     fps (half the drawing) and try 60 fps again every few windows; stay at 60 when the test is fine. Works at every
//     render resolution (it never changes the resolution).
//   15/30/45/60: the shown frame rate stays fixed at that value (45 -> 3 of 4 ticks, 30 -> every 2nd, 15 -> 1 of 4).
std::atomic<int> g_fpsCap{60};          // the frame rate the frameskip shows right now (15/30/45/60)
std::atomic<bool> g_skipRender{false};  // next game tick runs its logic but draws nothing and does not present (frameskip)
static std::atomic<int> g_fpsLimit{0};  // the player's setting: 0 = auto, else 15/30/45/60
static std::atomic<int> g_fpsGen{1};    // bumped by nativeSetFpsLimit; host_frame applies the new setting on its next tick
static int g_fpsGenSeen = 0, g_autoBad = 0, g_autoWait = 0, g_autoTest = 0, g_autoEvery = 4;
extern void audio_perf_take(long* n, double* avg_ms, double* max_ms);
static long rssKb() {
  FILE* f = fopen("/proc/self/status", "r");
  if (!f) return 0;
  char line[256]; long kb = 0;
  while (fgets(line, sizeof line, f)) if (!strncmp(line, "VmRSS:", 6)) { kb = atol(line + 6); break; }
  fclose(f);
  return kb;
}
static int cmpF(const void* a, const void* b) { float x = *(const float*)a, y = *(const float*)b; return x < y ? -1 : x > y ? 1 : 0; }
static const int PERF_MAX = 600;
extern void* g_glCtx;  // the GL context made for the game window (rt_gfx.cpp)
extern SDL_Window* g_sdlWindow;  // the SDL window of the game (rt_gfx.cpp)
static std::atomic<int> g_appState{-1};  // from Java: bit 0 = activity started, bit 1 = surface ready, bit 2 = window focus
static bool g_ctxReleased;  // the pause handed the GL context back and it is not bound to the (new) surface yet

// Binds the game's GL context to the window's current surface again once the app is visible and Android has made a
// surface. Returns true when the context is bound. Safe to call from any frame.
static bool bindContextAgain() {
  int s = g_appState.load(std::memory_order_relaxed);
  if (s < 0 || (s & 1) == 0 || (s & 2) == 0 || !g_glCtx || !g_sdlWindow) return false;
  if (SDL_GL_MakeCurrent(g_sdlWindow, g_glCtx) != 0 || SDL_GL_GetCurrentContext() != g_glCtx) return false;
  g_ctxReleased = false;
  esResetRenderTarget();  // the offscreen render target (render scale) is made anew
  rlog("android: GL context bound to the window again (%p)", g_glCtx);
  return true;
}

// While the emulator's own menu, its settings or an editor holds the game (g_paused) the game loop does not run.
// SDL's Android pause is not left to SDL's own event pump here: in its blocking mode the pump parks the SDL thread in
// SDL_SemWait(Android_ResumeSem), and after "pause menu open + screen off" that resume was sometimes never handed
// back (the picture stayed black). So the two things that matter are done directly: hand the GL context back before
// Android destroys the window surface, and bind the game's context to the new surface when the app is back.
static void pausePump() {
  bool failLogged = false;
  int lastState = -2;
  double lastFailLog = 0;
  while (g_paused) {
    int s = g_appState.load(std::memory_order_relaxed);
    bool bg = s >= 0 && (s & 1) == 0, surf = (s & 2) != 0;
    if (s != lastState) {
      lastState = s;
      rlog("android: paused: app %s%s (state %d)", bg ? "in background" : "visible", surf ? ", surface ready" : ", no surface yet", s);
    }
    if (bg && !g_ctxReleased) {
      if (g_glCtx && SDL_GL_GetCurrentContext() == g_glCtx) SDL_GL_MakeCurrent(g_sdlWindow, nullptr);
      g_ctxReleased = true;
      rlog("android: app to background while paused (emu menu open): GL context released");
    } else if (!bg && g_ctxReleased && surf) {  // visible again and Android has made a new surface: bind our context to it
      if (bindContextAgain()) {
        failLogged = false;
        rlog("android: back in foreground while paused");
      } else {
        double t = now();
        if (!failLogged || t - lastFailLog > 2.0) { lastFailLog = t; failLogged = true; rlog("android: GL context could not be bound yet: %s", SDL_GetError()); }
      }
    }
    if (!g_paused) break;
    usleep(10000);
  }
}
// Auto frame rate (see the globals above): one call per 5 s window, with the mean and the 95th percentile tick time.
static void autoFpsSet(int cap, const char* why) {
  int old = g_fpsCap.exchange(cap);
  if (old != cap) rlog("perf: auto frameskip picture %d -> %d fps (%s)", old, cap, why);
}
static void autoFpsWindow(double avgMs, double p95Ms, double maxMs) {
  if (g_fpsLimit.load() != 0) return;  // fixed frame rate chosen: nothing to decide
  // A window containing a big one-off stall (scene load, texture decode, card read) says nothing about the steady
  // frame rate: skip the decision instead of switching the picture rate because of it.
  bool stall = maxMs > 300.0;
  bool slow = avgMs > 18.6 || p95Ms > 26.0;  // the 16.7 ms tick budget is being missed again and again
  if (g_fpsCap.load() >= 60) {
    if (g_autoTest) {  // windows at 60 fps as a test: need one clean window to judge
      if (stall) return;
      g_autoTest = 0; g_autoBad = 0;
      if (slow) { autoFpsSet(30, "60 fps test failed"); g_autoWait = g_autoEvery; g_autoEvery = std::min(g_autoEvery * 2, 24); }
      else rlog("perf: auto frameskip 60 fps is fine again");
    } else if (stall) return;
    else if (slow) {
      if (++g_autoBad >= 3) { g_autoBad = 0; autoFpsSet(30, "ticks slower than 60/s"); g_autoWait = 4; }
    } else g_autoBad = 0;
  } else if (g_autoWait > 0) g_autoWait--;
  else { g_autoTest = 1; autoFpsSet(60, "testing 60 fps"); }
}
// Called at the end of every game tick by the SDL_GL_SwapWindow shim, after the picture was presented or skipped. It
// holds the tick to a steady 60 Hz wall clock grid so the game logic always runs 60 times per second (normal game
// speed) at every shown frame rate. The grid follows the tick's own slot, not the swap: eglSwapBuffers can block on
// vsync while a frameskip tick does not, so pacing from the swap made a 30 fps picture run the game at ~50 ticks/s
// (slow) and a 15 fps picture at ~110 ticks/s (fast).
void host_tick_end() {
  static double nextSlot = 0;
  double t = now();
  if (nextSlot == 0 || t - nextSlot > 0.25 || nextSlot - t > 0.25) nextSlot = t;  // first tick, after a pause or a long stall
  nextSlot += 1.0 / 60.0;
  double wait = nextSlot - t;
  if (wait > 0.001) { timespec sl; sl.tv_sec = (time_t)wait; sl.tv_nsec = (long)((wait - sl.tv_sec) * 1e9); nanosleep(&sl, nullptr); }
}
void host_frame(SDL_Window* w) {
  comp_tick(g_frames); cheat_tick(); rtmods_tick(); rtplugin_tick(); textpatch_tick(); devmenu_tick();
  if (g_fpsGenSeen != g_fpsGen.load()) {  // the player changed the FPS limit setting
    g_fpsGenSeen = g_fpsGen.load();
    int lim = g_fpsLimit.load();
    g_autoBad = 0; g_autoWait = 0; g_autoTest = 0; g_autoEvery = 4;
    g_fpsCap = (lim == 15 || lim == 30 || lim == 45) ? lim : 60;
    g_skipRender = false;
  }
  static double t0 = now(), last = t0, prev = t0, logged = 0;
  static int n = 0;
  static int presented = 0;  // ticks that actually drew and presented (a frameskip tick does not)
  static float ms[PERF_MAX]; static int msi = 0; static long jank = 0;
  if (g_paused) {  // launcher menu, full settings or an editor is open
    double p0 = now();
    pausePump();
    if (now() - p0 > 1.0) {  // a real pause: start the frame statistics again, so the gap does not show up as a slow frame
      double t = now();
      last = t; prev = t; logged = t; n = 0; msi = 0; jank = 0; g_fps = 0;
      g_skipRender = false;
    }
  }
  double t = now();
  double dt = t - prev; prev = t;
  if (g_ctxReleased) bindContextAgain();  // the pause ended before the surface was back
  if ((g_frames & 63) == 0) {  // SDL can only keep the context across a background pause; tell when it had to hand out a new one
    void* c = SDL_GL_GetCurrentContext();
    if (c && c != g_glCtx) { rlog("android: GL context changed after a background pause (was %p, now %p): the game's GL objects were lost", g_glCtx, c); g_glCtx = c; }
  }
  if (g_frames == 1) { int x, y; SDL_GL_GetDrawableSize(w, &x, &y); rlog("first frame, %dx%d", x, y); t0 = logged = t; dt = 0;
    rlog("perf: first frame after %.2fs, drawable %dx%d", t - g_startTime, x, y); }
  if (dt > 0 && dt < 5) {
    float m = (float)(dt * 1000.0);
    if (msi < PERF_MAX) ms[msi++] = m;
    // the logic always runs on a 60 Hz grid: janky means clearly slower than the 60 fps period
    if (m > 33.4f && g_frames > 1) jank++;
    g_totalFrames++; g_worstFrameMs = std::max(g_worstFrameMs, m);
  }
  if (!g_skipRender.load(std::memory_order_relaxed)) { n++; presented++; }  // fps of what is shown on the screen
  if (t - last >= 1) g_fps = n / (t - last);
  if (logged > 0 && t - logged >= 5) {
    int cnt = msi; double sum = 0; float mx = 0;
    for (int i = 0; i < cnt; i++) { sum += ms[i]; mx = std::max(mx, ms[i]); }
    float p50 = 0, p95 = 0, p99 = 0;
    if (cnt > 0) {
      float* c = (float*)malloc(cnt * sizeof(float));
      if (c) {
        memcpy(c, ms, cnt * sizeof(float));
        qsort(c, cnt, sizeof(float), cmpF);
        p50 = c[(int)(cnt * 0.50)]; p95 = c[std::min(cnt - 1, (int)(cnt * 0.95))]; p99 = c[std::min(cnt - 1, (int)(cnt * 0.99))];
        free(c);
      }
    }
    long an = 0; double aavg = 0, amax = 0; audio_perf_take(&an, &aavg, &amax);
    double avg = cnt ? sum / cnt : 0, span = t - logged;
    VCounters vc = vfs_counters();
    char extra[128] = "";
    if (vc.image) snprintf(extra, sizeof extra, " sqfs=op%llu,mb%.1f,rd%.1f,err%llu heap=%zuMB", (unsigned long long)(vc.opens + vc.reads), vc.bytes / 1048576.0, vc.diskBytes / 1048576.0, (unsigned long long)vc.errors, gheapUsed() >> 20);
    double fpsShown = span > 0 ? presented / span : 0;
    rlog("perf: frame %d fps=%.1f avg=%.2fms p50=%.2f p95=%.2f p99=%.2f max=%.2f jank=%.1f%% rss=%ldMB audio=%.2fms(max %.2fms, n=%ld)%s",
         g_frames, fpsShown, avg, p50, p95, p99, mx, cnt ? 100.0 * jank / cnt : 0, rssKb() >> 10, aavg, amax, an, extra);
    autoFpsWindow(avg, p95, mx);
    logged = t; msi = 0; jank = 0; presented = 0;
  }
  if (t - last >= 1) { last = t; n = 0; }
}

// Guest address of a position in the translated code, for crash reports
static u32 guestOf(u64 pc) {
  if (!g_codeAt || pc < (u64)g_codeAt || pc >= (u64)g_codeAt + g_codeLen) return 0;
  u32 off = (u32)(pc - (u64)g_codeAt), best = 0, va = 0;
  for (auto& m : g_rec.map) if (m.second <= off && m.second >= best && m.first < Recomp::THUNKS) { best = m.second; va = m.first; }
  return va;
}
static struct sigaction g_old[32];
static void onSignal(int s, siginfo_t* i, void* u) {
  static std::atomic<int> once{0};
  if (once++ == 0) {
    auto& m = ((ucontext_t*)u)->uc_mcontext;
    u32 g = guestOf(m.pc);
    rlog("CRASH signal %d code %d address %p pc %llx lr %llx guest code %x (called from %x)", s, i->si_code, i->si_addr, (unsigned long long)m.pc, (unsigned long long)m.regs[30], g, guestOf(m.regs[30]));
    if (g) { std::string r; for (int k = 0; k < 29; k++) { char b[40]; snprintf(b, sizeof b, " x%d=%llx", k, (unsigned long long)m.regs[k]); r += b; } rlog("%s", r.c_str()); }
    extern u32 g_lastImport;
    if (g_lastImport < g_rec.imports.size()) rlog("last import %s", g_rec.imports[g_lastImport].name.c_str());
  }
  sigaction(s, &g_old[s], nullptr);  // run it again so that Android writes its own report
}
static std::string opt(int c, char** v, const char* k, const char* d = "") {
  std::string p = std::string(k) + "=";
  for (int i = 1; i < c; i++) if (!strncmp(v[i], p.c_str(), p.size())) return v[i] + p.size();
  return d;
}
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeSetLayout(JNIEnv*, jclass, jboolean n) { cfg.nintendoLayout = n; }
// A runtime mod's toast(): a short Android message on the game screen (GameActivity.showModToast).
void host_toast(const char* text) {
  if (!text || !*text) return;
  JNIEnv* env = (JNIEnv*)SDL_AndroidGetJNIEnv();  // SDL 2 declares it as void*
  if (!env) return;
  jclass c = env->FindClass("com/amee/rf4s/GameActivity");
  if (!c) { env->ExceptionClear(); return; }
  jmethodID m = env->GetStaticMethodID(c, "showModToast", "(Ljava/lang/String;)V");
  if (!m) { env->ExceptionClear(); env->DeleteLocalRef(c); return; }
  jstring js = env->NewStringUTF(text);
  env->CallStaticVoidMethod(c, m, js);
  if (env->ExceptionCheck()) env->ExceptionClear();
  env->DeleteLocalRef(js); env->DeleteLocalRef(c);
}
extern std::atomic<u32> g_touchButtons; extern std::atomic<int> g_touchAxis[6];
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeTouch(JNIEnv*, jclass, jint b, jint lx, jint ly, jint rx, jint ry, jint lt, jint rt) {
  g_touchButtons = (u32)b; int a[6] = {lx, ly, rx, ry, lt, rt}; for (int i = 0; i < 6; i++) g_touchAxis[i] = a[i];
}
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativePauseGame(JNIEnv*, jclass, jboolean p) { g_paused = p; }
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeSetRenderScale(JNIEnv*, jclass, jint pct) { esSetRenderScale(pct); }
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeSetFpsLimit(JNIEnv*, jclass, jint fps) {
  int lim = (fps == 15 || fps == 30 || fps == 45) ? fps : 0;  // 0 = Auto
  int old = g_fpsLimit.exchange(lim);
  if (old != lim) { if (lim == 0) rlog("perf: fps limit auto"); else rlog("perf: fps limit %d", lim); }
  g_fpsGen.fetch_add(1);  // host_frame switches over on its next tick
}
extern "C" JNIEXPORT jint JNICALL Java_com_amee_rf4s_GameActivity_nativeEffectiveScale(JNIEnv*, jclass) { return esEffectiveScale(); }
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeAppState(JNIEnv*, jclass, jint s) { g_appState = s; }
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeOnBackground(JNIEnv*, jclass) { sqfs::trim(); esTrimTextureCache(); }
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_Cheats_nativeSet(JNIEnv*, jclass, jint id, jint v) { cheat_set(id, v); }
extern "C" JNIEXPORT jint JNICALL Java_com_amee_rf4s_Cheats_nativeGet(JNIEnv*, jclass, jint id) { return cheat_get(id); }
// second screen
extern std::atomic<bool> g_compOn; std::string comp_state(); int comp_seq(); bool comp_picture(const std::string&, int&, int&, std::vector<u8>&);
extern std::atomic<bool> g_escape;
extern "C" JNIEXPORT void JNICALL Java_com_amee_rf4s_GameActivity_nativeEscape(JNIEnv*, jclass) { g_escape = true; }
extern "C" JNIEXPORT jstring JNICALL Java_com_amee_rf4s_GameActivity_nativeState(JNIEnv* e, jclass, jboolean on) { g_compOn = on; return e->NewStringUTF(comp_state().c_str()); }
extern "C" JNIEXPORT jint JNICALL Java_com_amee_rf4s_GameActivity_nativeStateSeq(JNIEnv*, jclass) { return comp_seq(); }
bool comp_art(const std::string& name, bool trim, int times, std::vector<int>& out);
extern "C" JNIEXPORT jintArray JNICALL Java_com_amee_rf4s_GameActivity_nativePicture(JNIEnv* e, jclass, jstring n, jboolean trim, jint times) {  // see comp_art
  const char* c = e->GetStringUTFChars(n, nullptr); std::string s = c; e->ReleaseStringUTFChars(n, c);
  std::vector<int> o; if (!comp_art(s, trim, times, o)) return nullptr;
  jintArray a = e->NewIntArray((jsize)o.size()); if (a) e->SetIntArrayRegion(a, 0, (jsize)o.size(), o.data());
  return a;
}
extern "C" JNIEXPORT jfloat JNICALL Java_com_amee_rf4s_GameActivity_nativeFps(JNIEnv*, jclass) { return g_fps; }

extern "C" __attribute__((visibility("default"))) int SDL_main(int c, char** v) {
  g_startTime = now();
  std::string log = opt(c, v, "log");
  if (!log.empty()) { std::string old = log + ".old"; rename(log.c_str(), old.c_str()); if (!freopen(log.c_str(), "a", stderr)) __android_log_print(ANDROID_LOG_WARN, "rf4s", "no log file"); }  // append: Java writes lines too, offsets must not clash
  for (int s : {SIGSEGV, SIGBUS, SIGILL, SIGTRAP, SIGFPE}) { struct sigaction a{}; a.sa_sigaction = onSignal; a.sa_flags = SA_SIGINFO | SA_ONSTACK; sigaction(s, &a, &g_old[s]); }
  cfg.gameDir = opt(c, v, "game"); cfg.saveDir = opt(c, v, "save"); cfg.nintendoLayout = opt(c, v, "layout") == "nintendo"; cfg.trace = opt(c, v, "trace") == "1";
  cfg.codeTrace = opt(c, v, "codetrace");  // diagnostic: code-trace file path (empty = off)
  cfg.rtMods = opt(c, v, "rtmods");        // runtime mod rules file (empty = no runtime mod)
  cfg.plugins = opt(c, v, "plugins");      // trusted native plugin list file (empty = none)
  cfg.modSettings = opt(c, v, "modsettings");  // mod settings ("<key> <value>" lines, for the setting() builtin)
  cfg.modSaves = opt(c, v, "modsaves");    // folder with one save data file per mod (files/mod_saves)
  cfg.textPatch = opt(c, v, "textpatch");  // per-ID text patch file (mods' rf4s-text.txt)
  cfg.suppressDevMenu = opt(c, v, "nodevmenu") == "1";  // hide the game's developer test menus (setting: debug menu)
  g_es = true;
  // the game folder may also be a SquashFS image (.sqsh); loose overlay files (the mod) stay on top of it
  {
    std::string verr;
    if (!vfs_init(cfg.gameDir, opt(c, v, "overlay"), verr)) { SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, "Rune Factory 4 Special", verr.c_str(), nullptr); return 1; }
  }
  double t = now();
  std::string err;
  if (!g_rec.load({cfg.gameDir + "/RF4S.exe", cfg.gameDir + "/emotedriver.dll"}, err)) { SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, "Rune Factory 4 Special", err.c_str(), nullptr); return 1; }
  {  // code mods: patches to the game's machine code, from the enabled code mods (before the translation reads it)
    std::string pf = opt(c, v, "patches");
    if (!pf.empty()) recomp_patches(g_rec, pf);
  }
  cheat_hooks(g_rec);
  {  // plugin code hooks (manifest "rvas") must be known before the translation
    std::string pi = opt(c, v, "plugins");
    if (!pi.empty()) rtplugin_preload(g_rec, pi.c_str());
  }
  rtmods_preload(g_rec, cfg.rtMods.c_str());  // runtime mod script code hooks must be known before the translation
  g_rec.translate();
  rlog("translated %zu instructions in %.1f s", g_rec.st.insns, now() - t);
  galloc(16);
  cheat_start(opt(c, v, "cheats").c_str());
  if (!rt_start(g_rec, err)) { rlog("%s", err.c_str()); SDL_ShowSimpleMessageBox(SDL_MESSAGEBOX_ERROR, "Rune Factory 4 Special", err.c_str(), nullptr); return 1; }
  rt_exit(0);
}
void host_watch(u64, u64) {}  // PC test host only
