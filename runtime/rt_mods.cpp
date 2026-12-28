// Runtime mods: small behaviours a mod can switch on without the app having them built in.
// A mod .zip may contain a text file rf4s-runtime.txt (the app joins the enabled mods into one file and passes it
// as the argument rtmods=<path>). With no such mod the app does nothing at all.
//
// Line syntax (one rule per line, '#' starts a comment, tokens are space separated):
//   teleport_far slots=<i>[,<j>...] tiles=<n> when=<mapchange|always> [gap=<tiles>]
//     The party actors g_playerActor[slot] (0 = player, 1..4 = companions) listed in slots are moved onto the
//     player's world position when they are farther away than <n> map tiles (1 tile = 8 script units = 8 << 12).
//     when=mapchange: only for a few seconds after the player's map id (player actor +0x54) changes.
//     when=always  : checked about 5 times a second, all the time.
//     gap=<k> (default 1): instead of the player's own tile the companion is put on a neighbouring tile
//       (+k, -k, +2k, -2k tiles along x, so the two extra companions never share the player's tile).
#include "rt.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {
struct Rule {
  std::vector<int> slots;
  i64 limit2 = 0;      // (tiles * 8 << 12)^2
  int when = 1;        // 0 = always, 1 = mapchange
  i64 gap = 0x8000;    // tiles offset from the player (1 tile = 8 script units = 0x8000 world)
  u32 lastMap = 0;     // last player map id seen
  int hold = 0;        // frames left in the after-map-change window
};
std::vector<Rule> g_rules;
bool g_logged = false;
unsigned g_frames = 0;

u64 actorAt(int idx) {
  u64 a = Recomp::BASE + 0xe15078 + 8 * (u64)idx;   // g_playerActor[idx]
  u64 p = *(u64*)a;
  return p && !(p & 3) && greadable(p) ? p : 0;
}
int& i32(u64 p, u64 off) { return *(int*)(p + off); }
}  // namespace

void rtmods_load(const char* path) {
  g_rules.clear();
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) { rlog("rtmods: cannot open %s", path); return; }
  char line[1024];
  while (fgets(line, sizeof line, f)) {
    char* p = line;
    while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p);
    while (e > p && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ' || e[-1] == '\t')) *--e = 0;
    if (!*p || *p == '#') continue;
    char op[64] = "";
    if (sscanf(p, "%63s", op) != 1 || strcmp(op, "teleport_far") != 0) {
      rlog("rtmods: unknown rule: %s", p); continue;
    }
    Rule r;
    bool ok = true;
    for (char* tok = p + strlen(op); *tok;) {
      while (*tok == ' ') tok++;
      if (!*tok) break;
      char key[32] = "", val[256] = "";
      if (sscanf(tok, "%31[^=]=%255s", key, val) != 2) { ok = false; break; }
      while (*tok && *tok != ' ') tok++;
      if (!strcmp(key, "slots")) {
        char* sv = nullptr;
        for (char* s = strtok_r(val, ",", &sv); s; s = strtok_r(nullptr, ",", &sv)) {
          int v = atoi(s);
          if (v >= 0 && v <= 4 && (int)r.slots.size() < 5) r.slots.push_back(v);
        }
      } else if (!strcmp(key, "tiles")) {
        double t = atof(val); if (t <= 0) t = 8;
        i64 lim = (i64)(t * 8.0 * 4096.0);
        r.limit2 = lim * lim;
      } else if (!strcmp(key, "when")) {
        r.when = !strcmp(val, "always") ? 0 : 1;
      } else if (!strcmp(key, "gap")) {
        double g = atof(val); r.gap = (i64)(g * 8.0 * 4096.0);
      }
    }
    if (!ok || r.slots.empty() || !r.limit2) { rlog("rtmods: bad rule: %s", p); continue; }
    g_rules.push_back(r);
  }
  fclose(f);
  rlog("rtmods: %zu runtime mod rule(s) from %s", g_rules.size(), path);
}

void rtmods_tick() {
  if (g_rules.empty()) return;
  u64 p = actorAt(0);
  if (!p) return;
  g_frames++;
  int px = i32(p, 0x58), py = i32(p, 0x5c), pz = i32(p, 0x60);
  u32 map = (u32)(*(u16*)(p + 0x54));
  for (auto& r : g_rules) {
    bool due;
    if (r.when == 0) due = g_frames % 12 == 0;
    else {
      if (map != r.lastMap) { r.lastMap = map; r.hold = 90; }  // ~1.5 s after the map id changed
      if (r.hold > 0) { r.hold--; due = g_frames % 6 == 0; } else due = false;
    }
    if (!due) continue;
    int k = 0;
    for (int s : r.slots) {
      if (s == 0) continue;
      int ord = k++;
      u64 a = actorAt(s);
      if (!a) continue;
      i64 dx = (i64)i32(a, 0x58) - px, dy = (i64)i32(a, 0x5c) - py;
      if (dx * dx + dy * dy <= r.limit2) continue;
      // next to the player, never on the player's own tile (a companion standing on the player cannot be talked to)
      i64 off = ((ord & 1) ? -1 : 1) * r.gap * (ord / 2 + 1);
      i32(a, 0x58) = (int)((i64)px + off); i32(a, 0x5c) = py; i32(a, 0x60) = pz;
      if (!g_logged || g_frames % 60 == 0)
        rlog("dbg: rtmod teleport_far: actor %d char=%d dx=%lld dy=%lld -> player%+lld (when=%s)", s, i32(a, 8),
             (long long)dx, (long long)dy, (long long)off, r.when ? "mapchange" : "always");
      g_logged = true;
    }
  }
}
