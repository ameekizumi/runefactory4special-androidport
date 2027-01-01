// OpenGL ES 3.2 backend: the game speaks desktop OpenGL 3.2 core with GLSL 1.50. Everything ES lacks is replaced here;
// all other functions go straight to the driver.
#include "rt.h"
#include <SDL.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <dlfcn.h>
#include <limits>
#include <map>
#include <mutex>
#include <regex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>
#define BCDEC_IMPLEMENTATION
#include "../third_party/bcdec/bcdec.h"
#ifndef GLAPI_
#ifdef _WIN32
#define GLAPI_ __stdcall
#else
#define GLAPI_
#endif
#endif
bool g_es = false;
std::string g_shaderDump;
typedef u32 U; typedef int I;
#define GLP(r, n, types) static r(GLAPI_* p) types = (r(GLAPI_*) types)SDL_GL_GetProcAddress(n)

static std::string esShader(std::string s, bool vertex) {
  std::string o;
  size_t p = 0;
  bool fp64 = false;
  while (p < s.size()) {  // keep every line (so that error messages match), drop the desktop version and extensions
    size_t e = s.find('\n', p); if (e == std::string::npos) e = s.size();
    std::string l = s.substr(p, e - p); size_t f = l.find_first_not_of(" \t");
    if (f != std::string::npos && (l.compare(f, 8, "#version") == 0 || l.compare(f, 10, "#extension") == 0)) { if (l.find("fp64") != std::string::npos) fp64 = true; l = ""; }
    o += l; o += '\n'; p = e + 1;
  }
  // ES does not convert integers to floats by itself; the size of a texture is the one place the game relies on it
  for (p = 0; (p = o.find("textureSize(", p)) != std::string::npos;) {
    size_t e = p + 12; int d = 1;
    while (e < o.size() && d) { if (o[e] == '(') d++; if (o[e] == ')') d--; e++; }
    size_t st = o.find_last_of(";{}", p); st = st == std::string::npos ? 0 : st + 1;
    size_t iv = o.substr(st, p - st).find("ivec");
    if (iv != std::string::npos && o.substr(st, p - st).find('(') == std::string::npos) { o.erase(st + iv, 1); p--; e--; iv = std::string::npos; }  // ivec2 size = textureSize(..) is only used in float maths
    if (iv == std::string::npos) { o.insert(e, ")"); o.insert(p, "vec2("); p = e + 6; } else p = e;
  }
  // whole numbers in float maths, the only forms found in the game's shaders
  static const std::regex r1(R"(\((\d+)( ?)([*-]))"), r2(R"((\bfloat \w+ = )(\d+)(, \w+ = )(\d+);)"), r3(R"(, 0, 1\))"), r4(R"((\bfloat \w+ = )(\d+);)");
  o = std::regex_replace(o, r1, "($1.0$2$3"); o = std::regex_replace(o, r2, "$1$2.0$3$4.0;"); o = std::regex_replace(o, r3, ", 0.0, 1.0)"); o = std::regex_replace(o, r4, "$1$2.0;");
  std::string h = "#version 320 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\nprecision highp sampler3D;\nprecision highp samplerCube;\nprecision highp sampler2DShadow;\nprecision highp sampler2DArray;\n";
  if (fp64) h += "#define double float\n#define dvec2 vec2\n#define dvec3 vec3\n#define dvec4 vec4\n";
  return h + "#line 1\n" + o;
}
static void GLAPI_ esShaderSource(U sh, I n, const char** src, const I* len) {
  GLP(void, "glShaderSource", (U, I, const char**, const I*));
  static auto pv = (void(GLAPI_*)(U, U, I*))SDL_GL_GetProcAddress("glGetShaderiv");
  std::string s;
  for (I i = 0; i < n; i++) s += len && len[i] >= 0 ? std::string(src[i], len[i]) : std::string(src[i]);
  I type = 0; pv(sh, 0x8B4F, &type);
  s = esShader(s, type == 0x8B31);
  if (!g_shaderDump.empty()) { static int k; std::string f = g_shaderDump + "/" + std::to_string(k++) + (type == 0x8B31 ? ".vert" : ".frag"); if (FILE* h = fopen(f.c_str(), "wb")) { fwrite(s.data(), 1, s.size(), h); fclose(h); } }
  const char* c = s.c_str(); p(sh, 1, &c, nullptr);
}
static bool hasExt(const char* e) {
  static std::string all;
  if (all.empty()) {
    auto gs = (const char*(GLAPI_*)(U))SDL_GL_GetProcAddress("glGetString"); const char* x = gs(0x1F03);
    all = std::string(" ") + (x ? x : "") + " ";
    rlog("GLES driver: %s / %s", gs(0x1F01), gs(0x1F02));
    rlog("GLES extensions:%s", all.c_str());
  }
  return all.find(std::string(" ") + e + " ") != std::string::npos;
}
static void texImage(U t, I lv, I f, I w, I h, U fm, U ty, const void* d) {
  ((void(GLAPI_*)(U, I, I, I, I, I, U, U, const void*))SDL_GL_GetProcAddress("glTexImage2D"))(t, lv, f, w, h, 0, fm, ty, d);
}
// Decoded-pixel cache for software unpacked BC7/S3TC textures: the game loads the same textures again on every
// scene / map reload and each BC7 decode costs milliseconds of CPU (Mali-G52 has no BC7/S3TC).
namespace {
struct TexCacheEntry { U f = 0; int w = 0, h = 0; std::vector<u8> px; uint64_t used = 0; };
std::unordered_map<uint64_t, TexCacheEntry> g_texCache;
std::mutex g_texCacheM;
uint64_t g_texCacheBytes = 0, g_texTick = 0;
const uint64_t TEX_CACHE_MAX = 32ull << 20;  // 32 MB of decoded RGBA pixels
uint64_t texKey(U f, int w, int h, size_t n, const void* d) {
  uint64_t a = 1469598103934665603ull, b = 0x9e3779b97f4a7c15ull;
  auto mix = [&](uint64_t v) { a ^= v; a *= 1099511628211ull; b = (b ^ (v + 0x9e3779b97f4a7c15ull)) * 0xbf58476d1ce4e5b9ull; };
  mix(f); mix((uint64_t)(uint32_t)w << 32 | (uint32_t)h); mix(n);
  const u8* p = (const u8*)d;
  size_t i = 0; for (; i + 8 <= n; i += 8) { uint64_t v; memcpy(&v, p + i, 8); a ^= v; a *= 1099511628211ull; b = (b + v + 0x9e3779b97f4a7c15ull) * 0xbf58476d1ce4e5b9ull; }
  for (; i < n; i++) { a ^= p[i]; a *= 1099511628211ull; }
  return a ^ (b + 0x9e3779b97f4a7c15ull + (a << 6) + (a >> 2));
}
void texCachePut(uint64_t k, U f, int w, int h, std::vector<u8>&& px) {
  std::lock_guard<std::mutex> l(g_texCacheM);
  g_texTick++;
  size_t sz = px.size();
  if (sz == 0 || sz > (16ull << 20)) return;
  auto it = g_texCache.find(k);
  if (it != g_texCache.end()) { g_texCacheBytes -= it->second.px.size(); g_texCache.erase(it); }
  while (g_texCacheBytes + sz > TEX_CACHE_MAX && !g_texCache.empty()) {
    auto old = g_texCache.begin();
    for (auto x = g_texCache.begin(); x != g_texCache.end(); ++x) if (x->second.used < old->second.used) old = x;
    g_texCacheBytes -= old->second.px.size(); g_texCache.erase(old);
  }
  TexCacheEntry e; e.f = f; e.w = w; e.h = h; e.px = std::move(px); e.used = g_texTick;
  g_texCacheBytes += e.px.size();
  g_texCache.emplace(k, std::move(e));
}
}  // namespace
void esTrimTextureCache() { std::lock_guard<std::mutex> l(g_texCacheM); g_texCache.clear(); g_texCacheBytes = 0; rlog("texture cache dropped (%llu MB)", (unsigned long long)(TEX_CACHE_MAX >> 20)); }
static void GLAPI_ esCompressedTexImage2D(U t, I lv, U f, I w, I h, I b, I n, const void* d) {
  GLP(void, "glCompressedTexImage2D", (U, I, U, I, I, I, I, const void*));
  bool bc7 = f == 0x8E8C || f == 0x8E8D, s3 = f >= 0x83F0 && f <= 0x83F3;
  static const bool hwB = hasExt("GL_EXT_texture_compression_bptc") && !getenv("RT_SOFTBC"), hwS = hasExt("GL_EXT_texture_compression_s3tc") && !getenv("RT_SOFTBC");
  if ((!bc7 && !s3) || (bc7 && hwB) || (s3 && hwS)) { p(t, lv, f, w, h, b, n, d); return; }
  if (!d) { texImage(t, lv, 0x8058, w, h, 0x1908, 0x1401, nullptr); return; }
  static int count = 0, hits = 0; if (count++ % 100 == 0) rlog("unpacking texture %d in software: format %x, %dx%d (cache hits %d)", count, f, w, h, hits);
  uint64_t key = texKey(f, w, h, (size_t)n, d);
  {
    std::lock_guard<std::mutex> l(g_texCacheM);
    auto it = g_texCache.find(key);
    if (it != g_texCache.end() && it->second.f == f && it->second.w == w && it->second.h == h &&
        (size_t)w * h * 4 == it->second.px.size()) {
      it->second.used = ++g_texTick;
      hits++;
      static auto ps = (void(GLAPI_*)(U, I))SDL_GL_GetProcAddress("glPixelStorei"); static auto gi = (void(GLAPI_*)(U, I*))SDL_GL_GetProcAddress("glGetIntegerv");
      I al = 4, rl = 0; gi(0x0CF5, &al); gi(0x0CF2, &rl); ps(0x0CF5, 4); ps(0x0CF2, 0);
      texImage(t, lv, 0x8058, w, h, 0x1908, 0x1401, it->second.px.data());
      ps(0x0CF5, al); ps(0x0CF2, rl);
      return;
    }
  }
  int bw = (w + 3) / 4, bh = (h + 3) / 4, bs = f == 0x83F0 || f == 0x83F1 ? 8 : 16;
  std::vector<u8> px((size_t)bw * bh * 64);
  std::atomic<int> row{0};
  auto work = [&] {
    for (int y; (y = row++) < bh;)
      for (int x = 0; x < bw; x++) {
        const u8* s = (const u8*)d + ((size_t)y * bw + x) * bs; u8* o = px.data() + ((size_t)y * 4 * bw * 4 + x * 4) * 4;
        if (bc7) bcdec_bc7(s, o, bw * 16); else if (bs == 8) bcdec_bc1(s, o, bw * 16); else if (f == 0x83F2) bcdec_bc2(s, o, bw * 16); else bcdec_bc3(s, o, bw * 16);
      }
  };
  std::vector<std::thread> th;
  unsigned cores = std::thread::hardware_concurrency();
  int nt = cores > 1 ? std::min((int)cores - 1, 5) : 0;
  if (bw * bh > 4096) for (int i = 0; i < nt; i++) th.emplace_back(work);
  work();
  for (auto& x : th) x.join();
  if (w != bw * 4) for (int y = 1; y < h; y++) memmove(&px[(size_t)y * w * 4], &px[(size_t)y * bw * 16], w * 4);
  px.resize((size_t)w * h * 4);
  static auto ps = (void(GLAPI_*)(U, I))SDL_GL_GetProcAddress("glPixelStorei"); static auto gi = (void(GLAPI_*)(U, I*))SDL_GL_GetProcAddress("glGetIntegerv");
  I al = 4, rl = 0; gi(0x0CF5, &al); gi(0x0CF2, &rl); ps(0x0CF5, 4); ps(0x0CF2, 0);
  texImage(t, lv, 0x8058, w, h, 0x1908, 0x1401, px.data());
  ps(0x0CF5, al); ps(0x0CF2, rl);
  texCachePut(key, f, w, h, std::move(px));
}
// 16-bit pixels to RGBA8. ES has no 1_5_5_5_REV (used by most monsters and some heads), and one path for all keeps them alike.
static u8 x5(u32 v) { v &= 31; return (u8)(v << 3 | v >> 2); }
static u8 x4(u32 v) { return (u8)((v & 15) * 17); }
bool unpack16(U ty, bool bgra, size_t n, const u8* d, u8* o) {
  for (size_t i = 0; i < n; i++, o += 4) {
    u16 v; memcpy(&v, d + i * 2, 2);
    switch (ty) {
      case 0x8034: o[0] = x5(v >> 11); o[1] = x5(v >> 6); o[2] = x5(v >> 1); o[3] = v & 1 ? 255 : 0; break;        // 5_5_5_1
      case 0x8366: o[0] = x5(v); o[1] = x5(v >> 5); o[2] = x5(v >> 10); o[3] = v >> 15 ? 255 : 0; break;            // 1_5_5_5_REV
      case 0x8033: o[0] = x4(v >> 12); o[1] = x4(v >> 8); o[2] = x4(v >> 4); o[3] = x4(v); break;                   // 4_4_4_4
      case 0x8365: o[0] = x4(v); o[1] = x4(v >> 4); o[2] = x4(v >> 8); o[3] = x4(v >> 12); break;                   // 4_4_4_4_REV
      default: return false;
    }
    if (bgra) std::swap(o[0], o[2]);
  }
  return true;
}
static void GLAPI_ esTexImage2D(U t, I lv, I f, I w, I h, I, U fm, U ty, const void* d) {
  std::vector<u8> sw;
  if (ty == 0x8367) ty = 0x1401;  // UNSIGNED_INT_8_8_8_8_REV is plain bytes on little endian
  if (ty == 0x8034 || ty == 0x8366 || ty == 0x8033 || ty == 0x8365) {
    if (d) { sw.resize((size_t)w * h * 4); std::vector<u8> in((size_t)w * h * 2); static auto gi = (void(GLAPI_*)(U, I*))SDL_GL_GetProcAddress("glGetIntegerv"); I al = 4; gi(0x0CF5, &al);
      size_t row = ((size_t)w * 2 + al - 1) / al * al; for (int y = 0; y < h; y++) memcpy(&in[(size_t)y * w * 2], (const u8*)d + y * row, (size_t)w * 2);
      unpack16(ty, fm == 0x80E1, (size_t)w * h, in.data(), sw.data()); d = sw.data(); }
    static int n; if (!n++) rlog("16-bit texture %x %dx%d unpacked", ty, w, h);
    fm = 0x1908; ty = 0x1401;
  }
  if (fm == 0x80E1 && ty == 0x1401) {  // BGRA
    fm = 0x1908;
    if (d) { sw.assign((const u8*)d, (const u8*)d + (size_t)w * h * 4); for (size_t i = 0; i < sw.size(); i += 4) std::swap(sw[i], sw[i + 2]); d = sw.data(); }
  }
  if (fm == 0x1903) f = ty == 0x1401 ? 0x8229 : ty == 0x1406 ? 0x822E : 0x822D;                  // red
  else if (fm == 0x8227) f = ty == 0x1401 ? 0x822B : 0x822F;                                     // red green
  else if (fm == 0x1902) f = ty == 0x1406 ? 0x8CAC : ty == 0x1403 ? 0x81A5 : 0x81A6;             // depth
  else if (fm == 0x84F9) f = 0x88F0;                                                             // depth stencil
  else if (fm == 0x1907 && ty == 0x1401) f = 0x8051;
  else if (fm == 0x1908 && ty == 0x1401) f = 0x8058;
  else if (fm == 0x1908 && ty == 0x1406) f = 0x881A;
  static int logs;
  if (logs < 40 && (fm == 0x1902 || ty != 0x1401)) { logs++; rlog("texture %dx%d internal %x format %x type %x data %d", w, h, f, fm, ty, d != nullptr); }
  if (fm == 0x1902 && ty != 0x1406 && ty != 0x1403) ty = 0x1405;
  static auto ge = (U(GLAPI_*)())SDL_GL_GetProcAddress("glGetError");
  while (ge()) {}  // drop errors left by earlier calls, so a refusal reported here is this upload's own
  texImage(t, lv, f, w, h, fm, ty, d);
  static int errs;  // a refused texture shows up black, so say it
  if (errs < 20) if (U e = ge()) { errs++; rlog("texture refused: error %x, %dx%d internal %x format %x type %x", e, w, h, f, fm, ty); }
}
static void GLAPI_ esCopyTexImage2D(U t, I lv, U f, I x, I y, I w, I h, I) {
  GLP(void, "glCopyTexImage2D", (U, I, U, I, I, I, I, I)); p(t, lv, f, x, y, w, h, 0);
}
static void GLAPI_ esGetTexImage(U t, I lv, U fm, U ty, u8* out) {
  auto gi = (void(GLAPI_*)(U, I*))SDL_GL_GetProcAddress("glGetIntegerv"); auto gl = (void(GLAPI_*)(U, I, U, I*))SDL_GL_GetProcAddress("glGetTexLevelParameteriv");
  auto bf = (void(GLAPI_*)(U, U))SDL_GL_GetProcAddress("glBindFramebuffer"); auto gf = (void(GLAPI_*)(I, U*))SDL_GL_GetProcAddress("glGenFramebuffers"); auto df = (void(GLAPI_*)(I, U*))SDL_GL_GetProcAddress("glDeleteFramebuffers");
  auto ft = (void(GLAPI_*)(U, U, U, U, I))SDL_GL_GetProcAddress("glFramebufferTexture2D"); auto rp = (void(GLAPI_*)(I, I, I, I, U, U, void*))SDL_GL_GetProcAddress("glReadPixels");
  I tex = 0, old = 0, w = 0, h = 0; U fb = 0;
  gi(0x8069, &tex); gi(0x8CAA, &old); gl(t, lv, 0x1000, &w); gl(t, lv, 0x1001, &h);
  rlog("glGetTexImage %dx%d format %x type %x", w, h, fm, ty);
  std::vector<u8> px((size_t)w * h * 4);
  gf(1, &fb); bf(0x8CA8, fb); ft(0x8CA8, 0x8CE0, t, tex, lv); rp(0, 0, w, h, 0x1908, 0x1401, px.data()); bf(0x8CA8, old); df(1, &fb);
  int c = fm == 0x1907 || fm == 0x80E0 ? 3 : fm == 0x1903 ? 1 : 4; size_t row = ((size_t)w * c + 3) & ~3ull;
  for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
    u8* s = &px[((size_t)y * w + x) * 4]; u8* o = out + y * row + x * c;
    for (int k = 0; k < c; k++) o[k] = s[(fm == 0x80E1 || fm == 0x80E0) && k < 3 ? 2 - k : k];
  }
}
static void GLAPI_ esClearDepth(double d) { GLP(void, "glClearDepthf", (float)); p((float)d); }
static void GLAPI_ esGetBufferSubData(U t, i64 o, i64 n, void* d) {
  static auto mp = (void*(GLAPI_*)(U, i64, i64, U))SDL_GL_GetProcAddress("glMapBufferRange"); static auto um = (u8(GLAPI_*)(U))SDL_GL_GetProcAddress("glUnmapBuffer");
  if (n <= 0) return;
  if (void* s = mp(t, o, n, 1)) { memcpy(d, s, n); um(t); } else memset(d, 0, n);
}
// ---- state cache: the game sets the same program, textures, caps, blend state and buffers over and over per draw.
// Skipping the calls that change nothing saves driver work on every frame (state changes are expensive on mobile GPUs).
namespace {
struct StateCache {
  U prog = 0;            // glUseProgram
  U activeTex = 0x84C0;  // glActiveTexture, GL_TEXTURE0
  U vao = 0;             // glBindVertexArray
  U bufArr = 0, bufUni = 0;
  U fbRead = 0, fbDraw = 0;
  U rgbS = 1, rgbD = 0, aS = 1, aD = 0, rgbEq = 0x8006, aEq = 0x8006;  // GL_ONE, GL_ZERO, GL_FUNC_ADD
  U depthFunc = 0x0203, cullFace = 0x0405, frontFace = 0x0901;           // GL_LESS, GL_BACK, GL_CCW
  u8 depthMask = 1, colorMask[4] = {1, 1, 1, 1};
  bool vpKnown = false, scKnown = false;
  I vp[4] = {}, sc[4] = {};
} C;
const int UNITS = 32;
U texByUnit[UNITS][4];  // 2D, cube map, 3D, 2D array; static = zeroed like the GL defaults
}
static void GLAPI_ esUseProgram(U prog) { GLP(void, "glUseProgram", (U)); if (C.prog == prog) return; C.prog = prog; p(prog); }
static void GLAPI_ esActiveTexture(U unit) { GLP(void, "glActiveTexture", (U)); if (C.activeTex == unit) return; C.activeTex = unit; p(unit); }
static void GLAPI_ esBindTexture(U target, U tex) {
  GLP(void, "glBindTexture", (U, U));
  int k = target == 0x0DE1 ? 0 : target == 0x8513 ? 1 : target == 0x806F ? 2 : target == 0x8C1A ? 3 : -1;
  int u = (int)C.activeTex - 0x84C0;
  if (k >= 0 && u >= 0 && u < UNITS) { if (texByUnit[u][k] == tex) return; texByUnit[u][k] = tex; }
  p(target, tex);
}
static void GLAPI_ esBindVertexArray(U vao) { GLP(void, "glBindVertexArray", (U)); if (C.vao == vao) return; C.vao = vao; p(vao); }
static void GLAPI_ esBindBuffer(U target, U buf) { GLP(void, "glBindBuffer", (U, U));
  if (target == 0x8892) { if (C.bufArr == buf) return; C.bufArr = buf; }
  else if (target == 0x8A11) { if (C.bufUni == buf) return; C.bufUni = buf; }
  p(target, buf);
}
static void GLAPI_ esBlendFunc(U s, U d) { GLP(void, "glBlendFunc", (U, U)); if (C.rgbS == s && C.rgbD == d && C.aS == s && C.aD == d) return; C.rgbS = C.aS = s; C.rgbD = C.aD = d; p(s, d); }
static void GLAPI_ esBlendFuncSeparate(U sr, U dr, U sa, U da) { GLP(void, "glBlendFuncSeparate", (U, U, U, U)); if (C.rgbS == sr && C.rgbD == dr && C.aS == sa && C.aD == da) return; C.rgbS = sr; C.rgbD = dr; C.aS = sa; C.aD = da; p(sr, dr, sa, da); }
static void GLAPI_ esBlendEquation(U e) { GLP(void, "glBlendEquation", (U)); if (C.rgbEq == e && C.aEq == e) return; C.rgbEq = C.aEq = e; p(e); }
static void GLAPI_ esBlendEquationSeparate(U er, U ea) { GLP(void, "glBlendEquationSeparate", (U, U)); if (C.rgbEq == er && C.aEq == ea) return; C.rgbEq = er; C.aEq = ea; p(er, ea); }
static void GLAPI_ esDepthMask(u8 m) { GLP(void, "glDepthMask", (u8)); if (C.depthMask == m) return; C.depthMask = m; p(m); }
static void GLAPI_ esDepthFunc(U f) { GLP(void, "glDepthFunc", (U)); if (C.depthFunc == f) return; C.depthFunc = f; p(f); }
static void GLAPI_ esCullFace(U m) { GLP(void, "glCullFace", (U)); if (C.cullFace == m) return; C.cullFace = m; p(m); }
static void GLAPI_ esFrontFace(U m) { GLP(void, "glFrontFace", (U)); if (C.frontFace == m) return; C.frontFace = m; p(m); }
static void GLAPI_ esColorMask(u8 r, u8 g, u8 b, u8 a) { GLP(void, "glColorMask", (u8, u8, u8, u8)); if (C.colorMask[0] == r && C.colorMask[1] == g && C.colorMask[2] == b && C.colorMask[3] == a) return; C.colorMask[0] = r; C.colorMask[1] = g; C.colorMask[2] = b; C.colorMask[3] = a; p(r, g, b, a); }
// ---- render scale: with a scale below 100% the game still computes with full window coordinates, but draws into an
// offscreen framebuffer of drawable*scale and the picture is stretched over the window at swap time. The window
// surface keeps its real size, so touches, the SDL window size and the game's own geometry stay exact.
static float g_outScale = 1.0f;
static U g_scaleFbo = 0, g_scaleTex = 0, g_scaleRb = 0;
static int g_scaleW = 0, g_scaleH = 0, g_baseW = 0, g_baseH = 0;
static bool g_scaleDirty = true;
struct ScaleGL {
  void (GLAPI_* BindFramebuffer)(U, U) = nullptr;
  void (GLAPI_* BlitFramebuffer)(I, I, I, I, I, I, I, I, U, U) = nullptr;
  U (GLAPI_* CheckFramebufferStatus)(U) = nullptr;
  void (GLAPI_* Clear)(U) = nullptr;
  void (GLAPI_* ClearColor)(float, float, float, float) = nullptr;
  void (GLAPI_* DeleteFramebuffers)(I, const U*) = nullptr;
  void (GLAPI_* DeleteRenderbuffers)(I, const U*) = nullptr;
  void (GLAPI_* DeleteTextures)(I, const U*) = nullptr;
  void (GLAPI_* FramebufferRenderbuffer)(U, U, U, U) = nullptr;
  void (GLAPI_* FramebufferTexture2D)(U, U, U, U, I) = nullptr;
  void (GLAPI_* GenFramebuffers)(I, U*) = nullptr;
  void (GLAPI_* GenRenderbuffers)(I, U*) = nullptr;
  void (GLAPI_* GenTextures)(I, U*) = nullptr;
  void (GLAPI_* RenderbufferStorage)(U, U, I, I) = nullptr;
  void (GLAPI_* BindRenderbuffer)(U, U) = nullptr;
  void (GLAPI_* BindTexture)(U, U) = nullptr;
  void (GLAPI_* TexImage2D)(U, I, I, I, I, I, U, U, const void*) = nullptr;
  void (GLAPI_* TexParameteri)(U, U, I) = nullptr;
  void (GLAPI_* Viewport)(I, I, I, I) = nullptr;
  bool ok = false;
  void load() {
    auto L = [](const char* n) {
      void* p = (void*)SDL_GL_GetProcAddress(n);
      if (!p) p = dlsym(RTLD_DEFAULT, n);  // SDL could not find it: ask the GL library directly
      return p;
    };
    BindFramebuffer = (decltype(BindFramebuffer))L("glBindFramebuffer"); BlitFramebuffer = (decltype(BlitFramebuffer))L("glBlitFramebuffer");
    CheckFramebufferStatus = (decltype(CheckFramebufferStatus))L("glCheckFramebufferStatus"); Clear = (decltype(Clear))L("glClear"); ClearColor = (decltype(ClearColor))L("glClearColor");
    DeleteFramebuffers = (decltype(DeleteFramebuffers))L("glDeleteFramebuffers"); DeleteRenderbuffers = (decltype(DeleteRenderbuffers))L("glDeleteRenderbuffers"); DeleteTextures = (decltype(DeleteTextures))L("glDeleteTextures");
    FramebufferRenderbuffer = (decltype(FramebufferRenderbuffer))L("glFramebufferRenderbuffer"); FramebufferTexture2D = (decltype(FramebufferTexture2D))L("glFramebufferTexture2D");
    GenFramebuffers = (decltype(GenFramebuffers))L("glGenFramebuffers"); GenRenderbuffers = (decltype(GenRenderbuffers))L("glGenRenderbuffers"); GenTextures = (decltype(GenTextures))L("glGenTextures");
    RenderbufferStorage = (decltype(RenderbufferStorage))L("glRenderbufferStorage"); BindRenderbuffer = (decltype(BindRenderbuffer))L("glBindRenderbuffer"); BindTexture = (decltype(BindTexture))L("glBindTexture");
    TexImage2D = (decltype(TexImage2D))L("glTexImage2D"); TexParameteri = (decltype(TexParameteri))L("glTexParameteri"); Viewport = (decltype(Viewport))L("glViewport");
    ok = BindFramebuffer && BlitFramebuffer && CheckFramebufferStatus && Clear && ClearColor && DeleteFramebuffers && DeleteRenderbuffers && DeleteTextures &&
      FramebufferRenderbuffer && FramebufferTexture2D && GenFramebuffers && GenRenderbuffers && GenTextures && RenderbufferStorage && BindRenderbuffer && BindTexture && TexImage2D && TexParameteri;
    if (!ok) rlog("render scale: missing GL entry points (bindFb %p blit %p checkFb %p)", (void*)BindFramebuffer, (void*)BlitFramebuffer, (void*)CheckFramebufferStatus);
  }
};
// Resolved lazily and retried: the first call comes from Java (setting the scale) before the GL library may be loaded.
static ScaleGL& sg() { static ScaleGL g; if (!g.ok) g.load(); return g; }
static void esDestroyScaleTarget() {
  if (!g_scaleFbo && !g_scaleTex && !g_scaleRb) return;  // nothing to delete yet: do not touch GL here
  ScaleGL& s = sg();
  if (!s.ok) { g_scaleFbo = g_scaleTex = g_scaleRb = 0; return; }
  if (g_scaleFbo) { s.DeleteFramebuffers(1, &g_scaleFbo); g_scaleFbo = 0; }
  if (g_scaleTex) { s.DeleteTextures(1, &g_scaleTex); g_scaleTex = 0; }
  if (g_scaleRb) { s.DeleteRenderbuffers(1, &g_scaleRb); g_scaleRb = 0; }
  g_scaleW = g_scaleH = 0;
}
static bool esCreateScaleTarget(int w, int h) {
  ScaleGL& s = sg();
  if (!s.ok) return false;
  esDestroyScaleTarget();
  s.GenTextures(1, &g_scaleTex); s.BindTexture(0x0DE1, g_scaleTex);
  s.TexImage2D(0x0DE1, 0, 0x8058, w, h, 0, 0x1908, 0x1401, nullptr);
  // NEAREST on purpose: the scaled picture is upscaled with sharp pixel edges (no blur)
  s.TexParameteri(0x0DE1, 0x2801, 0x2600); s.TexParameteri(0x0DE1, 0x2800, 0x2600);
  s.TexParameteri(0x0DE1, 0x2802, 0x812F); s.TexParameteri(0x0DE1, 0x2803, 0x812F);
  s.GenRenderbuffers(1, &g_scaleRb); s.BindRenderbuffer(0x8D41, g_scaleRb);
  s.RenderbufferStorage(0x8D41, 0x88F0 /* DEPTH24_STENCIL8 */, w, h);
  s.GenFramebuffers(1, &g_scaleFbo); s.BindFramebuffer(0x8D40, g_scaleFbo);
  s.FramebufferTexture2D(0x8D40, 0x8CE0, 0x0DE1, g_scaleTex, 0);
  s.FramebufferRenderbuffer(0x8D40, 0x8D00, 0x8D41, g_scaleRb);
  bool complete = s.CheckFramebufferStatus(0x8D40) == 0x8CD5;
  s.ClearColor(0.f, 0.f, 0.f, 1.f); s.Clear(0x4000 | 0x100 | 0x400);  // black, so a frame without a full clear shows no garbage
  s.BindFramebuffer(0x8D40, 0);
  s.BindTexture(0x0DE1, 0);
  s.BindRenderbuffer(0x8D41, 0);
  { int u = (int)C.activeTex - 0x84C0; if (u >= 0 && u < UNITS) texByUnit[u][0] = 0; }  // driver state == cache state again
  if (!complete) { s.DeleteFramebuffers(1, &g_scaleFbo); g_scaleFbo = 0; s.DeleteTextures(1, &g_scaleTex); g_scaleTex = 0; s.DeleteRenderbuffers(1, &g_scaleRb); g_scaleRb = 0; }
  else { g_scaleW = w; g_scaleH = h; }
  rlog("render scale: offscreen %dx%d for a %dx%d window%s", w, h, g_baseW, g_baseH, complete ? "" : " (incomplete framebuffer, trying again)");
  return complete;
}
static void esEnsureScaleTarget() {
  if (g_outScale >= 0.999f) return;
  if (g_baseW <= 0 || g_baseH <= 0) return;
  int w = std::max(1, (int)std::lround(g_baseW * g_outScale)), h = std::max(1, (int)std::lround(g_baseH * g_outScale));
  if (!g_scaleDirty && g_scaleFbo && g_scaleW == w && g_scaleH == h) return;
  bool existed = g_scaleFbo != 0;
  bool ok = esCreateScaleTarget(w, h);
  g_scaleDirty = false;
  if (!ok) return;
  // the cache still says "default framebuffer" (logical 0): point the driver back at the scaled target
  ScaleGL& s = sg();
  if (C.fbDraw == 0) s.BindFramebuffer(0x8CA9, g_scaleFbo);
  if (C.fbRead == 0) s.BindFramebuffer(0x8CA8, g_scaleFbo);
  (void)existed;
}
static void GLAPI_ esBindFramebuffer(U target, U fb) {
  GLP(void, "glBindFramebuffer", (U, U));
  if (target == 0x8D40) { if (C.fbRead == fb && C.fbDraw == fb) return; C.fbRead = C.fbDraw = fb; }
  else if (target == 0x8CA8) { if (C.fbRead == fb) return; C.fbRead = fb; }
  else if (target == 0x8CA9) { if (C.fbDraw == fb) return; C.fbDraw = fb; }
  U drv = fb;
  if (fb == 0 && g_outScale < 0.999f) { esEnsureScaleTarget(); drv = g_scaleFbo; }
  p(target, drv);
}
static void GLAPI_ esViewport(I x, I y, I w, I h) { GLP(void, "glViewport", (I, I, I, I));
  bool scaled = C.fbDraw == 0 && g_outScale < 0.999f;
  if (scaled) {
    if (w > g_baseW) g_baseW = w;
    if (h > g_baseH) g_baseH = h;
    esEnsureScaleTarget();
  }
  if (C.vpKnown && C.vp[0] == x && C.vp[1] == y && C.vp[2] == w && C.vp[3] == h) return;
  C.vpKnown = true; C.vp[0] = x; C.vp[1] = y; C.vp[2] = w; C.vp[3] = h;
  if (scaled && g_scaleFbo) p((I)std::lround(x * g_outScale), (I)std::lround(y * g_outScale), std::max(1, (I)std::lround(w * g_outScale)), std::max(1, (I)std::lround(h * g_outScale)));
  else p(x, y, w, h);
}
static void GLAPI_ esScissor(I x, I y, I w, I h) { GLP(void, "glScissor", (I, I, I, I));
  if (C.scKnown && C.sc[0] == x && C.sc[1] == y && C.sc[2] == w && C.sc[3] == h) return;
  C.scKnown = true; C.sc[0] = x; C.sc[1] = y; C.sc[2] = w; C.sc[3] = h;
  if (C.fbDraw == 0 && g_outScale < 0.999f && g_scaleFbo) p((I)std::lround(x * g_outScale), (I)std::lround(y * g_outScale), std::max(0, (I)std::lround(w * g_outScale)), std::max(0, (I)std::lround(h * g_outScale)));
  else p(x, y, w, h);
}
// A deleted object that was bound is unbound by GL, and the driver may hand the same name out again for a new object.
// If the cache still believed the old name was bound, the next bind of the recycled name would be skipped and its upload
// would land on the wrong object (black textures, incomplete framebuffers). So forget deleted names everywhere.
static const U GONE = 0xFFFFFFFFu;
static void GLAPI_ esDeleteTextures(I n, const U* names) {
  GLP(void, "glDeleteTextures", (I, const U*));
  for (int i = 0; i < n; i++) { U nm = names[i]; if (!nm) continue;
    for (int u = 0; u < UNITS; u++) for (int k = 0; k < 4; k++) if (texByUnit[u][k] == nm) texByUnit[u][k] = 0; }
  p(n, names);
}
static void GLAPI_ esDeleteVertexArrays(I n, const U* names) {
  GLP(void, "glDeleteVertexArrays", (I, const U*));
  for (int i = 0; i < n; i++) if (names[i] && C.vao == names[i]) C.vao = 0;
  p(n, names);
}
static void GLAPI_ esDeleteFramebuffers(I n, const U* names) {
  GLP(void, "glDeleteFramebuffers", (I, const U*));
  for (int i = 0; i < n; i++) { U nm = names[i]; if (!nm) continue; if (C.fbRead == nm) C.fbRead = 0; if (C.fbDraw == nm) C.fbDraw = 0; }
  p(n, names);
}
static void GLAPI_ esDeleteProgram(U prog) {
  GLP(void, "glDeleteProgram", (U));
  if (C.prog == prog) C.prog = GONE;  // a program still in use stays current; make the next bind call the driver
  p(prog);
}
// Called from the buffer delete shim in rt_gfx.cpp.
void esForgetDeletedBuffers(I n, const U* names) {
  for (int i = 0; i < n; i++) { U nm = names[i]; if (!nm) continue; if (C.bufArr == nm) C.bufArr = 0; if (C.bufUni == nm) C.bufUni = 0; }
}
static bool capOk(U c) {
  switch (c) { case 0xB44: case 0xB71: case 0xB90: case 0xBD0: case 0xBE2: case 0xC11: case 0x8037: case 0x809E: case 0x80A0: case 0x8C89: case 0x8D69: case 0x8E51: case 0x92E0: case 0x8242: return true; }
  static std::map<U, int> seen; if (!seen[c]++) rlog("glEnable/glDisable %x has no GLES counterpart, ignored", c);
  return false;
}
static std::map<U, u8> capState;  // all these caps are off at start, like in GL
static void GLAPI_ esEnable(U c) { GLP(void, "glEnable", (U)); if (!capOk(c) || capState[c]) return; capState[c] = 1; p(c); }
static void GLAPI_ esDisable(U c) { GLP(void, "glDisable", (U)); if (!capOk(c) || !capState[c]) return; capState[c] = 0; p(c); }
static u8 GLAPI_ esIsEnabled(U c) { return capOk(c) && capState[c] ? 1 : 0; }
static void GLAPI_ esTexParameteri(U t, U n, I v) {
  GLP(void, "glTexParameteri", (U, U, I));
  if (n == 0x8501 || n == 0x884B || n == 0x8191) return;  // LOD bias, depth mode, automatic mipmaps
  if (v == 0x2900) v = 0x812F;                            // GL_CLAMP
  p(t, n, v);
}
static void GLAPI_ esTexParameterf(U t, U n, float v) {
  GLP(void, "glTexParameterf", (U, U, float));
  if (n == 0x84FE || n == 0x813A || n == 0x813B) { p(t, n, v); return; }
  esTexParameteri(t, n, (I)v);
}
static void GLAPI_ esPixelStorei(U n, I v) { GLP(void, "glPixelStorei", (U, I)); if (n == 0x0CF0 || n == 0x0CF1 || n == 0x0D00 || n == 0x0D01) return; p(n, v); }
static void GLAPI_ esBindFragDataLocation(U, U, const char*) {}
static void GLAPI_ esGetIntegerv(U n, I* v) {
  GLP(void, "glGetIntegerv", (U, I*));
  if (n == 0x9126) { *v = 1; return; }                   // context profile: core
  if (n == 0x821B) { *v = 3; return; }
  if (n == 0x821C) { *v = 2; return; }
  if (n == 0x8CA6) { *v = (I)C.fbDraw; return; }          // FRAMEBUFFER_BINDING (the game's own, not the scaled target)
  if (n == 0x8CAA) { *v = (I)C.fbRead; return; }          // READ_FRAMEBUFFER_BINDING
  if (n == 0x0BA2 && C.vpKnown) { for (int i = 0; i < 4; i++) v[i] = C.vp[i]; return; }  // VIEWPORT in window coordinates
  p(n, v);
}
static const char* GLAPI_ esGetString(U n) {
  GLP(const char*, "glGetString", (U));
  if (n == 0x1F02) return "3.2.0";
  if (n == 0x8B8C) return "1.50";
  return p(n);
}
// ---- render resolution (player's setting only; the automatic performance mode changes the frame rate, not this)
static float g_userScale = 1.0f;    // the player's setting (render.scale)
static void esApplyScale() {
  float s = g_userScale;
  if (s > 1.0f) s = 1.0f;
  if (s < 0.30f) s = 0.30f;
  if (std::fabs(s - g_outScale) < 0.005f) return;
  int oldPct = (int)std::lround(g_outScale * 100), pct = (int)std::lround(s * 100);
  g_outScale = s;
  g_scaleDirty = true;  // the offscreen target is rebuilt on the GL thread at the next viewport / swap (this may be called from Java)
  C.vpKnown = false; C.scKnown = false;
  rlog("render scale %d%% -> %d%%", oldPct, pct);
}
// Called from Java (nativeSetRenderScale): 40..100 percent.
extern "C" void esSetRenderScale(int percent) {
  if (percent > 100) percent = 100;
  if (percent < 40) percent = 40;
  g_userScale = percent / 100.0f;
  float before = g_outScale;
  esApplyScale();
  if (std::fabs(before - g_outScale) < 0.005f) rlog("render scale set to %d%%", percent);
}
extern "C" int esEffectiveScale() { return (int)std::lround(g_outScale * 100); }
// True while the game is drawing to the screen (the default framebuffer). Draws into its own framebuffers (glyph
// atlases, render targets) must never be skipped: a frameskip tick only drops the main picture.
extern "C" bool esOnDefaultFramebuffer() { return C.fbDraw == 0; }
// Called when the GL context was bound to the window again: the offscreen target has to be made anew.
extern "C" void esResetRenderTarget() { esDestroyScaleTarget(); g_scaleDirty = true; C.vpKnown = false; C.scKnown = false; }
// Called right before the window is swapped: stretches the offscreen picture over the window when scaling is on.
extern "C" void esPresentScaled(int drawableW, int drawableH) {
  if (drawableW <= 0 || drawableH <= 0) return;
  if (drawableW != g_baseW || drawableH != g_baseH) { g_baseW = drawableW; g_baseH = drawableH; g_scaleDirty = true; }
  if (g_outScale >= 0.999f) return;
  esEnsureScaleTarget();
  if (!g_scaleFbo) return;
  ScaleGL& s = sg();
  s.BindFramebuffer(0x8CA8, g_scaleFbo);  // read from the offscreen picture
  s.BindFramebuffer(0x8CA9, 0);           // draw into the window
  s.BlitFramebuffer(0, 0, g_scaleW, g_scaleH, 0, 0, drawableW, drawableH, 0x4000, 0x2600);  // NEAREST: sharp pixels, no blur
  s.BindFramebuffer(0x8CA9, g_scaleFbo);  // the next frame draws into the offscreen picture again
  C.fbRead = 0; C.fbDraw = 0;             // the cache's logical state (default framebuffer) stays true in its own terms
}
void* glProc(const char* n) {
  static const std::map<std::string, void*> m = {
    {"glShaderSource", (void*)esShaderSource}, {"glCompressedTexImage2D", (void*)esCompressedTexImage2D}, {"glTexImage2D", (void*)esTexImage2D}, {"glCopyTexImage2D", (void*)esCopyTexImage2D},
    {"glGetTexImage", (void*)esGetTexImage}, {"glClearDepth", (void*)esClearDepth}, {"glGetBufferSubData", (void*)esGetBufferSubData}, {"glEnable", (void*)esEnable}, {"glDisable", (void*)esDisable},
    {"glIsEnabled", (void*)esIsEnabled}, {"glTexParameteri", (void*)esTexParameteri}, {"glTexParameterf", (void*)esTexParameterf}, {"glPixelStorei", (void*)esPixelStorei},
    {"glUseProgram", (void*)esUseProgram}, {"glActiveTexture", (void*)esActiveTexture}, {"glBindTexture", (void*)esBindTexture}, {"glBindVertexArray", (void*)esBindVertexArray},
    {"glBindBuffer", (void*)esBindBuffer}, {"glBlendFunc", (void*)esBlendFunc}, {"glBlendFuncSeparate", (void*)esBlendFuncSeparate}, {"glBlendEquation", (void*)esBlendEquation},
    {"glBlendEquationSeparate", (void*)esBlendEquationSeparate}, {"glDepthMask", (void*)esDepthMask}, {"glDepthFunc", (void*)esDepthFunc}, {"glCullFace", (void*)esCullFace},
    {"glFrontFace", (void*)esFrontFace}, {"glColorMask", (void*)esColorMask}, {"glBindFramebuffer", (void*)esBindFramebuffer}, {"glViewport", (void*)esViewport}, {"glScissor", (void*)esScissor},
    {"glDeleteTextures", (void*)esDeleteTextures}, {"glDeleteVertexArrays", (void*)esDeleteVertexArrays}, {"glDeleteFramebuffers", (void*)esDeleteFramebuffers}, {"glDeleteProgram", (void*)esDeleteProgram},
    {"glBindFragDataLocation", (void*)esBindFragDataLocation}, {"glGetIntegerv", (void*)esGetIntegerv}, {"glGetString", (void*)esGetString}};
  if (g_es) { auto i = m.find(n); if (i != m.end()) return i->second; }
  return SDL_GL_GetProcAddress(n);
}

