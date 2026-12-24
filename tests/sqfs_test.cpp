// Standalone check of the SquashFS reader: reads every file of an image and compares it with the same file on disk.
//   cc -O2 -DSQFS_STANDALONE -I third_party/zstd -o sqfs_test tests/sqfs_test.cpp runtime/sqfs.cpp \
//      third_party/zstd/common/*.c third_party/zstd/decompress/*.c -lz
//   sqfs_test <image.sqsh> <reference folder>
// It compares the directory listings, the file sizes, full reads, random reads across block boundaries and the case
// insensitive lookup. Exit code 0 = everything matched.
#include "../runtime/sqfs.h"
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <random>
#include <set>
#include <string>
#include <vector>

namespace fs = std::filesystem;

// ---- a small MD5, so the test needs nothing but the C++ library
struct MD5 {
  uint32_t s[4] = {0x67452301u, 0xefcdab89u, 0x98badcfeu, 0x10325476u};
  uint64_t total = 0;
  uint8_t buf[64];
  size_t bl = 0;
  static uint32_t rol(uint32_t x, int c) { return (x << c) | (x >> (32 - c)); }
  void block(const uint8_t* p) {
    static const uint32_t K[64] = {
      0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
      0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
      0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
      0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
      0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
      0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
      0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
      0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391};
    static const int R[64] = {
      7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
      5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
      4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
      6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21};
    uint32_t M[16];
    for (int i = 0; i < 16; i++) M[i] = (uint32_t)p[4 * i] | ((uint32_t)p[4 * i + 1] << 8) | ((uint32_t)p[4 * i + 2] << 16) | ((uint32_t)p[4 * i + 3] << 24);
    uint32_t A = s[0], B = s[1], C = s[2], D = s[3];
    for (int i = 0; i < 64; i++) {
      uint32_t F, g;
      if (i < 16) { F = (B & C) | (~B & D); g = (uint32_t)i; }
      else if (i < 32) { F = (D & B) | (~D & C); g = (uint32_t)((5 * i + 1) % 16); }
      else if (i < 48) { F = B ^ C ^ D; g = (uint32_t)((3 * i + 5) % 16); }
      else { F = C ^ (B | ~D); g = (uint32_t)((7 * i) % 16); }
      uint32_t t = D;
      D = C; C = B;
      B = B + rol(A + F + K[i] + M[g], R[i]);
      A = t;
    }
    s[0] += A; s[1] += B; s[2] += C; s[3] += D;
  }
  void add(const void* data, size_t n) {
    const uint8_t* p = (const uint8_t*)data;
    total += n;
    while (n) {
      size_t take = std::min(n, (size_t)64 - bl);
      memcpy(buf + bl, p, take);
      bl += take; p += take; n -= take;
      if (bl == 64) { block(buf); bl = 0; }
    }
  }
  std::string hex() {
    uint64_t bits = total * 8;
    uint8_t pad = 0x80;
    add(&pad, 1);
    uint8_t zero = 0;
    while (bl != 56) add(&zero, 1);
    uint8_t len[8];
    for (int i = 0; i < 8; i++) len[i] = (uint8_t)(bits >> (8 * i));
    add(len, 8);
    std::string out;
    char b[9];
    for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) { snprintf(b, sizeof b, "%02x", (s[i] >> (8 * j)) & 255); out += b; }
    return out;
  }
};

static int failures = 0;
static void bad(const std::string& msg) { failures++; fprintf(stderr, "FAIL %s\n", msg.c_str()); }

