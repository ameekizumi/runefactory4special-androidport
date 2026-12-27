// SDL2 and OpenGL, forwarded to the host versions.
#include "rt.h"
void* glProc(const char*); extern bool g_es;
#include <SDL.h>
#include <atomic>
#include <map>
#include <time.h>

#include <memory>
#include <mutex>
#include <vector>
#include <algorithm>
#include <mutex>
#include <vector>
int g_frames = 0;
void host_frame(SDL_Window* w);  // called before each buffer swap
#ifdef _WIN32
#define GLAPI_ __stdcall
#else
#define GLAPI_
#endif
bool g_glTrace = false; int g_traceFrame = -1;
#ifdef _WIN32
// PC test (RT_GLCHECK): finds draws that only work by luck, which a phone's driver answers with a crash
static void glCheck(const char* n, u64 a0, u64 a1, u64 a2, u64 a3) {
  auto gi = (void(GLAPI_*)(u32, int*))glProc("glGetIntegerv"); auto gii = (void(GLAPI_*)(u32, u32, int*))glProc("glGetIntegeri_v");
  auto gv = (void(GLAPI_*)(u32, u32, int*))glProc("glGetVertexAttribiv"); auto gp = (void(GLAPI_*)(u32, u32, void**))glProc("glGetVertexAttribPointerv");
  auto bb = (void(GLAPI_*)(u32, u32))glProc("glBindBuffer"); auto bp = (void(GLAPI_*)(u32, u32, int*))glProc("glGetBufferParameteriv");
  auto isb = (u8(GLAPI_*)(u32))glProc("glIsBuffer"); auto ub = (void(GLAPI_*)(u32, u32, u32, int*))glProc("glGetActiveUniformBlockiv"); auto pi = (void(GLAPI_*)(u32, u32, int*))glProc("glGetProgramiv");
  auto mr = (void*(GLAPI_*)(u32, i64, i64, u32))glProc("glMapBufferRange"); auto um = (u8(GLAPI_*)(u32))glProc("glUnmapBuffer");
  static std::map<std::string, int> seen;
  auto say = [&](const std::string& s) { if (seen[s]++ == 0) rlog("GLCHECK frame %d %s: %s", g_frames, n, s.c_str()); };
  int prog = 0, vao = 0, oldA = 0, oldU = 0; gi(0x8B8D, &prog); gi(0x85B5, &vao); gi(0x8894, &oldA); gi(0x8A28, &oldU);
  if (!prog) { say("no program"); return; }
  bool el = strstr(n, "Elements") != nullptr; u32 top = 0, count = (u32)(el ? a1 : a2);
  if (el) {
    int eb = 0, sz = 0; gi(0x8895, &eb); u32 type = (u32)a2; int w = type == 0x1401 ? 1 : type == 0x1403 ? 2 : 4; u64 off = a3;
    if (!eb) { say("indices are not in a buffer"); if (off < 0x10000) return; }
    else {
      bp(0x8893, 0x8764, &sz);
      if (off + (u64)count * w > (u64)sz) { char b[160]; snprintf(b, 160, "indices reach %llu of %d, buffer %d", (unsigned long long)(off + (u64)count * w), sz, eb); say(b); return; }
      if (count) { if (u8* p = (u8*)mr(0x8893, off, (i64)count * w, 1)) { for (u32 i = 0; i < count; i++) top = std::max(top, w == 1 ? p[i] : w == 2 ? ((u16*)p)[i] : ((u32*)p)[i]); um(0x8893); } else say("indices cannot be read"); }
    }
  } else top = (u32)a1 + count - 1;
  for (int i = 0; i < 16; i++) {
    int en = 0, buf = 0, st = 0, sz = 0, ty = 0, len = 0; void* o = nullptr; gv(i, 0x8622, &en); if (!en) continue;
    gv(i, 0x889F, &buf); gv(i, 0x8624, &st); gv(i, 0x8623, &sz); gv(i, 0x8625, &ty); gp(i, 0x8645, &o); char b[200];
    if (!buf || !isb(buf)) { snprintf(b, 200, "attribute %d without a live buffer (%d), program %d, pointer %s", i, buf, prog, (u64)o < 0x10000 ? "small" : "memory"); say(b); continue; }
    bb(0x8892, buf); bp(0x8892, 0x8764, &len); int e = sz * (ty == 0x1400 || ty == 0x1401 ? 1 : ty == 0x1402 || ty == 0x1403 || ty == 0x140B ? 2 : 4); if (!st) st = e;
    if (count && (u64)o + (u64)top * st + e > (u64)len) { snprintf(b, 200, "attribute %d needs %llu of %d, program %d", i, (unsigned long long)((u64)o + (u64)top * st + e), len, prog); say(b); }
  }
  bb(0x8892, oldA);
  int nb = 0; pi(prog, 0x8A36, &nb);
  for (int i = 0; i < nb; i++) {
    int bind = 0, need = 0, buf = 0, len = 0; ub(prog, i, 0x8A3F, &bind); ub(prog, i, 0x8A40, &need); gii(0x8A28, bind, &buf); char b[160];
    if (!buf || !isb(buf)) { snprintf(b, 160, "uniform block %d of program %d without a live buffer (%d)", i, prog, buf); say(b); continue; }
    bb(0x8A11, buf); bp(0x8A11, 0x8764, &len); if (len < need) { snprintf(b, 160, "uniform block %d of program %d needs %d of %d", i, prog, need, len); say(b); }
  }
  bb(0x8A11, oldU);
}
#endif
static void glTrace(const char* n, u64 a, u64 b, u64 c, u64 d, u64 r) {
  static u32 (GLAPI_* ge)() = nullptr;
  if (!strcmp(n, "glGetError")) return;
  if (!ge) ge = (u32(GLAPI_*)())glProc("glGetError");
  u32 e = ge();
  static int errs = 0;
  if (e && errs++ < 40) rlog("GL error %x in %s(%llx, %llx, %llx, %llx)", e, n, a, b, c, d);
  if (getenv("RT_DRAWS") && !strncmp(n, "glDraw", 6) && g_frames % 20 == 0) {
    auto gi = (void(GLAPI_*)(u32, int*))glProc("glGetIntegerv");
    auto gv = (void(GLAPI_*)(u32, u32, int*))glProc("glGetVertexAttribiv");
    auto bb = (void(GLAPI_*)(u32, u32))glProc("glBindBuffer");
    auto gb = (void(GLAPI_*)(u32, i64, i64, void*))glProc("glGetBufferSubData");
    int prog, tex, fb, old, buf = 0, en = 0, dt, df; gi(0x8B8D, &prog); gi(0x8069, &tex); gi(0x8CA6, &fb); gi(0x8894, &old); gi(0xB74, &df); dt = ((u8(GLAPI_*)(u32))glProc("glIsEnabled"))(0xB71);
    int cull = ((u8(GLAPI_*)(u32))glProc("glIsEnabled"))(0xB44);
    float f[4] = {}, cd = 0; ((void(GLAPI_*)(u32, float*))glProc("glGetFloatv"))(0xB73, &cd);
    gv(2, 0x8622, &en); gv(2, 0x889F, &buf); if (en && buf) { bb(0x8892, buf); gb(0x8892, 0, 16, f); bb(0x8892, old); }
    rlog("draw f%d %s n %d fb %d prog %d tex %d depth %d func %x clear %g cull %d colour %g %g %g %g", g_frames, n, (int)b, fb, prog, tex, dt, df, cd, cull, f[0], f[1], f[2], f[3]);
  }
  if (g_frames == g_traceFrame && !strncmp(n, "glDrawE", 7)) {
    auto gi = (void(GLAPI_*)(u32, int*))glProc("glGetIntegerv");
    auto gii = (void(GLAPI_*)(u32, u32, int*))glProc("glGetIntegeri_v");
    auto gv = (void(GLAPI_*)(u32, u32, int*))glProc("glGetVertexAttribiv");
    auto gp = (void(GLAPI_*)(u32, u32, void**))glProc("glGetVertexAttribPointerv");
    auto bb = (void(GLAPI_*)(u32, u32))glProc("glBindBuffer");
    auto gb = (void(GLAPI_*)(u32, i64, i64, void*))glProc("glGetBufferSubData");
    int old; gi(0x8894, &old);
    for (int i = 0; i < 6; i++) {
      int en = 0, buf = 0, st = 0, sz = 0; void* o = 0;
      gv(i, 0x8622, &en); gv(i, 0x889F, &buf); gv(i, 0x8624, &st); gv(i, 0x8623, &sz); gp(i, 0x8645, &o);
      if (!en || !buf) continue;
      bb(0x8892, buf);
      std::string t;
      for (int k = 0; k < 4; k++) { float f[4] = {}; gb(0x8892, (u64)o + k * (st ? st : 4 * sz), 4 * sz, f); char b[100]; snprintf(b, 100, "(%g %g %g %g) ", f[0], f[1], f[2], f[3]); t += b; }
      rlog("   attr %d buf %d stride %d size %d: %s", i, buf, st, sz, t.c_str());
    }
    bb(0x8892, old); gi(0x8A28, &old);
    for (int i = 0; i < 4; i++) { int u = 0; gii(0x8A28, i, &u); if (!u) continue; bb(0x8A11, u); float f[48] = {}; gb(0x8A11, 0, 160, f); std::string t; for (float x : f) { char b[32]; snprintf(b, 32, "%g ", x); t += b; } rlog("   ubo %d buf %d: %s", i, u, t.c_str()); }
    bb(0x8A11, old);
  }
  if (g_frames == g_traceFrame) rlog("gl %s(%llx, %llx, %llx, %llx) = %llx", n, a, b, c, d, r);
  if (!strcmp(n, "glShaderSource") ) { const char* s = *(const char**)c; rlog("--- shader %llu\n%s", a, s); }
  if (!strcmp(n, "glCompileShader") || !strcmp(n, "glLinkProgram")) {
    char l[4096] = ""; int k = 0;
    ((void(GLAPI_*)(u32, int, int*, char*))glProc(n[2] == 'C' ? "glGetShaderInfoLog" : "glGetProgramInfoLog"))((u32)a, 4096, &k, l);
    if (k) rlog("%s(%llu): %s", n, a, l);
  }
}
static int g_mapLog; static u32 boundBuffer(u32 t);
// Draw calls and clears are dropped on a frameskip tick (automatic performance): the game logic still runs at its full
// rate, so the game speed stays normal while the screen is updated 30 times a second.
static bool skipDrawCall(const std::string& real) {
  if (!g_skipRender.load(std::memory_order_relaxed)) return false;
  // Only the picture for the screen is dropped. Draws into the game's own framebuffers (text/glyph atlases, render
  // targets, cached UI canvases) must always go through: dropping them lost glyphs and left dialogs nearly empty.
  if (!esOnDefaultFramebuffer()) return false;
  return real == "glDrawArrays" || real == "glDrawElements" || real == "glDrawRangeElements" || real == "glDrawArraysInstanced" || real == "glDrawElementsInstanced" || real == "glClear";
}
template <class R, class... A> static void glf(const char* n, R (*)(A...)) {
  for (int k = 0; k < 2; k++) {
    std::string real = std::string("gl") + n, key = k ? std::string("__glew") + n : real;
    R (*p)(A...) = nullptr;
    shims()[key] = [real, p](Ctx* c) mutable {
      if (!p) p = (R(*)(A...))glProc(real.c_str());
      if (!p) fatal("graphics driver has no %s", real.c_str());
      if (skipDrawCall(real)) { c->gpr[0] = 0; return; }  // frameskip tick: the draw is not sent to the GPU
      u64 a0 = c->gpr[1], a1 = c->gpr[2], a2 = c->gpr[8], a3 = c->gpr[9];
      if (g_glTrace && (strstr(real.c_str(), "TexImage2D") || strstr(real.c_str(), "BufferSubData") || strstr(real.c_str(), "BufferData"))) {
        u64* s = (u64*)(c->gpr[4] + 8);
        u8* d = (u8*)(real == "glCompressedTexImage2D" ? s[7] : real == "glTexImage2D" ? s[8] : real == "glBufferData" ? a2 : a3);
        if (!strstr(real.c_str(), "Tex")) { u32 tt = (u32)a0; u32 b = boundBuffer(tt); float* f = (float*)d; if (b == 8 && g_mapLog++ < 400) { extern void host_watch(u64, u64); static bool once; if (!once && getenv("RT_WATCHV")) { once = true; host_watch(0x200000000, 0x60000000); } rlog("buf8 frame %d %s tgt %x a1 %llx a2 %llx a3 %llx ret %llx", g_frames, real.c_str(), tt, a1, a2, a3, *(u64*)c->gpr[4]); if (d) rlog("   %g %g %g %g | %g %g %g %g | %g %g %g %g | %g %g %g %g | %g %g %g %g", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], f[13], f[14], f[15], f[16], f[17], f[18], f[19]); } if (g_frames == g_traceFrame) { float* f = (float*)d; if (f) rlog("   data %g %g %g %g | %g %g %g %g | %g %g %g %g | %g %g %g %g", f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9], f[10], f[11], f[12], f[13], f[14], f[15]); } }
        else { i64 sum = 0; if (d) for (int i = 0; i < 4096; i++) sum += d[i]; rlog("upload frame %d %s level %d fmt %llx %dx%d extra %x %x %x data %p sum %lld", g_frames, real.c_str(), (int)a1, a2 & 0xffffffff, (int)a3, (int)s[4], (int)s[5], (int)s[6], (int)s[7], d, sum); }
      }
#ifdef _WIN32
      static const bool check = getenv("RT_GLCHECK") && real.rfind("glDraw", 0) == 0;
      if (check) glCheck(real.c_str(), a0, a1, a2, a3);
#endif
      callShim(c, p, std::index_sequence_for<A...>{});
      if (g_glTrace && real == "glUniform4f") { float* f[4]; for (int i = 0; i < 4; i++) f[i] = (float*)c->xmm[i]; if (g_frames == g_traceFrame) rlog("   4f %g %g %g", *f[1], *f[2], *f[3]); }
      if (g_glTrace && real == "glClearColor" && g_frames == g_traceFrame) rlog("   clear %g %g %g %g", *(float*)c->xmm[0], *(float*)c->xmm[1], *(float*)c->xmm[2], *(float*)c->xmm[3]);
      if (g_glTrace) glTrace(real.c_str(), a0, a1, a2, a3, c->gpr[0]);
    };
  }
}
typedef void* P; typedef int I; typedef u32 U; typedef float F;
#define GL(n, r, ...) glf(#n, (r(*)(__VA_ARGS__)) nullptr)
static void* proc(const char* n) { void* p = glProc(n); if (!p) fatal("graphics driver has no %s", n); return p; }
#define CALL(r, n, types) ((r(*) types)proc(n))
struct MapRec { void* shadow; size_t n; };
static std::map<u32, MapRec> g_maps;
static std::map<u32, U> g_bufUsage;  // glBufferData usage per buffer, so an unmap can give the buffer fresh storage
static u32 boundBuffer(u32 t) {
  int b = 0;
  ((void(*)(u32, int*))glProc("glGetIntegerv"))(t == 0x8892 ? 0x8894 : t == 0x8893 ? 0x8895 : t == 0x8A11 ? 0x8A28 : t == 0x88EB ? 0x88ED : t == 0x88EC ? 0x88EF : t == 0x8F36 ? 0x8F36 : 0x8F37, &b);
  return b;
}

