// The game files as one place for the rest of the runtime: a plain folder, a read-only SquashFS image (.sqsh), or the
// image with an overlay folder of loose files on top (the Indonesian mod's Bundle/00_mods).
#pragma once
#include <cstdint>
#include <cstdio>
#include <string>
#include <utility>
#include <vector>

struct VStat {
  bool isDir = false;
  uint64_t size = 0;
  uint32_t mtime = 0;  // seconds since the Unix epoch
};
struct VDirEntry {
  std::string name;
  bool isDir = false;
  uint64_t size = 0;
  uint32_t mtime = 0;
};

// gameDir: the chosen game folder or a .sqsh image. overlayDir: loose files laid over the game folder, or "".
bool vfs_init(const std::string& gameDir, const std::string& overlayDir, std::string& err);
bool vfs_game_is_image();
bool vfs_in_game(const std::string& hostPath);  // the path belongs to the game folder or image

// Read-only open; mode is only used for real files (the game never writes into its own folder).
FILE* vfs_open(const std::string& hostPath, const char* mode);
size_t vfs_read(void* buf, size_t n, FILE* f);  // bytes read
bool vfs_seek(FILE* f, int64_t off, int whence);
int64_t vfs_tell(FILE* f);
bool vfs_eof(FILE* f);
size_t vfs_write(const void* buf, size_t n, FILE* f);  // real files only
int vfs_close(FILE* f);

bool vfs_stat(const std::string& hostPath, VStat& out);
bool vfs_listdir(const std::string& hostPath, std::vector<VDirEntry>& out);

struct VCounters {
  bool image = false;
  uint64_t opens = 0, reads = 0, bytes = 0, blocks = 0, lookups = 0, errors = 0, diskBytes = 0;
};
VCounters vfs_counters();  // how much the image has been used, for the log
std::string vfs_summary();  // one log line with the image and its counters
