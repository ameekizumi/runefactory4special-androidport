// Read-only SquashFS v4 reader for the game files: zstd and gzip blocks plus stored (raw) blocks.
// Everything the game reads from its folder can come straight out of a .sqsh image, without unpacking it.
#pragma once
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace sqfs {
struct Stat {
  bool isDir = false;
  uint64_t size = 0;
  uint32_t mtime = 0;
};
struct DirEntry {
  std::string name;
  bool isDir = false;
  uint64_t size = 0;
  uint32_t mtime = 0;
};
struct Counters {
  uint64_t opens = 0, reads = 0, bytes = 0, blocks = 0, frags = 0, metaBlocks = 0, lookups = 0, dirReads = 0, errors = 0;
  uint64_t diskBytes = 0;  // bytes actually read from the image (after readahead and before decompression)
};

// Both paths are plain device paths. Returns false with a readable reason when the image cannot be used.
bool mount(const std::string& path, std::string& err);
void unmount();
bool mounted();

const char* compressionName();  // "zstd", "gzip", ... or "?" when not mounted
uint32_t blockSize();
uint64_t imageSize();
uint32_t inodeCount();
uint32_t fragmentCount();
Counters counters();
std::string lastError();
void trim();  // drops the block caches (called while the app is in the background)

// Paths inside the image use '/' and no leading slash: "" is the root, "Bundle/Manifest.plist" a file.
// Names are matched without caring about upper and lower case, like on Windows.
bool stat(const std::string& path, Stat& out);
bool listdir(const std::string& path, std::vector<DirEntry>& out);

struct File;
File* open(const std::string& path);  // nullptr when the file is missing or unreadable
uint64_t read(File* f, uint64_t off, void* buf, uint64_t n);  // bytes read, 0 at the end of the file
uint64_t size(File* f);
uint32_t mtime(File* f);
void close(File* f);
}  // namespace sqfs
