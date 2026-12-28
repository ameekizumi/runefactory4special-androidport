// Per-ID text patch: a mod can replace single entries of a game text archive (rf3mc.eng, ...) without shipping the
// whole file. The patch file (rf4s-text.txt of the mods, passed as textpatch=<path>) looks like:
//
//   # comment
//   count = 113348            # selects the archive by its number of entries (the main text archive rf3mc has 113348)
//   123 = Halo, dunia         # entry id = new text (\n for a new line)
//
// How it works: the game loads a text archive into guest memory; its layout is the game's TEXT format:
//   "TEXT", u32 count, then count x { u32 length, u32 offset } (offset from the start of the archive), then the strings.
// The runtime waits until an archive with the selected entry count is loaded, then for every patched id allocates the
// new text in the guest heap (after the archive, so offset = newAddress - archiveBase is positive) and rewrites the
// entry's length and offset. Nothing is changed on disk and no game function is hooked.
#include "rt.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <strings.h>
#include <string>
#include <vector>

namespace {
struct Patch { u32 id; std::string text; };
std::vector<Patch> g_patch;
std::vector<u32> g_counts;   // entry counts of the archives to patch (default: the first patch block's count)
u32 g_countWanted = 0;
bool g_loaded = false;
int g_attempts = 0;

size_t encode(const std::string& s, std::string& out) {
  out.clear();
  for (size_t i = 0; i < s.size(); i++) {
    if (s[i] == '\\' && i + 1 < s.size()) {
      char c = s[++i];
      if (c == 'n') out.push_back('\n'); else if (c == 't') out.push_back('\t'); else out.push_back(c);
    } else out.push_back(s[i]);
  }
  return out.size();
}

bool looksLikeArchive(u64 p, u32 count) {
  if (!greadable(p) || !greadable(p + 8 + (u64)count * 8 - 1)) return false;
  const u8* h = (const u8*)p;
  if (memcmp(h, "TEXT", 4)) return false;
  if (*(u32*)(p + 4) != count) return false;
  // entries must stay inside a window and start after the table
  u64 minOff = 8 + (u64)count * 8;
  for (u32 k : {0u, count / 2, count - 1}) {
    u32 len = *(u32*)(p + 8 + (u64)k * 8), off = *(u32*)(p + 12 + (u64)k * 8);
    if (off < minOff || off > 0x20000000) return false;
    if (len > 0x100000) return false;
    if (len && !greadable(p + off + len - 1)) return false;
  }
  return true;
}

int applyTo(u64 base, u32 count) {
  int n = 0;
  for (auto& q : g_patch) {
    if (q.id >= count) continue;
    std::string t; size_t len = encode(q.text, t);
    u64 entry = base + 8 + (u64)q.id * 8;
    u32 oldOff = *(u32*)(entry + 4);
    u64 dst = (u64)galloc(len + 1, 16);
    if (!dst) continue;
    memcpy((void*)dst, t.c_str(), len + 1);
    i64 diff = (i64)dst - (i64)base;
    if (diff > 0 && diff < 0x7fffffff) {
      *(u32*)(entry) = (u32)len;              // length
      *(u32*)(entry + 4) = (u32)diff;         // offset from the archive start -> the new string
      n++;
    } else {
      // the heap string ended up before the archive: only an in-place overwrite shorter/equal to the old text works
      u32 oldLen = *(u32*)entry;
      if (len <= oldLen) { memcpy((void*)(base + oldOff), t.c_str(), len); *(u32*)entry = (u32)len; n++; }
    }
  }
  return n;
}
}  // namespace

void textpatch_load(const char* path) {
  g_patch.clear(); g_counts.clear(); g_countWanted = 0; g_loaded = false; g_attempts = 0;
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) { rlog("textpatch: cannot open %s", path); return; }
  char line[4096];
  while (fgets(line, sizeof line, f)) {
    char* p = line;
    while (*p == ' ' || *p == '\t') p++;
    char* e = p + strlen(p);
    while (e > p && (e[-1] == '\n' || e[-1] == '\r')) *--e = 0;
    if (!*p || *p == '#') continue;
    char* eq = strchr(p, '=');
    if (!eq) { rlog("textpatch: bad line: %s", p); continue; }
    *eq = 0;
    char* val = eq + 1;
    while (*val == ' ' || *val == '\t') val++;
    while (eq > p && (eq[-1] == ' ' || eq[-1] == '\t')) *--eq = 0;
    if (!strcasecmp(p, "count")) {
      u32 c = (u32)strtoul(val, nullptr, 0);
      if (c) { if (!g_countWanted) g_countWanted = c; g_counts.push_back(c); }
      continue;
    }
    if (strcasecmp(p, "file") == 0 || strcasecmp(p, "name") == 0) continue;   // label only (informational)
    u32 id = (u32)strtoul(p, nullptr, 0);
    g_patch.push_back({id, val});
  }
  fclose(f);
  if (g_patch.empty() || g_counts.empty()) { rlog("textpatch: nothing to patch (need count= and ids)"); return; }
  g_loaded = true;
  rlog("textpatch: %zu entry patch(es) for archive count %u", g_patch.size(), g_counts[0]);
}

// Called once per frame (cheap); scans the guest heap for an archive with the selected entry count until found.
void textpatch_tick() {
  if (!g_loaded || g_attempts > 4000) return;
  size_t used = gheapUsed();
  if (used < 1024) return;
  // the game's heap (Windows malloc is galloc): the arena of rt_core galloc
  const u64 base = 0x200000000ull;
  static u32 doneMask = 0;
  for (size_t ci = 0; ci < g_counts.size(); ci++) {
    if (doneMask >> ci & 1) continue;
    u32 count = g_counts[ci];
    // scan every 16 bytes for the TEXT header with this count
    u64 found = 0;
    for (u64 p = base; p + 8 <= base + used; p += 16) {
      if (!greadable(p)) break;
      const u8* h = (const u8*)p;
      if (h[0] != 'T' || h[1] != 'E' || h[2] != 'X' || h[3] != 'T') continue;
      if (*(u32*)(p + 4) != count) continue;
      if (!looksLikeArchive(p, count)) continue;
      found = p; break;
    }
    if (found) {
      int n = applyTo(found, count);
      doneMask |= 1u << ci;
      rlog("textpatch: %d entry(ies) applied into the archive with %u entries at %llx", n, count, (unsigned long long)found);
    }
  }
  g_attempts++;
  if (doneMask == (u32)((1ull << g_counts.size()) - 1)) g_loaded = false;   // all archives patched
}