void pads_init(); void pads_update(); bool pads_event(const SDL_Event&);
static u32 windowFlags(u32 f) {
#ifdef __ANDROID__
  return f | SDL_WINDOW_FULLSCREEN_DESKTOP;
#else
  return (f | SDL_WINDOW_HIDDEN) & ~(u32)(SDL_WINDOW_SHOWN | SDL_WINDOW_FULLSCREEN_DESKTOP);  // the PC test host never takes over the screen
#endif
}
// The game opens several sound devices at once; Android (and the test driver) allow one. Each device the game
// opens is virtual and is mixed into a single real one.
struct VDev { u64 fn, user; SDL_AudioSpec want; u8* buf; SDL_AudioStream* st; bool paused = true, closed = false; std::mutex m; };
static std::mutex g_audM;
static std::vector<std::shared_ptr<VDev>> g_aud;
#ifdef __ANDROID__
static constexpr bool kFixedScreen = true;
#else
static constexpr bool kFixedScreen = false;
#endif
void esTexTest();
std::atomic<bool> g_paused{false};  // the launcher menu is open
void* g_glCtx = nullptr;  // the GL context of the game window; SDL hands it back and forth across background pauses
SDL_Window* g_sdlWindow = nullptr;  // the window of the game (host_android.cpp binds the context to it again after a pause)
static std::atomic<long long> g_audPerfTotal{0}, g_audPerfMax{0}, g_audPerfN{0};
static long long perfNs() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (long long)t.tv_sec * 1000000000ll + t.tv_nsec; }
/** Perf report: how long the audio callback took since the last report. Resets the counters. */
void audio_perf_take(long* n, double* avg_ms, double* max_ms) {
  long cnt = (long)g_audPerfN.exchange(0);
  long long tot = g_audPerfTotal.exchange(0), mx = g_audPerfMax.exchange(0);
  if (n) *n = cnt;
  if (avg_ms) *avg_ms = cnt ? (double)tot / cnt / 1e6 : 0;
  if (max_ms) *max_ms = (double)mx / 1e6;
}
static void audioMix(void*, Uint8* out, int n) {
  memset(out, 0, n);
  if (g_paused) return;
  long long t0 = perfNs();
  static std::vector<std::shared_ptr<VDev>> l;  // reused: no allocation per audio buffer
  l.clear();
  { std::lock_guard<std::mutex> k(g_audM); if (g_aud.empty()) return; l.assign(g_aud.begin(), g_aud.end()); }
  static std::vector<float> tmp; tmp.resize(n / 4);
  for (auto& d : l) {
    if (!d) continue;
    std::lock_guard<std::mutex> k(d->m);
    if (d->paused || d->closed) continue;
    for (int i = 0; SDL_AudioStreamAvailable(d->st) < n && i < 64; i++) {
      memset(d->buf, 0, d->want.size);
      guest_call(d->fn, {d->user, (u64)d->buf, (u64)d->want.size});
      SDL_AudioStreamPut(d->st, d->buf, d->want.size);
    }
    int got = SDL_AudioStreamGet(d->st, tmp.data(), n);
    for (int i = 0; i < got / 4; i++) ((float*)out)[i] += tmp[i];
  }
  for (int i = 0; i < n / 4; i++) ((float*)out)[i] = std::clamp(((float*)out)[i], -1.f, 1.f);
  long long dur = perfNs() - t0;
  g_audPerfTotal.fetch_add(dur, std::memory_order_relaxed);
  g_audPerfN.fetch_add(1, std::memory_order_relaxed);
  long long o = g_audPerfMax.load(std::memory_order_relaxed);
  while (dur > o && !g_audPerfMax.compare_exchange_weak(o, dur, std::memory_order_relaxed)) { }
}
static std::shared_ptr<VDev> vdev(u32 id) { std::lock_guard<std::mutex> k(g_audM); return id >= 2 && id - 2 < g_aud.size() ? g_aud[id - 2] : nullptr; }

