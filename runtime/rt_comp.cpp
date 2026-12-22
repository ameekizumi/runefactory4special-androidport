// Data for the second screen: reads what the 3DS bottom screen showed out of the running game, and its pictures out of the
// player's own game files. It only reads, except for the Escape button. Addresses are for the Steam build (found in RF4S.exe).
#include "rt.h"
#include "../third_party/bcdec/bcdec.h"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <map>
#include <memory>
#include <mutex>
#include <vector>
std::atomic<bool> g_escape{false};  // second screen: the Escape tab was tapped
std::atomic<bool> g_compOn{false}, g_compReady{false};  // ready: the game has started, so its folder is known
static std::mutex g_m;
static std::string g_snap;
static std::atomic<int> g_snapSeq{0};  // goes up whenever the second screen data changes, so the phone only asks for it then
int comp_seq() { return g_snapSeq.load(std::memory_order_relaxed); }

// While the game changes scenes, old pointers can lead to reused memory, so only addresses inside its own memory count
static bool ok(u64 p) { return !(p & 3) && greadable(p); }
template <class T> static T at(u64 p) { T v; memcpy(&v, (void*)p, sizeof v); return v; }
static u64 ptr(u64 p) { u64 v = at<u64>(p); return ok(v) ? v : 0; }
static u64 g(u32 r) { return Recomp::BASE + r; }

// The game's file list: number -> path
static std::string asset(u32 id) {
  u64 a = ptr(g(0xe9e538)), t = a ? ptr(a + 0x10) : 0;
  if (!t) return "";
  const char* s = (const char*)(t + (u64)id * 256); std::string r;
  if (s[0] && !s[1]) { for (int i = 0; i < 254 && s[i]; i += 2) r += s[i]; } else r.assign(s, strnlen(s, 255));  // the paths are 16-bit text
  size_t d = r.find_last_of("/\\"); if (d != std::string::npos) r = r.substr(d + 1);
  d = r.rfind('.'); if (d != std::string::npos) r = r.substr(0, d);
  for (char c : r) if (c < 33 || c > 126) return "";
  return r;
}
static void add(std::string& o, const char* f, ...) { char b[512]; va_list a; va_start(a, f); vsnprintf(b, sizeof b, f, a); va_end(a); o += b; }

