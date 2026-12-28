// Virtual file layer over the game folder or its SquashFS image. Real files (saves, the settings and the rest of the
// device) keep going through plain stdio; only paths inside the game folder are answered from the image.
#include "rt.h"
#include "vfs.h"
#include "sqfs.h"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <mutex>
#include <unordered_map>
#include <vector>

namespace {

namespace fs = std::filesystem;

struct VFile {
  sqfs::File* f = nullptr;
  uint64_t pos = 0;
  std::string path;  // for the slow read log
};

std::mutex g_m;
int g_slowLog = 0;  // slow read lines written so far (bounded, the log stays readable)
std::string g_root, g_overlay, g_err;
bool g_image = false;
std::unordered_map<FILE*, VFile*> g_vfiles;  // our handles, keyed by the fake FILE* they hand to the game

bool ieq(const std::string& a, const std::string& b) {
  if (a.size() != b.size()) return false;
  for (size_t i = 0; i < a.size(); i++) if (tolower((unsigned char)a[i]) != tolower((unsigned char)b[i])) return false;
  return true;
}

bool pathStat(const std::string& p, VStat& s, VDirEntry* e = nullptr) {
  std::error_code ec;
  fs::file_status st = fs::status(p, ec);
  if (ec || !fs::exists(st)) return false;
  s.isDir = fs::is_directory(st);
  s.size = 0;
  s.mtime = 0;
  if (!s.isDir) {
    auto sz = fs::file_size(p, ec);
    s.size = ec ? 0 : (uint64_t)sz;
  }
  auto t = fs::last_write_time(p, ec);
  if (!ec) s.mtime = (uint32_t)std::chrono::duration_cast<std::chrono::seconds>(t.time_since_epoch()).count();
  if (e) { e->isDir = s.isDir; e->size = s.size; e->mtime = s.mtime; }
  return true;
}

// Splits a host path into the part inside the game folder / image.
bool relOf(const std::string& host, std::string& rel) {
  if (g_root.empty() || host.size() < g_root.size() || host.compare(0, g_root.size(), g_root) != 0) return false;
  if (host.size() == g_root.size()) { rel.clear(); return true; }
  if (host[g_root.size()] != '/') return false;
  rel = host.substr(g_root.size() + 1);
  return true;
}

// Finds a file or folder in the overlay, matching names without caring about case like Windows does.
bool overlayResolve(const std::string& rel, std::string& out) {
  if (g_overlay.empty() || rel.empty()) return false;
  std::string cur = g_overlay;
  size_t i = 0;
  while (i < rel.size()) {
    while (i < rel.size() && rel[i] == '/') i++;
    if (i >= rel.size()) break;
    size_t j = rel.find('/', i);
    if (j == std::string::npos) j = rel.size();
    std::string part = rel.substr(i, j - i);
    i = j;
    std::string next = cur + "/" + part;
    std::error_code ec;
    if (!fs::exists(next, ec)) {
      std::string hit;
      for (const auto& de : fs::directory_iterator(cur, ec)) {
        std::string n = de.path().filename().string();
        if (ieq(n, part)) { hit = n; break; }
      }
      if (hit.empty()) return false;
      next = cur + "/" + hit;
    }
    cur = next;
  }
  VStat st;
  if (!pathStat(cur, st)) return false;
  out = cur;
  return true;
}

void listReal(const std::string& dir, std::vector<VDirEntry>& out) {
  std::error_code ec;
  for (const auto& de : fs::directory_iterator(dir, ec)) {
    VDirEntry e;
    e.name = de.path().filename().string();
    VStat st;
    if (pathStat(de.path().string(), st)) { e.isDir = st.isDir; e.size = st.size; e.mtime = st.mtime; }
    out.push_back(e);
  }
}

}  // namespace