// PC test (RT_TEXTEST): shows that the driver refuses the 16-bit format and that the replacement gives the right pixels
void esTexTest() {
  auto gt = (void(GLAPI_*)(I, U*))SDL_GL_GetProcAddress("glGenTextures"); auto bt = (void(GLAPI_*)(U, U))SDL_GL_GetProcAddress("glBindTexture"); auto ge = (U(GLAPI_*)())SDL_GL_GetProcAddress("glGetError");
  U t[2]; gt(2, t); u16 px[4] = {0x801F, 0x83E0, 0xFC00, 0x7FFF}; while (ge()) {}
  bt(0xDE1, t[0]); texImage(0xDE1, 0, 0x1908, 2, 2, 0x1908, 0x8366, px); rlog("textest: straight upload error %x", ge());
  bt(0xDE1, t[1]); esTexImage2D(0xDE1, 0, 0x1908, 2, 2, 0, 0x1908, 0x8366, px); u8 o[16] = {}; esGetTexImage(0xDE1, 0, 0x1908, 0x1401, o);
  rlog("textest: unpacked error %x", ge());
  for (int i = 0; i < 4; i++) rlog("textest: %04x = %d %d %d %d", px[i], o[i * 4], o[i * 4 + 1], o[i * 4 + 2], o[i * 4 + 3]);
  bt(0xDE1, 0);
}