void reg_gfx() {
  DEF("glewInit", []() { return 0; });
  DEF("glewGetErrorString", [](u32) { return gstr("error"); });
  GL(ClearDepth, void, double); GL(GetIntegerv, void, U, P); GL(TexParameteri, void, U, U, I); GL(BlendFunc, void, U, U); GL(ClearColor, void, F, F, F, F);
  GL(ColorMask, void, u8, u8, u8, u8); GL(Clear, void, U); GL(DrawArrays, void, U, I, I); GL(CullFace, void, U); GL(DepthFunc, void, U); GL(DepthMask, void, u8);
  GL(Disable, void, U); GL(Enable, void, U); GL(BindTexture, void, U, U); GL(DrawElements, void, U, I, U, P); GL(LineWidth, void, F); GL(Scissor, void, I, I, I, I);
  GL(StencilFunc, void, U, I, U); GL(StencilOp, void, U, U, U); GL(Viewport, void, I, I, I, I); GL(GetTexImage, void, U, I, U, U, P); GL(DeleteTextures, void, I, P);
  GL(GenTextures, void, I, P); GL(PixelStorei, void, U, I); GL(TexImage2D, void, U, I, I, I, I, I, U, U, P); GL(TexParameterf, void, U, U, F); GL(ClearStencil, void, I);
  GL(IsEnabled, u8, U); GL(GetError, U); GL(CopyTexImage2D, void, U, I, U, I, I, I, I, I); GL(StencilMask, void, U);
  GL(BufferSubData, void, U, i64, i64, P); GL(GenerateMipmap, void, U); GL(CompressedTexImage2D, void, U, I, U, I, I, I, I, P); GL(ShaderSource, void, U, I, P, P);
  GL(LinkProgram, void, U); GL(GetShaderInfoLog, void, U, I, P, P); GL(GetProgramInfoLog, void, U, I, P, P); GL(CreateShader, U, U); GL(CreateProgram, U);
  GL(CompileShader, void, U); GL(BindAttribLocation, void, U, U, P); GL(AttachShader, void, U, U); GL(GenVertexArrays, void, I, P); GL(BindVertexArray, void, U);
  GL(VertexAttribIPointer, void, U, I, U, I, P); GL(VertexAttribPointer, void, U, I, U, u8, I, P); GL(UseProgram, void, U); GL(UniformMatrix4fv, void, I, I, u8, P);
  GL(UniformMatrix3fv, void, I, I, u8, P); GL(Uniform4f, void, I, F, F, F, F); GL(Uniform3f, void, I, F, F, F); GL(Uniform2f, void, I, F, F); GL(Uniform1i, void, I, I); GL(Uniform1f, void, I, F);
  GL(GetUniformLocation, I, U, P); GL(EnableVertexAttribArray, void, U); GL(DisableVertexAttribArray, void, U); GL(BlendEquation, void, U);
  GL(UniformBlockBinding, void, U, U, U); GL(BindBufferBase, void, U, U, U); GL(GenBuffers, void, I, P); GL(BindBuffer, void, U, U);
  GL(GenFramebuffers, void, I, P); GL(FramebufferTexture2D, void, U, U, U, U, I); GL(DeleteRenderbuffers, void, I, P); GL(DeleteFramebuffers, void, I, P); GL(CheckFramebufferStatus, U, U);
  GL(BindFramebuffer, void, U, U); GL(GetUniformBlockIndex, U, U, P); GL(ActiveTexture, void, U); GL(GetProgramiv, void, U, U, P); GL(BindFragDataLocation, void, U, U, P); GL(DeleteShader, void, U);
  GL(GetRenderbufferParameteriv, void, U, U, P); GL(BindRenderbuffer, void, U, U); GL(GetShaderiv, void, U, U, P); GL(GetAttachedShaders, void, U, I, P, P); GL(DeleteProgram, void, U);
  GL(DeleteVertexArrays, void, I, P); GL(GetAttribLocation, I, U, P); GL(Uniform4fv, void, I, I, P); GL(BlendEquationSeparate, void, U, U); GL(BlendFuncSeparate, void, U, U, U, U); GL(GenRenderbuffers, void, I, P);
  DEF("glGetString", [](U n) { const char* s = CALL(const char*, "glGetString", (U))(n); rlog("glGetString %x = %s", n, s ? s : "(null)"); return gstr(s); });
  DEF("__glewGetStringi", [](U n, U i) { return gstr(CALL(const char*, "glGetStringi", (U, U))(n, i)); });
  // Mapped buffers are driver memory; hand out a shadow copy so that this also works on GLES and in the PC test host
  // Keyed by buffer, not by target: several buffers can be mapped at once through the same target.
  // Giving a mapped buffer new storage ends its mapping (the game uploads its indices this way), so the copy must be dropped.
  DEF("__glewBufferData", [](U t, i64 n, P d, U u) {
    u32 b = boundBuffer(t); auto it = g_maps.find(b);
    if (it != g_maps.end()) { gfree(it->second.shadow); g_maps.erase(it); }
    g_bufUsage[b] = u;
    CALL(void, "glBufferData", (U, i64, P, U))(t, n, d, u);
  });
  extern void esForgetDeletedBuffers(I n, const U* names);
  DEF("__glewDeleteBuffers", [](I n, U* b) {
    esForgetDeletedBuffers(n, b);
    for (int i = 0; i < n; i++) { auto it = g_maps.find(b[i]); if (it != g_maps.end()) { gfree(it->second.shadow); g_maps.erase(it); } g_bufUsage.erase(b[i]); }
    CALL(void, "glDeleteBuffers", (I, U*))(n, b);
  });
  DEF("__glewMapBuffer", [](U t, U) -> void* {
    int n = 0; U b = boundBuffer(t);
    CALL(void, "glGetBufferParameteriv", (U, U, int*))(t, 0x8764, &n);
    if (g_maps.count(b)) rlog("glMapBuffer: buffer %u mapped twice", b);
    MapRec r{galloc(n), (size_t)n};
    CALL(void, "glGetBufferSubData", (U, i64, i64, void*))(t, 0, n, r.shadow);
    g_maps[b] = r;
    if (g_glTrace && g_mapLog++ < 400) rlog("map frame %d target %x buffer %u size %d -> %p", g_frames, t, b, n, r.shadow);
    if (getenv("RT_WATCHM")) { extern void host_watch(u64, u64); host_watch((u64)r.shadow, n); u64 rsp = self()->ctx->gpr[4]; std::string st; int k = 0; for (u64 p = rsp; k < 12 && p < rsp + 4096; p += 8) { u64 q = *(u64*)p - Recomp::BASE; if (q > 0x1000 && q < 0x440000 && (((u8*)Recomp::BASE)[q - 5] == 0xE8 || ((u8*)Recomp::BASE)[q - 2] == 0xFF || ((u8*)Recomp::BASE)[q - 3] == 0xFF)) { char b[32]; snprintf(b, 32, " %llx", (unsigned long long)q); st += b; k++; } } rlog("map stack%s", st.c_str()); }
    return r.shadow;
  });
  DEF("__glewUnmapBuffer", [](U t) -> u8 {
    U b = boundBuffer(t); auto it = g_maps.find(b);
    if (it == g_maps.end()) return 0;
    MapRec r = it->second; float* f = (float*)r.shadow;
    if (g_glTrace && g_mapLog++ < 400) rlog("unmap frame %d target %x buffer %u: %g %g %g %g | %g %g %g %g", g_frames, t, b, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]);
    // re-specifying the storage (like orphaning) instead of writing into it: the driver need not wait for the GPU to
    // finish reading the old contents, and this is the whole mapped buffer anyway
    auto u = g_bufUsage.find(b);
    if (u != g_bufUsage.end()) CALL(void, "glBufferData", (U, i64, P, U))(t, (i64)r.n, r.shadow, u->second);
    else CALL(void, "glBufferSubData", (U, i64, i64, void*))(t, 0, r.n, r.shadow);
    gfree(r.shadow); g_maps.erase(it); return 1;
  });