bool vfs_init(const std::string& gameDir, const std::string& overlayDir, std::string& err) {
  std::lock_guard<std::mutex> l(g_m);
  g_root = gameDir;
  g_overlay = overlayDir;
  g_image = false;
  g_err.clear();
  VStat st;
  if (gameDir.empty() || !pathStat(gameDir, st)) {
    err = "the game folder or image does not exist: " + gameDir;
    rlog("vfs: %s", err.c_str());
    return false;
  }
  if (st.isDir) {
    rlog("vfs: game folder %s%s%s", gameDir.c_str(), overlayDir.empty() ? "" : ", overlay ", overlayDir.c_str());
    return true;
  }
  if (!sqfs::mount(gameDir, err)) {
    rlog("vfs: game image %s cannot be used: %s", gameDir.c_str(), err.c_str());
    return false;
  }
  g_image = true;
  rlog("vfs: game image %s: %s blocks of %u bytes, %u inodes, %u fragments, %.2f GB%s%s",
       gameDir.c_str(), sqfs::compressionName(), sqfs::blockSize(), sqfs::inodeCount(), sqfs::fragmentCount(),
       sqfs::imageSize() / 1073741824.0, overlayDir.empty() ? "" : ", overlay ", overlayDir.c_str());
  return true;
}

bool vfs_game_is_image() { std::lock_guard<std::mutex> l(g_m); return g_image; }

bool vfs_in_game(const std::string& hostPath) {
  std::lock_guard<std::mutex> l(g_m);
  std::string rel;
  return !g_root.empty() && relOf(hostPath, rel);
}

FILE* vfs_open(const std::string& hostPath, const char* mode) {
  std::lock_guard<std::mutex> l(g_m);
  std::string rel;
  if (g_image && relOf(hostPath, rel)) {
    std::string real;
    if (overlayResolve(rel, real)) {
      FILE* f = fopen(real.c_str(), "rb");
      if (f) {
        static std::vector<std::string> logged;  // one line per opened overlay file (the g_m lock is held)
        if (std::find(logged.begin(), logged.end(), rel) == logged.end() && logged.size() < 400) {
          logged.push_back(rel);
          fseek(f, 0, SEEK_END); long sz = ftell(f); fseek(f, 0, SEEK_SET);
          rlog("vfs: overlay %s (%ld bytes)", rel.c_str(), sz);
        }
        return f;
      }
    }
    bool write = mode && (strchr(mode, 'w') || strchr(mode, 'a') || strchr(mode, '+'));
    if (write) {
      rlog("vfs: refused to open a game image file for writing: %s (%s)", rel.c_str(), mode);
      return nullptr;
    }
    sqfs::File* sf = sqfs::open(rel);
    if (!sf) return nullptr;
    VFile* vf = new VFile();
    vf->f = sf;
    vf->path = rel;
    FILE* tag = (FILE*)vf;
    g_vfiles[tag] = vf;
    return tag;
  }
  return fopen(hostPath.c_str(), mode ? mode : "rb");
}

size_t vfs_read(void* buf, size_t n, FILE* f) {
  std::lock_guard<std::mutex> l(g_m);
  auto it = g_vfiles.find(f);
  if (it == g_vfiles.end()) return fread(buf, 1, n, f);
  VFile* vf = it->second;
  auto t0 = std::chrono::steady_clock::now();
  uint64_t got = sqfs::read(vf->f, vf->pos, buf, n);
  vf->pos += got;
  double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
  if (ms >= 25.0 && g_slowLog < 150) {  // slow reads are what makes the game stutter: name the file
    g_slowLog++;
    rlog("vfs: slow read %s off=%llu len=%llu got=%llu took=%.1fms", vf->path.c_str(), (unsigned long long)(vf->pos - got), (unsigned long long)n, (unsigned long long)got, ms);
  }
  return (size_t)got;
}

bool vfs_seek(FILE* f, int64_t off, int whence) {
  std::lock_guard<std::mutex> l(g_m);
  auto it = g_vfiles.find(f);
  if (it == g_vfiles.end()) {
#ifdef _WIN32
    return _fseeki64(f, off, whence) == 0;
#else
    return fseeko(f, (off_t)off, whence) == 0;
#endif
  }
  VFile* vf = it->second;
  int64_t base = 0;
  if (whence == SEEK_CUR) base = (int64_t)vf->pos;
  else if (whence == SEEK_END) base = (int64_t)sqfs::size(vf->f);
  int64_t pos = base + off;
  if (pos < 0) return false;
  vf->pos = (uint64_t)pos;
  return true;
}

