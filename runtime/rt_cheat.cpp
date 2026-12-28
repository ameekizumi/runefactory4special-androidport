// Cheats for the Android Back menu. They work at the same places of the Steam program as FLiNG's "Plus 27" PC trainer:
// a few spots in the translated code ask here first (Recomp::hooks), and some values are kept up to date between two frames.
// A spot costs nothing while its cheat is off, and is left out when the program at that address is not the expected one.
#include "rt.h"
#include <algorithm>
#include <atomic>
#include <mutex>
enum {  // the numbers Cheats.java uses
  GOD, HP, RP, ALLY_HP, FREEZE, DAY_SPEED, GAME_SPEED, ONE_HIT, DAMAGE, KEEP_ITEMS, FODDER, WATER, EXP_MAX, EXP, SKILL_MAX, SKILL, NPC_MAX, NPC, MONSTER_MAX, MONSTER,
  MONEY, POINTS, LUMBER, STONE, COMPOST, TOURISTS, ITEM, COUNT
};
static const int PERCENT = 1 << DAY_SPEED | 1 << GAME_SPEED | 1 << DAMAGE | 1 << EXP | 1 << SKILL | 1 << NPC | 1 << MONSTER;  // 100 = unchanged
static std::atomic<int> g_val[COUNT], g_edit[COUNT];  // g_edit: value + 1 that still has to be written, 0 = nothing
static bool init = [] { for (int i = 0; i < COUNT; i++) g_val[i] = PERCENT >> i & 1 ? 100 : 0; return true; }();

static u64 g(u32 r) { return Recomp::BASE + r; }
template <class T> static T& at(u64 a) { return *(T*)a; }
static u64 ptr(u64 a) { u64 p = at<u64>(a); return !(p & 3) && greadable(p) ? p : 0; }
static bool title() { return at<u32>(g(0xe94f6c)) & 0x40000; }
static u64 player() {
  u64 p = at<u32>(g(0xe94f6c)) & 0x441000 ? 0 : ptr(g(0xe15078)), s = p ? ptr(p + 0x130) : 0;
  return s && at<int>(s + 8) > 0 ? p : 0;
}

// The backpack item the cursor was on last, 0 when there is none (any more)
static u64 g_item;
static u64 item() {
  u64 inv = ptr(g(0xe6eed0)), box = inv ? ptr(inv + 8) : 0, it = box ? ptr(box) : 0;
  int n = box ? at<u16>(box + 8) : 0;
  if (!it || n > 100 || g_item < it || g_item >= it + n * 48 || (g_item - it) % 48) return 0;
  u16 w = at<u16>(g_item);
  return (w & 0x7ff) && w >= 0x800 ? g_item : 0;
}