#define S(n) def(#n, (decltype(&n))&n)
  DEF("SDL_Init", [](u32 f) { int r = SDL_Init(f); pads_init(); return r; }); DEF("SDL_InitSubSystem", [](u32 f) { int r = SDL_InitSubSystem(f); pads_init(); return r; }); S(SDL_WasInit); S(SDL_Quit); S(SDL_GetVersion); S(SDL_Delay); S(SDL_EventState); S(SDL_PushEvent); DEF("SDL_PumpEvents", []() { pads_update(); SDL_PumpEvents(); });
  S(SDL_ShowCursor); S(SDL_FreeCursor); S(SDL_SetCursor); S(SDL_CreateSystemCursor); S(SDL_GetGlobalMouseState); S(SDL_GetMouseState); S(SDL_SetTextInputRect); S(SDL_StopTextInput); S(SDL_StartTextInput);
  DEF("SDL_GL_SetAttribute", [](int a, int v) -> int { return g_es ? 0 : SDL_GL_SetAttribute((SDL_GLattr)a, v); });
  S(SDL_GL_DeleteContext); DEF("SDL_GL_SetSwapInterval", [](int i) { return SDL_GL_SetSwapInterval(getenv("RT_VT") ? 0 : i); }); S(SDL_GL_GetDrawableSize); S(SDL_DestroyWindow); S(SDL_SetWindowTitle); S(SDL_SetWindowIcon);
  S(SDL_GetWindowSize); S(SDL_GetWindowPosition); S(SDL_GetWindowDisplayIndex); S(SDL_GetDisplayDPI); S(SDL_FreeSurface); S(SDL_CreateRGBSurfaceFrom);
  S(SDL_JoystickOpen); S(SDL_JoystickInstanceID); S(SDL_JoystickNumAxes); S(SDL_JoystickNumHats); S(SDL_JoystickNumButtons); S(SDL_JoystickGetAxis); S(SDL_JoystickGetHat); S(SDL_JoystickGetButton);
  S(SDL_GameControllerOpen); S(SDL_GameControllerGetButton); S(SDL_GameControllerGetJoystick); S(SDL_GameControllerGetAxis); S(SDL_GameControllerAddMapping); S(SDL_HasClipboardText); S(SDL_SetClipboardText);
  S(SDL_HapticOpen); S(SDL_HapticClose); S(SDL_HapticRumbleInit); S(SDL_HapticRumblePlay);
  DEF("SDL_PollEvent", [](SDL_Event* e) -> int {
    pads_update();
    for (;;) {
      SDL_Event t;
      if (!SDL_PollEvent(e ? &t : nullptr)) return 0;
      if (!e) return 1;
      if (!pads_event(t)) continue;
      if (t.type == SDL_SYSWMEVENT) continue;  // raw window messages point at host structures
      if (t.type == SDL_DROPFILE || t.type == SDL_DROPTEXT) { SDL_free(t.drop.file); continue; }
      *e = t;
      return 1;
    }
  });
  DEF("SDL_SetHint", [](const char* n, const char* v) -> int { return SDL_SetHint(n, v); });
  DEF("SDL_GetError", []() { return gstr(SDL_GetError()); });
  DEF("SDL_JoystickName", [](SDL_Joystick* j) { return gstr(SDL_JoystickName(j)); });
  DEF("SDL_GameControllerName", [](SDL_GameController* j) { return gstr(SDL_GameControllerName(j)); });
  DEF("SDL_GetClipboardText", []() { char* s = SDL_GetClipboardText(); const char* g = gstr(s); SDL_free(s); return g; });
  DEF("SDL_GameControllerMapping", [](SDL_GameController* g) { char* s = SDL_GameControllerMapping(g); const char* r = gstr(s); SDL_free(s); return r; });
  // 16 byte structures travel by hidden pointer in the Windows calling convention
  DEF("SDL_JoystickGetGUID", [](SDL_JoystickGUID* out, SDL_Joystick* j) { *out = SDL_JoystickGetGUID(j); return out; });
  DEF("SDL_JoystickGetGUIDFromString", [](SDL_JoystickGUID* out, const char* s) { *out = SDL_JoystickGetGUIDFromString(s); return out; });
  DEF("SDL_JoystickGetGUIDString", [](SDL_JoystickGUID* g, char* b, int n) { SDL_JoystickGetGUIDString(*g, b, n); });
  DEF("SDL_GameControllerMappingForGUID", [](SDL_JoystickGUID* g) { char* s = SDL_GameControllerMappingForGUID(*g); const char* r = gstr(s); SDL_free(s); return r; });
  DEF("SDL_CreateWindow", [](const char* t, int x, int y, int w, int h, u32 f) {
    rlog("SDL_CreateWindow '%s' %dx%d flags %x", t, w, h, f);
    f = windowFlags(f);
    if (const char* z = getenv("RT_SIZE")) sscanf(z, "%dx%d", &w, &h);  // PC test: a fixed screen like a phone's
    if (g_es) {
      SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES); SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3); SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 2);
      SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 24); SDL_GL_SetAttribute(SDL_GL_STENCIL_SIZE, 8); SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
    }
    SDL_Window* r = SDL_CreateWindow(t, x, y, w, h, f);
    if (!r) rlog("  failed: %s", SDL_GetError());
    else g_sdlWindow = r;
    return r;
  });
  DEF("SDL_GL_CreateContext", [](SDL_Window* w) { void* c = SDL_GL_CreateContext(w); g_glCtx = c; rlog("SDL_GL_CreateContext %p %s", c, c ? "" : SDL_GetError()); return c; });
  DEF("SDL_GL_SwapWindow", [](SDL_Window* w) { g_frames++; if (g_frames == 5 && g_es && getenv("RT_TEXTEST")) esTexTest(); static const bool vt = getenv("RT_VT") != nullptr; if (vt) { if (g_frames == 1) SDL_GL_SetSwapInterval(0); static float au[1600]; audioMix(nullptr, (Uint8*)au, 6400); } host_frame(w);
    // FPS limit with frameskip: a skipped tick already ran the game logic without drawing (its draw calls for the screen
    // were dropped). No present here: hold the 60 Hz pace and let the next ticks draw and present, so the logic keeps 60
    // ticks per second (game speed normal) while the picture follows the chosen limit (15/30/45 fps). The next tick's
    // skip flag comes from an accumulator: 30 -> every 2nd tick, 45 -> 3 of 4, 15 -> 1 of 4.
    static double lastSwap = 0;
    static int skipPhase = 0, lastFps = 60;
    auto monoNow = [] { timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return ts.tv_sec + ts.tv_nsec * 1e-9; };
    bool skipFrame = g_skipRender.load();
    if (skipFrame) {
      double target = lastSwap + 1.0 / 60.0, nowS = monoNow(), wait = target - nowS;
      if (lastSwap > 0 && wait > 0.001) { timespec sl; sl.tv_sec = (time_t)wait; sl.tv_nsec = (long)((wait - sl.tv_sec) * 1e9); nanosleep(&sl, nullptr); }
    } else if (cheat_show()) {
      if (g_es) { int dw = 0, dh = 0; SDL_GL_GetDrawableSize(w, &dw, &dh); esPresentScaled(dw, dh); }
      SDL_GL_SwapWindow(w);
      lastSwap = monoNow();
    }
    int fps = g_fpsCap.load();
    if (fps != lastFps) { lastFps = fps; skipPhase = 0; }
    if (fps >= 60) g_skipRender = false;
    else { skipPhase += fps; if (skipPhase >= 60) { skipPhase -= 60; g_skipRender = false; } else g_skipRender = true; }
  });