int64_t vfs_tell(FILE* f) {
  std::lock_guard<std::mutex> l(g_m);
  auto it = g_vfiles.find(f);
  if (it == g_vfiles.end()) {
#ifdef _WIN32
    return _ftelli64(f);
#else
    return (int64_t)ftello(f);
#endif
  }
  return (int64_t)it->second->pos;
}

bool vfs_eof(FILE* f) {
  std::lock_guard<std::mutex> l(g_m);
  auto it = g_vfiles.find(f);
  if (it == g_vfiles.end()) return feof(f) != 0;
  VFile* vf = it->second;
  return vf->pos >= sqfs::size(vf->f);
}

size_t vfs_write(const void* buf, size_t n, FILE* f) {
  std::lock_guard<std::mutex> l(g_m);
  if (g_vfiles.count(f)) return 0;  // the game image is read only
  return fwrite(buf, 1, n, f);
}

int vfs_close(FILE* f) {
  std::lock_guard<std::mutex> l(g_m);
  auto it = g_vfiles.find(f);
  if (it == g_vfiles.end()) return fclose(f);
  VFile* vf = it->second;
  g_vfiles.erase(it);
  sqfs::close(vf->f);
  delete vf;
  return 0;
}

bool vfs_stat(const std::string& hostPath, VStat& out) {
  std::lock_guard<std::mutex> l(g_m);
  std::string rel;
  if (g_image && relOf(hostPath, rel)) {
    std::string real;
    if (overlayResolve(rel, real) && pathStat(real, out)) return true;
    sqfs::Stat s;
    if (!sqfs::stat(rel, s)) return false;
    out.isDir = s.isDir;
    out.size = s.size;
    out.mtime = s.mtime;
    return true;
  }
  return pathStat(hostPath, out);
}

bool vfs_listdir(const std::string& hostPath, std::vector<VDirEntry>& out) {
  std::lock_guard<std::mutex> l(g_m);
  out.clear();
  std::string rel;
  if (g_image && relOf(hostPath, rel)) {
    bool ok = false;
    std::vector<sqfs::DirEntry> ents;
    if (sqfs::listdir(rel, ents)) {
      ok = true;
      for (auto& e : ents) out.push_back({e.name, e.isDir, e.size, e.mtime});
    }
    std::string real;
    if (overlayResolve(rel, real)) {
      VStat st;
      if (pathStat(real, st) && st.isDir) {
        ok = true;
        std::vector<VDirEntry> ov;
        listReal(real, ov);
        for (auto& e : ov) {
          bool dup = false;
          for (auto& o : out) if (ieq(o.name, e.name)) { dup = true; break; }
          if (!dup) out.push_back(e);
        }
      }
    }
    return ok;
  }
  VStat st;
  if (!pathStat(hostPath, st) || !st.isDir) return false;
  listReal(hostPath, out);
  return true;
}

std::string vfs_summary() {
  std::lock_guard<std::mutex> l(g_m);
  if (!g_image) return g_root.empty() ? "no game folder set" : "game folder (not an image)";
  sqfs::Counters c = sqfs::counters();
  char b[360];
  snprintf(b, sizeof b, "image %s %s blk=%u opens=%llu reads=%llu bytes=%.1fMB disk=%.1fMB blocks=%llu meta=%llu frags=%llu lookups=%llu errors=%llu",
           g_root.c_str(), sqfs::compressionName(), sqfs::blockSize(), (unsigned long long)c.opens, (unsigned long long)c.reads,
           c.bytes / 1048576.0, c.diskBytes / 1048576.0, (unsigned long long)c.blocks, (unsigned long long)c.metaBlocks, (unsigned long long)c.frags,
           (unsigned long long)c.lookups, (unsigned long long)c.errors);
  return b;
}

VCounters vfs_counters() {
  std::lock_guard<std::mutex> l(g_m);
  VCounters v;
  v.image = g_image;
  if (!g_image) return v;
  sqfs::Counters c = sqfs::counters();
  v.opens = c.opens; v.reads = c.reads; v.bytes = c.bytes; v.blocks = c.blocks; v.lookups = c.lookups; v.errors = c.errors;
  v.diskBytes = c.diskBytes;
  return v;
}