// ---- spots in the program
enum { H_GOD, H_DAMAGE, H_DAY, H_ITEM, H_KEEP, H_EXP, H_SKILL, H_NPC, H_MONSTER, H_ALLY, H_REC_ADD, H_REC_FULL, H_REC_HOST, H_REC_NPC, H_COUNT };
struct Spot { u32 rva, skip; const char* bytes; int n; };
static const Spot SPOTS[H_COUNT] = {
  {0xa2b28, 0xa2b7d, "\x81\x7f\x50\x00\x40\xfd\xff", 7},  // an attack (rdi) is about to be compared with a target (rbx)
  {0x95bb3, 0, "\x41\x8b\xdf\x44\x8b\x4f\x10", 7},        // r15d = strength of a hit by r14
  {0x19bdbc, 0, "\x01\x03\x48\x8b\xcb", 5},               // eax = time that passes in this frame, with 12 fraction bits
  {0x48a9a, 0, "\x0f\xb7\x01\x48\x8b\xd9", 6},            // rcx = the item the cursor is on
  {0x461c7, 0, "\x41\x2b\xc2", 3},                        // r10d = how many are taken from a pile
  {0xb288f, 0, "\x03\xcf", 2},                            // edi = experience gained
  {0xb3e9d, 0, "\x8d\x0c\x07", 3},                        // edi = skill experience gained
  {0x225eaf, 0, "\x0f\xb7\xf1\x66\x83\xf9\x16", 7},       // r15d = friendship gained with a villager
  {0x1e4123, 0, "\x03\xc8", 2},                           // ecx = friendship gained with a monster
  {0x16400c, 0, "\x8b\x08\x39\x4b\x20", 5},               // rax = values of a companion
  {0x1ea0e2, 0, "\x66\x83\xff\x30\x72\x14", 6},           // diagnostic: companion add path, cl = slot, di = char id
  {0x1ea03d, 0, "\x33\xc9\x48\x89\x74\x24\x50", 7},       // diagnostic: party full, dismissing companion 1
  {0x212340, 0, "\x48\x83\xec\x28\x48\x8b\x05", 6},       // diagnostic: script RecruitHostNpcToParty
  {0x212090, 0, "\x48\x83\xec\x28\x48\x85\xd2", 6},       // diagnostic: script RecruitNpcToParty
};
static u32* g_on;
static u32 g_found;
void cheat_hooks(Recomp& r) {  // before the translation
  for (int i = 0; i < H_COUNT; i++) {
    const Spot& s = SPOTS[i];
    bool ok = s.rva + s.n <= r.image.size() && !memcmp(&r.image[s.rva], s.bytes, s.n);
    if (ok) { r.hooks.push_back({s.rva, s.skip, (u32)i}); g_found |= 1u << i; } else rlog("cheats: spot %x is different in this version of the game", s.rva);
  }
}
static void update();
u32* cheat_flags() { if (!g_on) { g_on = (u32*)galloc(64, 64); update(); } return g_on; }
static void update() {
  auto v = [](int i) { return g_val[i].load(); };
  bool on[H_COUNT] = {};
  on[H_GOD] = v(GOD); on[H_DAMAGE] = v(ONE_HIT) || v(DAMAGE) != 100; on[H_DAY] = v(FREEZE) || v(DAY_SPEED) != 100; on[H_ITEM] = true;
  on[H_KEEP] = v(KEEP_ITEMS); on[H_EXP] = v(EXP_MAX) || v(EXP) != 100; on[H_SKILL] = v(SKILL_MAX) || v(SKILL) != 100;
  on[H_NPC] = v(NPC_MAX) || v(NPC) != 100; on[H_MONSTER] = v(MONSTER_MAX) || v(MONSTER) != 100; on[H_ALLY] = v(ALLY_HP);
  on[H_REC_ADD] = on[H_REC_FULL] = on[H_REC_HOST] = on[H_REC_NPC] = true;  // diagnostics for the party mod (log only)
  for (int i = 0; i < H_COUNT; i++) cheat_flags()[i] = on[i];
}
// Gains only: losses stay as they are. most = what a "max" cheat gives in one go; the game limits the total itself
static int gain(int n, int maxId, int id, int most) {
  if (n <= 0) return n;
  if (g_val[maxId]) return most;
  return (int)std::min<i64>((i64)n * g_val[id] / 100, most);
}
void cheat_hook(Ctx* c, u32 i) {
  enum { AX, CXR, DX, BX, SP, BP, SI, DI };
  c->skip = 0;
  if (title()) return;
  u64* r = c->gpr;
  switch (i) {
    case H_GOD: if (u64 p = player()) c->skip = r[BX] == p; break;
    case H_DAMAGE: if (u64 p = player()) if (r[14] == p) r[15] = (u32)gain((int)r[15], ONE_HIT, DAMAGE, 9999999); break;
    case H_DAY: {
      static int rest = 0;
      int step = (int)(u32)r[AX];
      if (g_val[FREEZE]) step = 0;
      else if (step > 0) { i64 t = (i64)step * g_val[DAY_SPEED] + rest; step = (int)(t / 100 >> 12) << 12; rest = (int)(t - (i64)step * 100); }  // whole units only, the rest counts later
      r[AX] = (u32)step; break;
    }
    case H_ITEM: g_item = r[CXR]; break;
    case H_KEEP: r[10] = 0; break;
    case H_EXP: r[DI] = (u32)gain((int)r[DI], EXP_MAX, EXP, 99999999); break;
    case H_SKILL: r[DI] = (u32)gain((int)r[DI], SKILL_MAX, SKILL, 99999999); break;
    case H_NPC: r[15] = (u32)gain((int)r[15], NPC_MAX, NPC, 9999999); break;
    case H_MONSTER: r[CXR] = (u32)gain((int)r[CXR], MONSTER_MAX, MONSTER, 9999999); break;
    case H_ALLY: if (at<int>(r[AX]) > 0 && at<int>(r[AX] + 8) > 0) at<int>(r[AX]) = at<int>(r[AX] + 8); break;
    case H_REC_ADD: {  // a companion is being added into this slot
      int n = 0;
      for (int k = 0; k < 5; k++) { u64 p = at<u64>(g(0xe15078) + 8 * k); if (p && !(p & 3) && greadable(p)) n++; }
      rlog("dbg: recruit add slot=%d char=%d party(arrays)=%d", (int)(r[CXR] & 0xff), (int)(r[DI] & 0xffff), n);
      break;
    }
    case H_REC_FULL: rlog("dbg: recruit PARTY FULL path -> dismiss companion 1"); break;
    case H_REC_HOST: rlog("dbg: script op RecruitHostNpcToParty"); break;
    case H_REC_NPC: rlog("dbg: script op RecruitNpcToParty"); break;
  }
}