#ifdef __ANDROID__
  DEF("SDL_SetWindowFullscreen", [](SDL_Window*, u32) { return 0; });
#else
  DEF("SDL_SetWindowFullscreen", [](SDL_Window*, u32 f) { rlog("SDL_SetWindowFullscreen %x ignored", f); return 0; });
#endif
  DEF("SDL_MaximizeWindow", [](SDL_Window*) {});
  DEF("SDL_SetWindowSize", [](SDL_Window* w, int x, int y) { rlog("SDL_SetWindowSize %d %d", x, y);

    if (!kFixedScreen && !getenv("RT_SIZE")) SDL_SetWindowSize(w, x, y);
    });
  DEF("SDL_SetWindowPosition", [](SDL_Window*, int, int) {});
  DEF("SDL_OpenAudioDevice", [](const char*, int cap, SDL_AudioSpec* want, SDL_AudioSpec* have, int) -> u32 {
    static SDL_AudioDeviceID real = 0;
    if (cap || !want->callback) { rlog("SDL_OpenAudioDevice: unsupported kind (capture %d)", cap); return 0; }
    if (!real) {
      SDL_AudioSpec w{}, h{}; w.freq = 48000; w.format = AUDIO_F32SYS; w.channels = 2; w.samples = 1024; w.callback = audioMix;
      real = SDL_OpenAudioDevice(nullptr, 0, &w, &h, 0);
      rlog("sound output %u %s", real, real ? "" : SDL_GetError());
      if (!real) return 0;
      if (!getenv("RT_VT")) SDL_PauseAudioDevice(real, 0);
    }
    auto d = std::make_shared<VDev>();
    d->fn = (u64)want->callback; d->user = (u64)want->userdata; d->want = *want;
    d->want.silence = 0; d->want.size = SDL_AUDIO_BITSIZE(want->format) / 8 * want->channels * want->samples;
    d->buf = (u8*)galloc(d->want.size);
    d->st = SDL_NewAudioStream(want->format, want->channels, want->freq, AUDIO_F32SYS, 2, 48000);
    if (!d->st) return 0;
    want->size = d->want.size; want->silence = 0;
    if (have) *have = d->want;
    std::lock_guard<std::mutex> k(g_audM);
    g_aud.push_back(d);
    rlog("SDL_OpenAudioDevice %d Hz %d ch fmt %x samples %d -> %u", want->freq, want->channels, want->format, want->samples, (u32)g_aud.size() + 1);
    return (u32)g_aud.size() + 1;
  });
  DEF("SDL_PauseAudioDevice", [](u32 id, int p) { if (auto d = vdev(id)) { std::lock_guard<std::mutex> k(d->m); d->paused = p; } });
  DEF("SDL_CloseAudioDevice", [](u32 id) {
    auto d = vdev(id); if (!d) return;
    { std::lock_guard<std::mutex> k(d->m); d->closed = true; SDL_FreeAudioStream(d->st); d->st = nullptr; gfree(d->buf); }
    std::lock_guard<std::mutex> k(g_audM); g_aud[id - 2] = nullptr;
  });
}