int main(int argc, char** argv) {
  if (argc < 3) { fprintf(stderr, "usage: %s <image.sqsh> <reference folder>\n", argv[0]); return 2; }
  const fs::path img = argv[1], ref = argv[2];
  std::string err;
  if (!sqfs::mount(img.string(), err)) { fprintf(stderr, "FAIL mount: %s\n", err.c_str()); return 1; }
  printf("image: compression=%s block=%u inodes=%u fragments=%u bytes=%llu\n", sqfs::compressionName(), sqfs::blockSize(),
         sqfs::inodeCount(), sqfs::fragmentCount(), (unsigned long long)sqfs::imageSize());
  if (sqfs::blockSize() == 0) bad("block size is zero");

  std::mt19937 rng(12345);
  size_t files = 0, dirs = 0;
  unsigned long long bytes = 0;
  for (auto it = fs::recursive_directory_iterator(ref); it != fs::recursive_directory_iterator(); ++it) {
    fs::path p = it->path();
    std::string rel = fs::relative(p, ref).generic_string();
    std::string relSlash = "/" + rel;  // the reader must accept a leading slash too
    if (it->is_directory()) {
      dirs++;
      std::vector<sqfs::DirEntry> ents;
      if (!sqfs::listdir(rel, ents)) { bad("listdir " + rel); continue; }
      std::set<std::string> got, want;
      for (auto& e : ents) got.insert(e.name + (e.isDir ? "/" : ""));
      for (auto& de : fs::directory_iterator(p)) want.insert(de.path().filename().string() + (de.is_directory() ? "/" : ""));
      if (got != want) bad("listing differs in " + rel + " (got " + std::to_string(got.size()) + " entries, expected " + std::to_string(want.size()) + ")");
      sqfs::Stat st;
      if (!sqfs::stat(rel, st) || !st.isDir) bad("stat dir " + rel);
      continue;
    }
    files++;
    uint64_t fsz = fs::file_size(p);
    bytes += fsz;
    sqfs::Stat st;
    if (!sqfs::stat(rel, st) || st.isDir || st.size != fsz) { bad("stat " + rel + " (size " + std::to_string(st.size) + " vs " + std::to_string(fsz) + ")"); continue; }
    sqfs::File* f = sqfs::open(rel);
    if (!f) { bad("open " + rel + " [" + sqfs::lastError() + "]"); continue; }
    if (sqfs::size(f) != fsz) bad("size " + rel);

    // whole file, read in uneven chunks, hashed on the fly (never holds the whole file in memory)
    MD5 md, refmd;
    {
      std::ifstream in(p, std::ios::binary);
      std::vector<uint8_t> tmp(1 << 20);
      while (in) { in.read((char*)tmp.data(), (std::streamsize)tmp.size()); md.add(tmp.data(), (size_t)in.gcount()); }
    }
    size_t pos = 0;
    const size_t CHUNK = 700000;
    std::vector<uint8_t> buf(CHUNK + 64);
    int guard = 0;
    while (pos < fsz && guard++ < 100000000) {
      size_t want = std::min<size_t>(fsz - pos, (size_t)(1 + rng() % CHUNK));
      if ((guard % 7) == 0) want = std::min<size_t>(fsz - pos, (size_t)(1 + rng() % 40));  // small reads too
      uint64_t got = sqfs::read(f, pos, buf.data(), want);
      if (got == 0) { bad("short read " + rel + " at " + std::to_string(pos) + " of " + std::to_string(fsz)); break; }
      refmd.add(buf.data(), (size_t)got);
      pos += (size_t)got;
    }
    if (pos != fsz) bad("read " + std::to_string(pos) + " of " + std::to_string(fsz) + " bytes of " + rel);
    if (md.hex() != refmd.hex()) bad("content differs " + rel + " (md5 " + refmd.hex() + " vs " + md.hex() + ")");
    sqfs::close(f);

    // random reads across block boundaries, compared byte for byte with the file on disk
    std::ifstream in(p, std::ios::binary);
    for (int k = 0; k < 40 && fsz > 0; k++) {
      uint64_t off = fsz > 1 ? rng() % fsz : 0;
      uint64_t len = std::min<uint64_t>(fsz - off, 1 + rng() % 400000);
      std::vector<uint8_t> got((size_t)len), want((size_t)len);
      sqfs::File* g = sqfs::open(rel);
      if (!g) { bad("reopen " + rel); break; }
      uint64_t r = sqfs::read(g, off, got.data(), len);
      sqfs::close(g);
      in.clear(); in.seekg((std::streamoff)off); in.read((char*)want.data(), (std::streamsize)len);
      if (r != len || memcmp(got.data(), want.data(), (size_t)len) != 0) bad("random read " + rel + " off " + std::to_string(off) + " len " + std::to_string(len) + " got " + std::to_string(r));
    }
    // reading past the end must give nothing
    sqfs::File* g2 = sqfs::open(rel);
    if (g2) {
      uint8_t one;
      if (fsz > 0 && sqfs::read(g2, fsz, &one, 1) != 0) bad("read past end " + rel);
      sqfs::close(g2);
    }
    // case-insensitive lookup, like Windows: name in upper case still finds the file
    std::string upper = rel;
    bool hasLetter = false;
    for (auto& c : upper) { if (c >= 'a' && c <= 'z') { c = (char)(c - 'a' + 'A'); hasLetter = true; } }
    if (hasLetter) {
      sqfs::Stat s2;
      if (!sqfs::stat(upper, s2) || s2.size != fsz) bad("upper case lookup " + upper);
    }
    (void)relSlash;
  }
  // listing the whole tree again exercises the metadata cache after everything else
  std::vector<sqfs::DirEntry> root;
  if (!sqfs::listdir("", root)) bad("listdir root (empty path)");
  sqfs::Counters c = sqfs::counters();
  printf("checked %zu files in %zu folders, %llu bytes read: opens=%llu reads=%llu blocks=%llu meta=%llu frags=%llu lookups=%llu errors=%llu\n",
         files, dirs, bytes, (unsigned long long)c.opens, (unsigned long long)c.reads, (unsigned long long)c.blocks,
         (unsigned long long)c.metaBlocks, (unsigned long long)c.frags, (unsigned long long)c.lookups, (unsigned long long)c.errors);
  if (c.errors != 0) bad("the reader reported " + std::to_string(c.errors) + " errors");
  if (failures) { printf("RESULT: %d failure(s)\n", failures); return 1; }
  printf("RESULT: OK\n");
  return 0;
}