// ---- the game's task list: every scene, menu and text box is a named task, in drawing order from Head to Tail
static std::string cstr(u64 p, size_t max) { if (!greadable(p)) return ""; const char* s = (const char*)p; return std::string(s, strnlen(s, max)); }
template <class F> static void tasks(F f) {
  u64 t = ptr(g(0xe128a8)), end = ptr(g(0xe128b0));
  for (int i = 0; t && t != end && i < 2048; i++) { f(t); t = ptr(t + 8); }
}
static u64 find(const char* name) { u64 r = 0; tasks([&](u64 t) { if (!r && cstr(at<u64>(t), 40) == name) r = t; }); return r; }
// What the game is showing: off (title), movie, event (the player is being moved by a scene), talk, field
struct Scene { const char* name = "field"; bool logo = false, quest = false; u64 bag = 0, info = 0; u32 icon = 0; int option = -1; std::vector<u64> text; };
static Scene scene() {
  Scene s; u64 player = 0, mini = 0;
  tasks([&](u64 t) {
    u64 n = at<u64>(t), m = ptr(t + 0xb0); if (!greadable(n)) return;
    const char* c = (const char*)n; u32 sz = at<u16>(t + 0xac);
    if (!strcmp(c, "logo")) s.logo = true;
    else if (!strcmp(c, "char player")) player = at<u64>(t + 0x38) - Recomp::BASE;
    else if (!strcmp(c, "mini_map")) mini = m;
    else if (!strcmp(c, "text_task") && m && sz == 0x88) { u64 v = at<u64>(m + 0x50); if (v == g(0xe95600)) s.bag = v; else if (v == g(0xe95180)) s.info = v; }
    else if (!strcmp(c, "rf4QuestboardQuestDetail") && m && sz >= 0x1bd) s.quest = at<u8>(m + 0x1bc);  // a request is being shown
    else if (!strcmp(c, "rf4CampMenuConfig") && m && sz >= 0x60) s.option = at<int>(m + 0x5c);  // the selected setting
    else if (!strcmp(c, "rf4MenuObject_Image") && m && sz == 0xf8) {  // the picture of the item in the description window
      u64 q = ptr(m + 0x60); u32 a = q ? at<u32>(q + 4) : 0;
      if (a <= 0x4030 || a >= 0x4484) return;
      u64 up = ptr(t + 0x58);
      for (int d = 0; up && d < 4; d++, up = ptr(up + 0x58)) if (cstr(at<u64>(up), 40) == "rf4DetailWindow") { s.icon = a; break; }
    }
    else if (m && sz == 0x188 && !strncmp(c, "Text", 4)) s.text.push_back(t);
  });
  if (s.logo) s.name = "off";
  else if (at<int>(g(0xdca390)) > 0) s.name = "movie";  // the game's own count of open movie players
  else if (player == 0x15d3d0) s.name = "event";
  else if (player == 0x179ce0 || player == 0x17a0b0) s.name = mini && at<u32>(mini + 0x50) & 8 ? "event" : "talk";
  return s;
}
static void line(std::string& o, const char* key, std::string v) {
  std::string r; for (char c : v) if (c == '\n') r += '\1'; else if ((u8)c >= 32) r += c;
  while (!r.empty() && (r.back() == '\1' || r.back() == ' ')) r.pop_back();
  if (!r.empty()) { o += key; o += ' '; o += r; o += '\n'; }
}
// The game breaks long sentences to fit its own narrow box; join them again, the second screen is wider
static std::string flow(std::string v) {
  size_t from = 0;
  for (size_t i = 0; i < v.size(); i++) if (v[i] == '\n') { if (i - from > 28 && i + 1 < v.size() && v[i + 1] != '\n' && v[i + 1] != '[') v[i] = ' '; from = i + 1; }
  return v;
}
// Descriptions shown by the game's menus right now
static void describe(std::string& o, const Scene& s) {
  std::map<std::string, std::string> v; std::vector<std::string> options;
  for (u64 t : s.text) {
    u64 m = ptr(t + 0xb0); std::string x = cstr(at<u64>(m + 0xb0), 2000); if (x.empty()) continue;
    std::string n = cstr(at<u64>(t), 60); if (n == "Textbox_ConfigName") options.push_back(x);
    std::string& e = v[n]; if (e.empty()) e = x;
  }
  std::string title, detail, flavor;
  auto get = [&](const char* n) { auto i = v.find(n); return i == v.end() ? std::string() : i->second; };
  if (s.quest && v.count("Textbox_QuestDetail")) { title = get("Textbox_ClientName"); detail = flow(get("Textbox_QuestDetail")); }
  else if (s.quest && v.count("Textbox_QuestAccepted")) detail = flow(get("Textbox_QuestAccepted"));
  else if (v.count("Text_Detail") || v.count("Text_Flavor")) { title = get("Text_Name"); detail = get("Text_Detail"); flavor = flow(get("Text_Flavor")); if (title.empty() && s.option >= 0 && s.option < (int)options.size()) title = options[s.option]; }
  else if (v.count("Text_Familiar_Help_Zoom")) detail = get("Text_Familiar_Help_Zoom");
  else if (s.info) { title = cstr(s.bag, 120); detail = cstr(s.info, 600); }  // the quick bag
  bool menu = !detail.empty() || !flavor.empty();
  add(o, "scene %s\n", menu ? "menu" : s.name);
  if (menu) { line(o, "title", title); line(o, "detail", detail); line(o, "flavor", flavor); if (s.icon && !s.quest) line(o, "icon", asset(s.icon)); }
}
// The small face the minimap shows for villager i (same rule as in the game)
static std::string face(int i) { return asset(i >= 0x1a ? 0xfe0 : i == 0x16 ? 0xfdc : i == 0x17 ? 0xfdd : i == 0x18 ? 0xfd8 : i == 0x19 ? 0xfd9 : 0xfc1 + i); }
static std::string snapshot() {
  std::string o;
  u32 flags = at<u32>(g(0xe94f6c));
  u64 pl = flags & 0x401000 ? 0 : ptr(g(0xe15078));
  if (pl) { u64 st = ptr(pl + 0x130); if (!st || at<int>(st + 8) <= 0) pl = 0; }  // the title screen also has a player, without any health
  add(o, "play %d\n", pl ? 1 : 0);
  Scene sc = scene();
  // 0x40000: the title screen, which plays with a real character and place behind it once a game has been loaded
  if (!pl || sc.logo || flags & 0x40000) { add(o, "scene off\n"); return o; }
  describe(o, sc);
  if (u64 t = ptr(g(0xe96008))) if ((t = ptr(t + 0xb0))) add(o, "time %d %d %d %d %d\n", at<int>(t + 20), at<int>(t + 16), at<int>(t + 12), at<int>(t + 8), at<int>(t + 4));  // year season day hour minute
  if (u64 w = ptr(g(0xe96010))) add(o, "weather %d\n", at<int>(w + 0x74));
  if (u64 s = ptr(pl + 0x130)) add(o, "stat %d %d %d %d %d\n", at<int>(s), at<int>(s + 8), at<int>(s + 4) >> 12, at<int>(s + 12), at<u16>(s + 0x1b8) + 1);  // HP max RP max level
  add(o, "money %d\n", at<int>(g(0xe94fa0)));
  int map = at<int>(pl + 0x54);
  add(o, "map %d\n", map);
  u64 mm = ptr(g(0xe95c50)); if (mm) mm = ptr(mm + 0xb0);
  u64 tab = mm ? ptr(mm + 0x38) : 0;
  auto row = [&](int m, int k) { return at<int>(tab + (u64)m * 0x34 + k * 4); };
  auto spot = [&](int m, int x, int y, int& ox, int& oy) { ox = (int)((i64)(x >> 12) * row(m, 7) >> 12) + row(m, 1); oy = (int)((i64)(y >> 12) * row(m, 8) >> 12) + row(m, 2); };
  if (tab && map >= 0 && map < 0x369) {
    int pic = row(map, 0), x, y;
    if (pic != 0x49) {
      u32 now = at<u32>(mm + 8);  // the picture the game itself picked (season, upgrades)
      add(o, "pic %s\n", asset(now >= 0x2fa7 && now < 0x300f ? now : 0x2fa7 + pic).c_str());
      spot(map, at<int>(pl + 0x58), at<int>(pl + 0x5c), x, y);
      add(o, "me %d %d %s\n", x, y, asset(at<u32>(pl + 0x238) & 0x8000000 ? 0xfde : 0xfdf).c_str());
      u64 list = ptr(g(0xe9c490)); std::map<int, int> used;
      for (int i = 1; list && i < 0x30; i++) {
        u64 n = ptr(list + i * 8); if (!n || at<u32>(n + 0x34) & 0x800 || at<u32>(n + 0x30) & 0x10000000) continue;
        u64 ac = ptr(n + 0x40); int m = ac ? at<int>(ac + 0x54) : at<u16>(n + 0xbc);
        if (m < 0 || m >= 0x368) continue;
        if (row(m, 0) == pic) { spot(m, at<int>(ac ? ac + 0x58 : n + 0xc0), at<int>(ac ? ac + 0x5c : n + 0xc4), x, y); add(o, "npc %s %d %d\n", face(i).c_str(), x, y); }
        else if (row(m, 10) == pic) { int k = used[row(m, 9)]++; add(o, "npc %s %d %d in\n", face(i).c_str(), row(m, 11) + 4 * k, row(m, 12)); }  // inside a house on this map
      }
    }
  }
  if (u64 inv = ptr(g(0xe6eed0)))
    for (int c = 0; c < 2; c++) {
      u64 box = ptr(inv + c * 8), it = box ? ptr(box) : 0; int n = box ? at<u16>(box + 8) : 0;
      if (!it || n > 100) continue;
      add(o, "box %d %d\n", c, n);
      for (int i = 0; i < n; i++) { u16 v = at<u16>(it + i * 48); if ((v & 0x7ff) && v >= 0x800 && (v & 0x7ff) < 0x454) add(o, "item %d %d %d %s\n", c, i, v >> 11, asset(0x4030 + (v & 0x7ff)).c_str()); }
    }
  return o;
}
std::string comp_tree() {
  std::string o;
  tasks([&](u64 t) {
    int d = 0; for (u64 p = ptr(t + 0x58); p && d < 40; p = ptr(p + 0x58)) d++;
    std::string n = cstr(at<u64>(t), 60); u64 m = ptr(t + 0xb0);
    add(o, "%*s%s  f=%x sz=%x up=%llx dr=%llx", d * 2, "", n.c_str(), at<u32>(t + 0x20), at<u16>(t + 0xac), at<u64>(t + 0x38) ? at<u64>(t + 0x38) - Recomp::BASE : 0, at<u64>(t + 0x98) ? at<u64>(t + 0x98) - Recomp::BASE : 0);
    if (m && at<u16>(t + 0xac) == 0x188) {
      u64 q = ptr(m); std::string x = cstr(at<u64>(m + 0xb0), 400); for (char& c : x) if (c == '\n') c = '|';
      if (q) add(o, " pos=%g,%g vis=%d", at<float>(q + 0x18), at<float>(q + 0x1c), at<int>(q + 0x24));
      o += " \"" + x + "\"";
    }
    o += "\n";
  });
  return o;
}
// Called on the game's own thread between two frames, so nothing changes while it reads
void comp_tick(int frame) {
  g_compReady = true;
  if (g_escape.exchange(false)) if (u64 t = find("f_menu")) if (u64 m = ptr(t + 0xb0)) *(u32*)(m + 0x398) |= 0x200000;  // the same flag the game's own Escape button sets
  if (!g_compOn || frame % 4) return;
  std::string s = snapshot();
  {
    std::lock_guard<std::mutex> l(g_m);
    if (s != g_snap) { g_snap.swap(s); g_snapSeq.fetch_add(1, std::memory_order_relaxed); }
  }
}
std::string comp_state() { std::lock_guard<std::mutex> l(g_m); return g_snap; }

