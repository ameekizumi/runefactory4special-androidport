// SquashFS v4 reader (little endian): superblock, metadata blocks, inodes, directories, data blocks and fragments.
// Compiled into the runtime for the game folder (.sqsh) and also on its own for the test in tests/sqfs_test.cpp.
// Blocks are decompressed on demand and kept in small caches, so a 2.5 GB image costs only a few MB of RAM.
#include "sqfs.h"
#include <zstd.h>
#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>
#ifdef _WIN32
#include <io.h>
#include <fcntl.h>
#include <sys/stat.h>
static ssize_t pread(int fd, void* buf, size_t n, long long off) {  // only called with the image lock held
  if (_lseeki64(fd, off, SEEK_SET) < 0) return -1;
  return _read(fd, buf, (unsigned)n);
}
#define SQFS_OPEN(p) _open(p, _O_RDONLY | _O_BINARY)
#define SQFS_CLOSE(fd) _close(fd)
#define SQFS_STAT64 _stat64
#define SQFS_FSTAT _fstat64
#else
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#define SQFS_OPEN(p) ::open(p, O_RDONLY | O_CLOEXEC)
#define SQFS_CLOSE(fd) ::close(fd)
#define SQFS_STAT64 stat
#define SQFS_FSTAT fstat
#endif

#if !defined(SQFS_NO_ZLIB) && (!defined(__has_include) || __has_include(<zlib.h>))
#include <zlib.h>
#define SQFS_ZLIB 1
#endif

#ifdef SQFS_STANDALONE
#define SQFS_LOG(...) do { fprintf(stderr, "sqfs: " __VA_ARGS__); fputc('\n', stderr); } while (0)
#else
#include "rt.h"
#define SQFS_LOG(...) rlog("sqfs: " __VA_ARGS__)
#endif