// ---- values
struct Value { int id; u32 rva; int most; };
static const Value VALUES[] = {{MONEY, 0xe94fa0, 2000000000}, {POINTS, 0xe9ac08, 99999}, {LUMBER, 0xe94fa4, 50000}, {STONE, 0xe94fa8, 50000}, {COMPOST, 0xe94fac, 50000}, {TOURISTS, 0xe9ac0c, 99999999}};
// Party mod support: companions in slots 2 and 3 (beyond the 2 slots the game itself saves and restores when a map
// loads) can be left at stale coordinates. Every 12 frames a companion farther than 8 map tiles from the player
// (one tile = 8 script units = 8 << 12 fixed point) is moved onto the player's position.
static void party_fix(u64 p) {
  static int tick = 0;
  if (++tick % 12) return;
  int px = at<int>(p + 0x58), py = at<int>(p + 0x5c), pz = at<int>(p + 0x60);
  for (int slot = 2; slot < 4; slot++) {
    u64 a = ptr(g(0xe15078) + 8 * (slot + 1));  // g_playerActor[slot + 1]; 3 and 4 are the extra two companions
    if (!a) continue;
    int ax = at<int>(a + 0x58), ay = at<int>(a + 0x5c);
    i64 dx = (i64)ax - px, dy = (i64)ay - py;
    const i64 LIM = (i64)0x40000;  // 8 tiles
    if (dx * dx + dy * dy <= LIM * LIM) continue;
    at<int>(a + 0x58) = px; at<int>(a + 0x5c) = py; at<int>(a + 0x60) = pz;
    rlog("dbg: party fix: slot %d char=%d was dx=%lld dy=%lld -> moved to the player", slot + 1, at<int>(a + 8), (long long)dx, (long long)dy);
  }
}
static bool g_known;  // all spots fit, so the addresses of the values do too
void cheat_tick() {  // on the game's own thread between two frames
  g_known = (g_found & ((1u << (H_ALLY + 1)) - 1)) == ((1u << (H_ALLY + 1)) - 1);
  u64 p = g_known ? player() : 0;
  if (!p) return;
  party_fix(p);
  u64 s = ptr(p + 0x130);
  if (g_val[HP] && at<int>(s) > 0) at<int>(s) = at<int>(s + 8);
  if (g_val[RP]) at<int>(s + 4) = at<int>(s + 12) << 12;
  if (g_val[FODDER]) if (u64 f = ptr(g(0xe9abe0))) at<u16>(f + 0xfc) = 50000;
  if (g_val[WATER]) if (u64 w = ptr(p + 0x1a8)) if (at<u8>(w + 0x740)) at<u8>(w + 0x73f) = at<u8>(w + 0x740);
  if (int n = g_edit[ITEM].exchange(0)) if (u64 i = item()) at<u16>(i) = (u16)((at<u16>(i) & 0x7ff) | std::clamp(n - 1, 1, 9) << 11);
  for (auto& v : VALUES) if (int n = g_edit[v.id].exchange(0)) at<int>(g(v.rva)) = std::clamp(n - 1, 0, v.most);
}
void cheat_set(int id, int v) {
  if (id < 0 || id >= COUNT) return;
  if (id >= MONEY) g_edit[id] = v < 0 ? 0 : v + 1; else g_val[id] = v;
  update();
  rlog("cheat %d = %d", id, v);
}
// The cheats chosen on the start screen: "id:value,id:value". Only switches and speeds, as no game is loaded yet
void cheat_start(const char* list) {
  int id, v, n;
  while (sscanf(list, "%d:%d%n", &id, &v, &n) == 2) {
    if (id >= 0 && id < MONEY) cheat_set(id, v);
    list += n;
    if (*list++ != ',') break;
  }
}
// Switches and speeds: the setting. Values: what the game has now, -1 when no game is loaded
int cheat_get(int id) {
  if (id < 0 || id >= COUNT) return -1;
  if (id < MONEY) return g_val[id];
  if (int n = g_edit[id]) return n - 1;
  if (!g_known || !player()) return -1;
  if (id == ITEM) { u64 i = item(); return i ? at<u16>(i) >> 11 : -1; }
  for (auto& v : VALUES) if (v.id == id) return at<int>(g(v.rva));
  return -1;
}

// Faster than normal: the game makes more pictures than the screen can show, and showing one waits for the screen. So only some are shown
bool cheat_show() {
  static int due = 0;
  int sp = g_val[GAME_SPEED];
  if (sp <= 100) { due = 0; return true; }
  if ((due += 100) < sp) return false;
  due -= sp;
  return true;
}

// ---- the clock the game sees
i64 cheat_clock(i64 t) {
  static std::mutex m; static i64 real = t, game = t;
  std::lock_guard<std::mutex> l(m);
  bool film = g_known && at<int>(g(0xdca390)) > 0;
  if (t > real) { game += film ? t - real : (t - real) * g_val[GAME_SPEED] / 100; real = t; }
  return game;
}