// ---- pictures: bundleMain.mbundle is a binary property list, name -> file
static u64 be(const u8* p, int n) { u64 v = 0; while (n--) v = v << 8 | *p++; return v; }
struct Pack {
  FILE* f = nullptr; std::map<std::string, std::pair<u64, u64>> d;
  bool rd(u64 o, void* p, size_t n) {
#ifdef _WIN32
    if (_fseeki64(f, (i64)o, SEEK_SET)) return false;
#else
    if (fseeko(f, (off_t)o, SEEK_SET)) return false;
#endif
    return fread(p, 1, n, f) == n;
  }
  bool head(u64 o, int& t, u64& n, u64& at) {
    u8 b[10]; if (!rd(o, b, 10)) return false;
    t = b[0] >> 4; n = b[0] & 15; at = o + 1;
    if (n == 15) { int k = b[1] >> 4 == 1 ? 1 << (b[1] & 15) : 4; if (k > 8) return false; n = be(b + 2, k); at += 1 + k; }
    return true;
  }
  bool open(const std::string& path) {
    f = fopen(path.c_str(), "rb"); if (!f) return false;
#ifdef _WIN32
    _fseeki64(f, 0, SEEK_END); u64 end = _ftelli64(f);
#else
    fseeko(f, 0, SEEK_END); u64 end = ftello(f);
#endif
    u8 t[26]; if (!rd(end - 26, t, 26)) return false;
    int os = t[0], rs = t[1]; u64 cnt = be(t + 2, 8), tab = be(t + 18, 8);
    if (os < 1 || os > 8 || rs < 1 || rs > 8 || cnt > 10000000) return false;
    std::vector<u8> off(cnt * os); if (!rd(tab, off.data(), off.size())) return false;
    auto ref = [&](u64 i) { return i < cnt ? be(&off[i * os], os) : 0; };
    int ty; u64 n, at; if (!head(ref(cnt - 1), ty, n, at) || ty != 13 || n > cnt) return false;
    std::vector<u8> r(n * 2 * rs); if (!rd(at, r.data(), r.size())) return false;
    for (u64 i = 0; i < n; i++) {
      u64 kn, ka; char name[256]; if (!head(ref(be(&r[i * rs], rs)), ty, kn, ka) || kn > 255 || !rd(ka, name, kn)) continue;
      std::string k(name, kn); if (k.size() < 9 || k.compare(k.size() - 8, 8, ".texture")) continue;
      d[k.substr(0, k.size() - 8)] = {ref(be(&r[(n + i) * rs], rs)), 0};
    }
    return true;
  }
};
// RGBA pixels of a game picture; false if there is none
bool comp_picture(const std::string& name, int& w, int& h, std::vector<u8>& px) {
  if (!g_compReady) return false;
  static std::mutex m; std::lock_guard<std::mutex> l(m);
  static std::unique_ptr<Pack> p;
  if (!p) { p.reset(new Pack); bool r = p->open(cfg.gameDir + "/Bundle/bundleMain.mbundle"); rlog("second screen: %zu pictures%s", p->d.size(), r ? "" : " (cannot read the bundle)"); }
  auto it = p->d.find(name); if (it == p->d.end()) return false;
  int t; u64 n, at_; if (!p->head(it->second.first, t, n, at_) || n < 64 || n > (64u << 20)) return false;
  std::vector<u8> x(n); if (!p->rd(at_, x.data(), n)) return false;
  auto find = [&](const char* s) -> size_t { for (size_t i = 0; i + 4 <= x.size() && i < 8192; i += 4) if (!memcmp(&x[i], s, 4)) return i; return 0; };
  size_t a = find("PIXL"), b = find("DESC"); if (!a || !b || a + 0x40 > n) return false;
  u32 fmt; memcpy(&fmt, &x[a + 0x1c], 4); memcpy(&w, &x[a + 0x24], 4); memcpy(&h, &x[a + 0x28], 4); b += 16;
  if (w < 4 || h < 4 || w > 4096 || h > 4096) return false;
  px.assign((size_t)w * h * 4, 0);
  if (fmt == 0xb01) { if (b + px.size() > n) return false; memcpy(px.data(), &x[b], px.size()); return true; }
  if (fmt != 0x2001 || b + (size_t)w * h > n) return false;
  for (int y = 0; y < h / 4; y++) for (int c = 0; c < w / 4; c++) bcdec_bc7(&x[b + ((size_t)y * (w / 4) + c) * 16], &px[((size_t)y * 4 * w + c * 4) * 4], w * 4);
  return true;
}