namespace sqfs {
namespace {

const uint32_t MAGIC = 0x73717368u;  // "hsqs"
enum { COMP_GZIP = 1, COMP_LZMA = 2, COMP_LZO = 3, COMP_XZ = 4, COMP_LZ4 = 5, COMP_ZSTD = 6 };
const uint32_t INVALID_FRAG = 0xffffffffu;
const uint32_t UNCOMPRESSED_BIT = 1u << 24;  // data and fragment size fields
const uint16_t META_UNCOMPRESSED = 0x8000;   // metadata block header
const size_t META_MAX = 8192;                // decompressed size of one metadata block
const size_t META_CACHE_MAX = 192;           // metadata blocks kept (about 1.5 MB)
const size_t DATA_CACHE_MAX = 512;           // blocks kept: data and fragments (64 MB at 128K blocks)
const uint64_t MAX_READ_SPAN = 8u << 20;     // the most stored data one system read may span (8 MB: the card is fastest on long reads)
const uint32_t FRAG_PER_BLOCK = 512;         // 8192 / 16 fragment entries per metadata block

int g_fd = -1;
bool g_ok = false;
uint32_t g_inodes = 0, g_blockSize = 0, g_fragments = 0, g_comp = 0, g_flags = 0;
uint64_t g_rootRef = 0, g_bytesUsed = 0, g_inodeTable = 0, g_dirTable = 0, g_fragTable = 0, g_idTable = 0, g_lookupTable = 0, g_xattrTable = 0;
uint64_t g_fileSize = 0;
std::string g_lastErr;
Counters g_cnt;
ZSTD_DCtx* g_zctx = nullptr;
std::mutex g_m;

uint16_t r16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
uint32_t r32(const uint8_t* p) { return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }
uint64_t r64(const uint8_t* p) { return (uint64_t)r32(p) | ((uint64_t)r32(p + 4) << 32); }
bool ieq(char a, char b) { return a == b || tolower((unsigned char)a) == tolower((unsigned char)b); }
bool ieq(const std::string& a, const std::string& b) {
  if (a.size() != b.size()) return false;
  for (size_t i = 0; i < a.size(); i++) if (!ieq(a[i], b[i])) return false;
  return true;
}

bool fail(const std::string& why) {
  g_lastErr = why;
  g_cnt.errors++;
  if (g_cnt.errors <= 40) SQFS_LOG("error: %s", why.c_str());
  return false;
}

bool readAt(uint64_t off, void* buf, size_t n) {
  uint8_t* p = (uint8_t*)buf;
  if (n == 0) return true;
  if (off > g_fileSize || n > g_fileSize - off) return fail("read of " + std::to_string(n) + " bytes at " + std::to_string(off) + " lies outside the image (" + std::to_string(g_fileSize) + " bytes)");
  size_t want = n;
  while (n) {
    ssize_t r = pread(g_fd, p, n, (off_t)off);
    if (r <= 0) return fail("cannot read " + std::to_string(n) + " bytes at " + std::to_string(off) + ": " + strerror(errno));
    p += r; n -= (size_t)r; off += (uint64_t)r;
  }
  g_cnt.diskBytes += want;
  return true;
}

bool decompress(uint32_t comp, const uint8_t* src, size_t srcLen, uint8_t* dst, size_t dstCap, size_t& out, std::string& why) {
  if (comp == COMP_ZSTD) {
    if (!g_zctx) g_zctx = ZSTD_createDCtx();
    if (!g_zctx) { why = "cannot create the zstd decoder"; return false; }
    size_t r = ZSTD_decompressDCtx(g_zctx, dst, dstCap, src, srcLen);
    if (ZSTD_isError(r)) { why = std::string("zstd: ") + ZSTD_getErrorName(r); return false; }
    out = r;
    return true;
  }
#ifdef SQFS_ZLIB
  if (comp == COMP_GZIP) {
    uLongf dl = (uLongf)dstCap;
    int r = uncompress(dst, &dl, (const Bytef*)src, (uLong)srcLen);
    if (r != Z_OK) { why = "gzip: zlib error " + std::to_string(r); return false; }
    out = (size_t)dl;
    return true;
  }
#endif
  why = "compression " + std::to_string(comp) + " is not supported by this build";
  return false;
}

// ---- metadata blocks: 2 byte header (size in 15 bits, bit 15 = stored uncompressed) and up to 8192 bytes of data
struct MetaBlock {
  uint32_t stored = 0;  // bytes on disk after the header
  std::vector<uint8_t> data;
};
std::unordered_map<uint64_t, std::shared_ptr<MetaBlock>> g_meta;
std::deque<uint64_t> g_metaOrder;

std::shared_ptr<MetaBlock> metaLoad(uint64_t addr) {
  auto it = g_meta.find(addr);
  if (it != g_meta.end()) return it->second;
  uint8_t hdr[2];
  if (!readAt(addr, hdr, 2)) return nullptr;
  uint16_t h = r16(hdr);
  uint32_t size = h & 0x7fffu;
  bool raw = (h & META_UNCOMPRESSED) != 0;
  if (size == 0 || size > META_MAX || addr + 2 > g_fileSize || size > g_fileSize - addr - 2) {
    fail("metadata block at " + std::to_string(addr) + " has an impossible size " + std::to_string(size));
    return nullptr;
  }
  auto b = std::make_shared<MetaBlock>();
  b->stored = size;
  if (raw) {
    b->data.resize(size);
    if (!readAt(addr + 2, b->data.data(), size)) return nullptr;
  } else {
    std::vector<uint8_t> in(size);
    if (!readAt(addr + 2, in.data(), size)) return nullptr;
    b->data.resize(META_MAX);
    size_t out = 0;
    std::string why;
    if (!decompress(g_comp, in.data(), size, b->data.data(), META_MAX, out, why)) {
      fail("metadata block at " + std::to_string(addr) + ": " + why);
      return nullptr;
    }
    b->data.resize(out);
  }
  g_cnt.metaBlocks++;
  g_meta[addr] = b;
  g_metaOrder.push_back(addr);
  while (g_metaOrder.size() > META_CACHE_MAX) { g_meta.erase(g_metaOrder.front()); g_metaOrder.pop_front(); }
  return b;
}

struct MetaCur {
  uint64_t addr = 0;
  uint32_t off = 0;
  std::shared_ptr<MetaBlock> blk;
};
void metaSeek(MetaCur& c, uint64_t addr, uint32_t off) { c.addr = addr; c.off = off; c.blk = nullptr; }

// Reads n bytes of a metadata stream, crossing into the following metadata blocks when needed.
bool metaRead(MetaCur& c, void* out, size_t n) {
  uint8_t* p = (uint8_t*)out;
  while (n) {
    if (!c.blk) {
      c.blk = metaLoad(c.addr);
      if (!c.blk) return false;
    }
    auto& d = c.blk->data;
    if (c.off > d.size()) return fail("metadata offset " + std::to_string(c.off) + " lies outside a block of " + std::to_string(d.size()) + " bytes");
    if (c.off == d.size()) {  // block used up: go to the next one
      c.addr = c.addr + 2 + c.blk->stored;
      c.blk.reset();
      c.off = 0;
      continue;
    }
    size_t take = std::min<size_t>(n, d.size() - c.off);
    memcpy(p, d.data() + c.off, take);
    p += take; c.off += (uint32_t)take; n -= take;
    if (c.off == d.size()) { c.addr = c.addr + 2 + c.blk->stored; c.blk.reset(); c.off = 0; }
  }
  return true;
}

// ---- inodes
struct Inode {
  uint16_t type = 0, mode = 0;
  uint32_t mtime = 0, ino = 0;
  // directory
  uint64_t dirBlock = 0;  // absolute address of the first metadata block of the listing
  uint32_t dirOffset = 0, dirSize = 0;
  // file
  uint64_t startBlock = 0, fileSize = 0;
  uint32_t frag = INVALID_FRAG, fragOffset = 0;
  std::vector<uint32_t> blocks;  // stored size of each block, bit 24 = not compressed, 0 = hole of zeros
};
bool isDirType(uint16_t t) { return t == 1 || t == 8; }
bool isFileType(uint16_t t) { return t == 2 || t == 9; }
const char* nameOf(uint32_t comp) {
  switch (comp) {
    case COMP_GZIP: return "gzip";
    case COMP_LZMA: return "lzma";
    case COMP_LZO: return "lzo";
    case COMP_XZ: return "xz";
    case COMP_LZ4: return "lz4";
    case COMP_ZSTD: return "zstd";
    default: return "?";
  }
}

bool readFileBlocks(MetaCur& c, Inode& in) {
  uint64_t bs = g_blockSize;
  uint64_t n = in.fileSize / bs;
  if (in.frag == INVALID_FRAG && in.fileSize % bs) n++;
  if (n > (1ull << 32) / 4) return fail("file with " + std::to_string(n) + " blocks is too large");
  if (n == 0) return true;
  in.blocks.resize((size_t)n);
  std::vector<uint8_t> raw((size_t)n * 4);
  if (!metaRead(c, raw.data(), raw.size())) return false;
  for (size_t i = 0; i < (size_t)n; i++) in.blocks[i] = r32(&raw[i * 4]);
  return true;
}

bool inodeRead(uint64_t ref, Inode& in) {
  MetaCur c;
  metaSeek(c, g_inodeTable + (ref >> 16), (uint32_t)(ref & 0xffff));
  uint8_t base[16];
  if (!metaRead(c, base, 16)) return false;
  in.type = r16(base);
  in.mode = r16(base + 2);
  in.mtime = r32(base + 8);
  in.ino = r32(base + 12);
  switch (in.type) {
    case 1: {  // basic directory
      uint8_t d[16];
      if (!metaRead(c, d, 16)) return false;
      in.dirBlock = g_dirTable + r32(d);
      in.dirSize = r16(d + 8);
      in.dirOffset = r16(d + 10);
      break;
    }
    case 8: {  // extended directory
      uint8_t d[24];
      if (!metaRead(c, d, 24)) return false;
      in.dirSize = r32(d + 4);
      in.dirBlock = g_dirTable + r32(d + 8);
      in.dirOffset = r16(d + 18);
      break;
    }
    case 2: {  // basic file
      uint8_t d[16];
      if (!metaRead(c, d, 16)) return false;
      in.startBlock = r32(d);
      in.frag = r32(d + 4);
      in.fragOffset = r32(d + 8);
      in.fileSize = r32(d + 12);
      return readFileBlocks(c, in);
    }
    case 9: {  // extended file (needed above 4 GB)
      uint8_t d[40];
      if (!metaRead(c, d, 40)) return false;
      in.startBlock = r64(d);
      in.fileSize = r64(d + 8);
      in.frag = r32(d + 28);
      in.fragOffset = r32(d + 32);
      return readFileBlocks(c, in);
    }
    case 3: case 10: {  // symlink: only its length is of interest here
      uint8_t d[8];
      if (!metaRead(c, d, 8)) return false;
      in.fileSize = r32(d + 4);
      in.frag = INVALID_FRAG;
      break;
    }
    default: break;  // devices, fifos and sockets are never used by the game
  }
  if (isDirType(in.type)) {
    if (in.dirSize < 3) return fail("directory inode " + std::to_string(in.ino) + " has an impossible size " + std::to_string(in.dirSize));
    in.dirSize -= 3;  // the stored size always includes 3 extra bytes
  }
  return true;
}

// ---- directory listings: groups of a 12 byte header plus count entries (each an 8 byte header and a name)
struct DirEnt {
  std::string name;
  uint64_t ref = 0;
  uint16_t type = 0;
};

bool listInode(const Inode& d, std::vector<DirEnt>& out) {
  MetaCur c;
  metaSeek(c, d.dirBlock, d.dirOffset);
  uint32_t left = d.dirSize;
  while (left >= 12) {
    uint8_t h[12];
    if (!metaRead(c, h, 12)) return false;
    left -= 12;
    uint32_t count = r32(h) + 1;
    uint64_t startBlock = r32(h + 4);
    if (count > 65536) return fail("directory group claims " + std::to_string(count) + " entries");
    for (uint32_t i = 0; i < count; i++) {
      uint8_t e[8];
      if (left < 8) return fail("directory listing ends inside an entry");
      if (!metaRead(c, e, 8)) return false;
      left -= 8;
      uint32_t inoOff = r16(e);
      uint16_t type = r16(e + 4);
      uint32_t nameLen = (uint32_t)r16(e + 6) + 1;
      if (nameLen > 1000 || left < nameLen) return fail("directory entry has an impossible name length " + std::to_string(nameLen));
      std::string name(nameLen, '\0');
      if (!metaRead(c, &name[0], nameLen)) return false;
      left -= nameLen;
      out.push_back({name, (startBlock << 16) | inoOff, type});
    }
  }
  g_cnt.dirReads++;
  return true;
}

// Looks a path up from the root; sets found = false (and returns true) when there is no such entry.
bool lookup(const std::string& path, Inode& out, bool& found) {
  found = false;
  g_cnt.lookups++;
  Inode cur;
  if (!inodeRead(g_rootRef, cur)) return false;
  size_t i = 0;
  while (i < path.size()) {
    while (i < path.size() && path[i] == '/') i++;
    if (i >= path.size()) break;
    size_t j = path.find('/', i);
    if (j == std::string::npos) j = path.size();
    std::string part = path.substr(i, j - i);
    i = j;
    if (!isDirType(cur.type)) return true;
    std::vector<DirEnt> ents;
    if (!listInode(cur, ents)) return false;
    const DirEnt* hit = nullptr;
    for (auto& e : ents) if (e.name == part) { hit = &e; break; }
    if (!hit) for (auto& e : ents) if (ieq(e.name, part)) { hit = &e; break; }
    if (!hit) return true;
    if (!inodeRead(hit->ref, cur)) return false;
  }
  out = cur;
  found = true;
  return true;
}

// ---- data blocks: kept decompressed in a small cache, keyed by their address in the image
std::unordered_map<uint64_t, std::shared_ptr<std::vector<uint8_t>>> g_data;
std::deque<uint64_t> g_dataOrder;

std::shared_ptr<std::vector<uint8_t>> loadBlock(uint64_t addr, uint32_t sizeField, uint64_t want) {
  uint32_t stored = sizeField & 0xffffffu;
  bool raw = (sizeField & UNCOMPRESSED_BIT) != 0;
  if (stored == 0) return std::make_shared<std::vector<uint8_t>>((size_t)want, 0);  // hole of zeros (not cached: it has no address of its own)
  auto it = g_data.find(addr);
  if (it != g_data.end()) return it->second;
  auto out = std::make_shared<std::vector<uint8_t>>();
  out->assign((size_t)want, 0);
  {
    if (stored > want) {
      // a stored block can never be larger than the uncompressed block it stands for
      fail("block at " + std::to_string(addr) + " stores " + std::to_string(stored) + " bytes, more than the " + std::to_string(want) + " expected");
      return nullptr;
    }
    if (raw) {
      out->resize(stored);
      if (!readAt(addr, out->data(), stored)) return nullptr;
    } else {
      std::vector<uint8_t> in(stored);
      if (!readAt(addr, in.data(), stored)) return nullptr;
      size_t did = 0;
      std::string why;
      if (!decompress(g_comp, in.data(), stored, out->data(), (size_t)want, did, why)) {
        fail("data block at " + std::to_string(addr) + " (" + std::to_string(stored) + " bytes): " + why);
        return nullptr;
      }
      out->resize(did);
    }
    g_cnt.blocks++;
  }
  g_data[addr] = out;
  g_dataOrder.push_back(addr);
  while (g_dataOrder.size() > DATA_CACHE_MAX) { g_data.erase(g_dataOrder.front()); g_dataOrder.pop_front(); }
  return out;
}

// The 8 byte pointers of the fragment table never change: keep them (one tiny read per table block instead of one per lookup).
std::unordered_map<uint64_t, uint64_t> g_fragPtr;
bool fragmentEntry(uint32_t idx, uint64_t& addr, uint32_t& sizeField) {
  if (idx >= g_fragments) return fail("fragment " + std::to_string(idx) + " does not exist (" + std::to_string(g_fragments) + " fragments)");
  uint64_t ptrAddr = g_fragTable + (uint64_t)(idx / FRAG_PER_BLOCK) * 8;
  uint64_t ptr = 0;
  auto pit = g_fragPtr.find(ptrAddr);
  if (pit != g_fragPtr.end()) ptr = pit->second;
  else {
    uint8_t p[8];
    if (!readAt(ptrAddr, p, 8)) return false;
    ptr = r64(p);
    g_fragPtr[ptrAddr] = ptr;
  }
  MetaCur c;
  metaSeek(c, ptr, (idx % FRAG_PER_BLOCK) * 16);
  uint8_t e[16];
  if (!metaRead(c, e, 16)) return false;
  addr = r64(e);
  sizeField = r32(e + 8);
  g_cnt.frags++;
  return true;
}

void resetLocked() {
  if (g_fd >= 0) { SQFS_CLOSE(g_fd); g_fd = -1; }
  if (g_zctx) { ZSTD_freeDCtx(g_zctx); g_zctx = nullptr; }
  g_ok = false;
  g_meta.clear(); g_metaOrder.clear();
  g_data.clear(); g_dataOrder.clear();
  g_fragPtr.clear();
  g_inodes = g_blockSize = g_fragments = g_comp = g_flags = 0;
  g_rootRef = g_bytesUsed = g_inodeTable = g_dirTable = g_fragTable = g_idTable = g_lookupTable = g_xattrTable = g_fileSize = 0;
}

}  // namespace

bool mount(const std::string& path, std::string& err) {
  std::lock_guard<std::mutex> l(g_m);
  resetLocked();
  g_lastErr.clear();
  int fd = SQFS_OPEN(path.c_str());
  if (fd < 0) { err = "cannot open " + path + ": " + strerror(errno); return false; }
  struct SQFS_STAT64 st;
  if (SQFS_FSTAT(fd, &st) != 0 || !(st.st_mode & S_IFREG)) { SQFS_CLOSE(fd); err = path + " is not a file"; return false; }
  g_fd = fd;
  g_fileSize = (uint64_t)st.st_size;
  uint8_t hdr[96];
  if (!readAt(0, hdr, 96)) { err = "cannot read the superblock: " + g_lastErr; resetLocked(); return false; }
  if (r32(hdr) != MAGIC) {
    char m[32];
    snprintf(m, sizeof m, "%08x", r32(hdr));
    err = "not a SquashFS image (first bytes read: " + std::string(m) + ")";
    resetLocked();
    return false;
  }
  g_inodes = r32(hdr + 4);
  g_blockSize = r32(hdr + 12);
  g_fragments = r32(hdr + 16);
  g_comp = r16(hdr + 20);
  g_flags = r16(hdr + 24);
  uint16_t major = r16(hdr + 28), minor = r16(hdr + 30);
  g_rootRef = r64(hdr + 32);
  g_bytesUsed = r64(hdr + 40);
  g_idTable = r64(hdr + 48);
  g_xattrTable = r64(hdr + 56);
  g_inodeTable = r64(hdr + 64);
  g_dirTable = r64(hdr + 72);
  g_fragTable = r64(hdr + 80);
  g_lookupTable = r64(hdr + 88);
  const char* compName = nameOf(g_comp);
  if (major != 4) { err = "SquashFS version " + std::to_string(major) + "." + std::to_string(minor) + " is not supported (4.x is)"; resetLocked(); return false; }
  if (g_blockSize < 4096 || g_blockSize > (1u << 20) || (g_blockSize & (g_blockSize - 1))) { err = "impossible block size " + std::to_string(g_blockSize); resetLocked(); return false; }
  if (!(g_comp == COMP_ZSTD || g_comp == COMP_GZIP)) {
    err = "the image is compressed with " + std::string(compName) + "; make it again with 'zstd' (or 'gzip') so the game can read it";
    resetLocked();
    return false;
  }
#ifndef SQFS_ZLIB
  if (g_comp == COMP_GZIP) { err = "the image uses gzip blocks, but gzip support is not in this build"; resetLocked(); return false; }
#endif
  if (g_inodeTable == 0 || g_inodeTable >= g_fileSize || g_dirTable == 0 || g_dirTable >= g_fileSize) { err = "the table positions of the image are outside the file"; resetLocked(); return false; }
  if (g_fragTable && g_fragTable >= g_fileSize) { err = "the fragment table lies outside the image"; resetLocked(); return false; }
  Inode root;
  if (!inodeRead(g_rootRef, root) || !isDirType(root.type)) { err = "cannot read the root directory: " + (g_lastErr.empty() ? "not a directory" : g_lastErr); resetLocked(); return false; }
  g_ok = true;
  return true;
}

void unmount() { std::lock_guard<std::mutex> l(g_m); resetLocked(); }
bool mounted() { std::lock_guard<std::mutex> l(g_m); return g_ok; }
uint32_t blockSize() { std::lock_guard<std::mutex> l(g_m); return g_blockSize; }
uint64_t imageSize() { std::lock_guard<std::mutex> l(g_m); return g_fileSize; }
uint32_t inodeCount() { std::lock_guard<std::mutex> l(g_m); return g_inodes; }
uint32_t fragmentCount() { std::lock_guard<std::mutex> l(g_m); return g_fragments; }
Counters counters() { std::lock_guard<std::mutex> l(g_m); return g_cnt; }
std::string lastError() { std::lock_guard<std::mutex> l(g_m); return g_lastErr; }
void trim() {
  std::lock_guard<std::mutex> l(g_m);
  g_meta.clear(); g_metaOrder.clear();
  g_data.clear(); g_dataOrder.clear();
  SQFS_LOG("block caches dropped while in background");
}
const char* compressionName() { std::lock_guard<std::mutex> l(g_m); return nameOf(g_comp); }

bool stat(const std::string& path, Stat& out) {
  std::lock_guard<std::mutex> l(g_m);
  if (!g_ok) return false;
  Inode in;
  bool found = false;
  if (!lookup(path, in, found) || !found) return false;
  out.isDir = isDirType(in.type);
  out.size = isFileType(in.type) || in.type == 3 || in.type == 10 ? in.fileSize : 0;
  out.mtime = in.mtime;
  return true;
}

bool listdir(const std::string& path, std::vector<DirEntry>& out) {
  std::lock_guard<std::mutex> l(g_m);
  if (!g_ok) return false;
  Inode dir;
  bool found = false;
  if (!lookup(path, dir, found) || !found || !isDirType(dir.type)) return false;
  std::vector<DirEnt> ents;
  if (!listInode(dir, ents)) return false;
  for (auto& e : ents) {
    DirEntry d;
    d.name = e.name;
    d.isDir = isDirType(e.type);
    Inode in;
    if (inodeRead(e.ref, in)) {
      d.mtime = in.mtime;
      if (!d.isDir && isFileType(in.type)) d.size = in.fileSize;
    }
    out.push_back(d);
  }
  return true;
}

struct File {
  Inode in;
  std::vector<uint64_t> addr;  // address of every block in the image, worked out on the first read
  std::mutex m;
};

// Makes blocks [first..last] of the file available in the block cache. The stored bytes of neighbouring blocks sit
// next to each other in the image, so every run of missing blocks is fetched with ONE system read (the card and the
// FUSE layer are far faster on long reads: 8 MB at once instead of eight 1 MB reads) and decompressed from memory.
// Only the blocks this read really needs are fetched: nothing is read ahead, because the game jumps around in its big
// bundle file and a wasted 1 MB window cost far more than it saved.
bool loadBlocks(File* f, size_t first, size_t last) {
  const Inode& in = f->in;
  size_t i = first;
  while (i <= last) {
    if (in.blocks[i] == 0) { i++; continue; }  // hole of zeros: nothing stored
    uint64_t a = f->addr[i];
    if (g_data.find(a) != g_data.end()) { i++; continue; }
    uint32_t stored = in.blocks[i] & 0xffffffu;
    size_t j = i;
    uint64_t lo = a, hi = a + stored;
    while (j + 1 <= last) {
      size_t k = j + 1;
      if (in.blocks[k] == 0) break;
      uint64_t a2 = f->addr[k];
      uint32_t st2 = in.blocks[k] & 0xffffffu;
      if (a2 != hi || hi + st2 - lo > MAX_READ_SPAN) break;
      hi += st2; j = k;
    }
    std::vector<uint8_t> raw((size_t)(hi - lo));
    if (!readAt(lo, raw.data(), raw.size())) return false;
    for (size_t k = i; k <= j; k++) {
      if (in.blocks[k] == 0) continue;
      uint64_t ak = f->addr[k];
      if (g_data.find(ak) != g_data.end()) continue;
      uint32_t st = in.blocks[k] & 0xffffffu;
      bool rawBlock = (in.blocks[k] & UNCOMPRESSED_BIT) != 0;
      uint64_t want = g_blockSize;
      if (k + 1 == in.blocks.size() && in.frag == INVALID_FRAG) want = in.fileSize - (uint64_t)k * g_blockSize;
      if (st > want) continue;  // let loadBlock() report the corrupt size when it is asked for that block
      auto out = std::make_shared<std::vector<uint8_t>>();
      out->assign((size_t)want, 0);
      if (rawBlock) {
        out->resize(st);
        memcpy(out->data(), raw.data() + (size_t)(ak - lo), st);
      } else {
        size_t did = 0;
        std::string why;
        if (!decompress(g_comp, raw.data() + (size_t)(ak - lo), st, out->data(), (size_t)want, did, why)) continue;  // loadBlock() reports it
        out->resize(did);
      }
      g_cnt.blocks++;
      g_data[ak] = out;
      g_dataOrder.push_back(ak);
    }
    i = j + 1;
  }
  while (g_dataOrder.size() > DATA_CACHE_MAX) { g_data.erase(g_dataOrder.front()); g_dataOrder.pop_front(); }
  return true;
}

File* open(const std::string& path) {
  std::lock_guard<std::mutex> l(g_m);
  if (!g_ok) return nullptr;
  Inode in;
  bool found = false;
  if (!lookup(path, in, found)) return nullptr;
  if (!found) { g_lastErr = "no such file: " + path; return nullptr; }
  if (!isFileType(in.type)) { g_lastErr = "not a regular file: " + path; return nullptr; }
  File* f = new File();
  f->in = std::move(in);
  g_cnt.opens++;
  return f;
}

uint64_t size(File* f) { return f ? f->in.fileSize : 0; }
uint32_t mtime(File* f) { return f ? f->in.mtime : 0; }
void close(File* f) { delete f; }

uint64_t read(File* f, uint64_t off, void* buf, uint64_t n) {
  if (!f || !buf || n == 0) return 0;
  std::lock_guard<std::mutex> lk(f->m);
  std::lock_guard<std::mutex> l(g_m);
  if (!g_ok) return 0;
  const Inode& in = f->in;
  if (off >= in.fileSize) return 0;
  n = std::min<uint64_t>(n, in.fileSize - off);
  if (f->addr.empty() && !in.blocks.empty()) {
    f->addr.resize(in.blocks.size());
    uint64_t a = in.startBlock;
    for (size_t i = 0; i < in.blocks.size(); i++) {
      f->addr[i] = a;
      a += (in.blocks[i] & 0xffffffu);
    }
  }
  uint8_t* p = (uint8_t*)buf;
  uint64_t done = 0;
  uint64_t bs = g_blockSize;
  uint64_t blockBytes = (uint64_t)in.blocks.size() * bs;
  while (done < n) {
    uint64_t pos = off + done;
    if (pos < blockBytes) {
      // All the blocks this request still needs (at most one batch) are fetched in one read, then copied out right
      // away so the block cache cannot push them out again before they are used.
      size_t bi = (size_t)(pos / bs);
      uint64_t reqEnd = off + n;
      size_t bLast = (size_t)((std::min<uint64_t>(reqEnd, blockBytes) - 1) / bs);
      bLast = std::min(bLast, in.blocks.size() - 1);
      bLast = std::min(bLast, bi + 63);
      if (!loadBlocks(f, bi, bLast)) break;
      uint64_t runEnd = std::min<uint64_t>(reqEnd, (uint64_t)(bLast + 1) * bs);
      bool failed = false;
      while (done < n && off + done < runEnd) {
        uint64_t cur = off + done;
        size_t b = (size_t)(cur / bs);
        uint32_t inBlock = (uint32_t)(cur - (uint64_t)b * bs);
        if (in.blocks[b] == 0) {  // hole of zeros
          size_t take = (size_t)std::min<uint64_t>(n - done, bs - inBlock);
          memset(p + done, 0, take);
          done += take;
          continue;
        }
        auto it = g_data.find(f->addr[b]);
        if (it == g_data.end()) {  // the block could not be decompressed above: loadBlock() retries and reports why
          uint64_t want = bs;
          if (b + 1 == in.blocks.size() && in.frag == INVALID_FRAG) want = in.fileSize - (uint64_t)b * bs;
          if (!loadBlock(f->addr[b], in.blocks[b], want)) { failed = true; break; }
          it = g_data.find(f->addr[b]);
          if (it == g_data.end()) { failed = true; break; }
        }
        const std::vector<uint8_t>& blk = *it->second;
        if (inBlock >= blk.size()) { failed = true; break; }
        size_t take = (size_t)std::min<uint64_t>(n - done, blk.size() - inBlock);
        memcpy(p + done, blk.data() + inBlock, take);
        done += take;
      }
      if (failed) break;
    } else {
      if (in.frag == INVALID_FRAG) break;
      uint64_t addr = 0;
      uint32_t sf = 0;
      if (!fragmentEntry(in.frag, addr, sf)) break;
      auto blk = loadBlock(addr, sf, bs);
      if (!blk) break;
      uint64_t fo = (uint64_t)in.fragOffset + (pos - blockBytes);
      if (fo >= blk->size()) { fail("fragment " + std::to_string(in.frag) + " is too short for file offset " + std::to_string(pos)); break; }
      size_t take = (size_t)std::min<uint64_t>(n - done, blk->size() - fo);
      memcpy(p + done, blk->data() + fo, take);
      done += take;
    }
  }
  g_cnt.reads++;
  g_cnt.bytes += done;
  return done;
}

}  // namespace sqfs