// ---- pictures made ready for the second screen: turned upright, cut to what is visible when asked, and enlarged smoothly.
// The originals are small (32 to 512 pixels), so they are enlarged here with a sharp cubic filter instead of on the screen.
static std::vector<float> enlarge(const std::vector<float>& a, int w, int h, int k, bool across) {
  int W = across ? w * k : w, H = across ? h : h * k; std::vector<float> o((size_t)W * H * 4);
  for (int d = 0; d < (across ? W : H); d++) {
    float c = (d + 0.5f) / k - 0.5f; int i = (int)std::floor(c); float t = c - i, B = 0.0f, C = 0.6f, wt[4];
    for (int j = 0; j < 4; j++) { float x = std::fabs(t - (j - 1)); wt[j] = x < 1 ? ((12 - 9 * B - 6 * C) * x * x * x + (-18 + 12 * B + 6 * C) * x * x + 6 - 2 * B) / 6 : x < 2 ? ((-B - 6 * C) * x * x * x + (6 * B + 30 * C) * x * x + (-12 * B - 48 * C) * x + 8 * B + 24 * C) / 6 : 0; }
    for (int e = 0; e < (across ? H : W); e++) {
      float* q = &o[(across ? (size_t)e * W + d : (size_t)d * W + e) * 4];
      for (int j = 0; j < 4; j++) { int s = std::clamp(i + j - 1, 0, (across ? w : h) - 1); const float* v = &a[(across ? (size_t)e * w + s : (size_t)s * w + e) * 4]; for (int z = 0; z < 4; z++) q[z] += v[z] * wt[j]; }
    }
  }
  return o;
}
// out: width, height, then the visible part (left, top, right, bottom) and ARGB pixels
bool comp_art(const std::string& name, bool trim, int times, std::vector<int>& out) {
  int w, h; std::vector<u8> px; if (!comp_picture(name, w, h, px)) return false;
  int W = h, H = w; std::vector<u8> up((size_t)W * H * 4);  // quarter turn counter-clockwise
  for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) memcpy(&up[((size_t)y * W + x) * 4], &px[((size_t)x * w + (w - 1 - y)) * 4], 4);
  int l = W, t = H, r = 0, b = 0;
  for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) if (up[((size_t)y * W + x) * 4 + 3] > 24) { l = std::min(l, x); t = std::min(t, y); r = std::max(r, x + 1); b = std::max(b, y + 1); }
  if (l >= r) { l = t = 0; r = W; b = H; }
  int cx = 0, cy = 0, cw = W, ch = H;
  if (trim) { cx = std::max(0, l - 1); cy = std::max(0, t - 1); cw = std::min(W, r + 1) - cx; ch = std::min(H, b + 1) - cy; }
  std::vector<float> f((size_t)cw * ch * 4);
  for (int y = 0; y < ch; y++) for (int x = 0; x < cw; x++) { const u8* s = &up[((size_t)(y + cy) * W + x + cx) * 4]; float a = s[3] / 255.f; float* q = &f[((size_t)y * cw + x) * 4]; for (int z = 0; z < 3; z++) q[z] = s[z] * a; q[3] = s[3]; }
  while (times > 1 && (cw * times > 1536 || ch * times > 1536)) times--;
  if (times > 1) { f = enlarge(f, cw, ch, times, true); f = enlarge(f, cw * times, ch, times, false); cw *= times; ch *= times; }
  else times = 1;
  out.resize((size_t)cw * ch + 6); out[0] = cw; out[1] = ch; out[2] = (l - cx) * times; out[3] = (t - cy) * times; out[4] = (r - cx) * times; out[5] = (b - cy) * times;
  for (size_t i = 0; i < (size_t)cw * ch; i++) {
    float a = std::clamp(f[i * 4 + 3], 0.f, 255.f); u32 c = (u32)(a + 0.5f) << 24;
    for (int z = 0; z < 3; z++) c |= (u32)(a < 1 ? 0 : std::clamp(f[i * 4 + z] * 255.f / a, 0.f, 255.f) + 0.5f) << (16 - 8 * z);
    out[i + 6] = (int)c;
  }
  return true;
}
