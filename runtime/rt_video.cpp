// Movies: the game decodes its 1280x720 VP9 videos in software. That part is Windows code and by far the heaviest thing in the
// whole game once it is translated, so the two decoder entry points (decode, get frame) are answered here with Android's own decoder.
// Whenever that is not possible the game's decoder does the work as before.
#include "rt.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <map>
#include <mutex>
#include <vector>
#ifdef __ANDROID__
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#endif
static const u32 IFACE = 0x4996d0;             // libvpx's table of functions for VP9
static u64 g_decode, g_getFrame, g_destroy;    // the game's own versions
static double secs() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

// The size stands in the first bytes of every key frame
static bool vp9Size(const u8* d, size_t n, int& w, int& h) {
  if (n < 12) return false;
  size_t p = 0; auto bits = [&](int k) { u32 v = 0; while (k--) { v = v << 1 | (d[p >> 3] >> (7 - (p & 7)) & 1); p++; } return v; };
  if (bits(2) != 2) return false;
  u32 prof = bits(1); prof |= bits(1) << 1; if (prof != 0) return false;  // 8 bit 4:2:0 only
  if (bits(1)) return false;        // shows an earlier frame
  if (bits(1)) return false;        // not a key frame
  bits(2);
  if (bits(24) != 0x498342) return false;
  if (bits(3) == 7) return false;
  bits(1);
  w = (int)bits(16) + 1; h = (int)bits(16) + 1;
  return w >= 16 && h >= 16 && w <= 4096 && h <= 4096;
}

struct Video {
  bool failed = false, ready = false;
  u8* img = nullptr; u8* px = nullptr; size_t cap = 0;   // a vpx_image and its pixels, in guest memory
  int w = 0, h = 0, n = 0, late = 0; double spent = 0, worst = 0, from = 0;
#ifdef __ANDROID__
  AMediaCodec* codec = nullptr; int cw = 0, ch = 0, stride = 0, slice = 0, color = 0, left = 0, top = 0;
#else
  FILE* raw = nullptr;
#endif
  // Room for a picture without any padding: that is how the game reads it
  void room(int W, int H) {
    int cW = (W + 1) / 2, cH = (H + 1) / 2; size_t need = (size_t)W * H + 2 * (size_t)cW * cH;
    if (!img) { img = (u8*)galloc(256); memset(img, 0, 256); }
    if (cap < need) { gfree(px); px = (u8*)galloc(need + 64, 64); cap = need; }
    w = W; h = H;
    u32* i = (u32*)img; i[0] = 0x102; i[3] = W; i[4] = H; i[5] = 8; i[6] = W; i[7] = H; i[10] = i[11] = 1;  // I420, size, shown size, half size colours
    u64* pl = (u64*)(img + 0x30); pl[0] = (u64)px; pl[1] = pl[0] + (u64)W * H; pl[2] = pl[1] + (u64)cW * cH; pl[3] = 0;
    i[0x50 / 4] = W; i[0x54 / 4] = i[0x58 / 4] = cW; i[0x5c / 4] = W; i[0x60 / 4] = 12;
  }
#ifdef __ANDROID__
  void format() {
    AMediaFormat* f = AMediaCodec_getOutputFormat(codec); if (!f) return;
    int v;
    if (AMediaFormat_getInt32(f, "width", &v)) cw = v;
    if (AMediaFormat_getInt32(f, "height", &v)) ch = v;
    stride = AMediaFormat_getInt32(f, "stride", &v) && v >= cw ? v : cw;
    slice = AMediaFormat_getInt32(f, "slice-height", &v) && v >= ch ? v : ch;
    if (AMediaFormat_getInt32(f, "color-format", &v)) color = v;
    int32_t l, t, r, b; left = top = 0;
    if (AMediaFormat_getRect(f, "crop", &l, &t, &r, &b) && r > l && b > t) { left = l & ~1; top = t & ~1; cw = r - l + 1; ch = b - t + 1; }
    rlog("video: output %s", AMediaFormat_toString(f));
    AMediaFormat_delete(f);
  }
  bool open(int W, int H) {
    cw = stride = W; ch = slice = H; color = 19;
    // The software decoder answers every frame at once; a hardware decoder holds several frames back, which suits the game less
    const char* names[] = {"c2.android.vp9.decoder", "OMX.google.vp9.decoder", nullptr};
    for (const char* n : names) {
      codec = n ? AMediaCodec_createCodecByName(n) : AMediaCodec_createDecoderByType("video/x-vnd.on2.vp9");
      if (!codec) continue;
      AMediaFormat* f = AMediaFormat_new();
      AMediaFormat_setString(f, "mime", "video/x-vnd.on2.vp9");
      AMediaFormat_setInt32(f, "width", W); AMediaFormat_setInt32(f, "height", H);
      AMediaFormat_setInt32(f, "color-format", 0x7F420888);  // any plain 4:2:0 layout
      AMediaFormat_setInt32(f, "max-input-size", 2 << 20);
      AMediaFormat_setInt32(f, "priority", 0); AMediaFormat_setInt32(f, "low-latency", 1);
      media_status_t e = AMediaCodec_configure(codec, f, nullptr, nullptr, 0);
      AMediaFormat_delete(f);
      if (e == AMEDIA_OK) e = AMediaCodec_start(codec);
      if (e == AMEDIA_OK) { rlog("video: %dx%d with %s", W, H, n ? n : "the default decoder"); return true; }
      rlog("video: %s refused (%d)", n ? n : "default decoder", (int)e);
      AMediaCodec_delete(codec); codec = nullptr;
    }
    return false;
  }
  // Bytes needed for a picture of cw x ch read as planar or semi planar 4:2:0 with this stride and row count
  static size_t layoutNeed(bool semi, int st, int sl, int l, int t, int cW, int cH) {
    int cs = semi ? st : (st + 1) / 2, sc = (sl + 1) / 2;
    return (size_t)st * sl + (semi ? (size_t)cs * (t / 2 + cH - 1) + l + 2 * (size_t)cW : (size_t)cs * sc + (size_t)cs * (t / 2 + cH - 1) + l / 2 + cW);
  }
  bool copy(const u8* b, size_t size) {
    int cW = (cw + 1) / 2, cH = (ch + 1) / 2; bool semi = color == 21 || color == 0x7FA30C04 || color == 39;
    if (!semi && color != 19 && color != 20 && color != 0x7F420888) { rlog("video: unknown colour layout %d", color); return false; }
    // Android's Codec2 decoders (c2.android.vp9.decoder) report the padded stride and slice-height of their own buffers in
    // the format, yet hand the frame over as a packed picture cut to the frame: stride is the frame width rounded up to 2,
    // the rows are the frame height and the planes follow each other.  Older decoders really use the padded layout, so
    // follow whichever layout the bytes we got can hold.
    size_t padded = layoutNeed(semi, stride, slice, left, top, cW, cH);
    if (size < padded) {
      int pStride = (cw + 1) & ~1, pSlice = (ch + 1) & ~1;
      size_t packed = layoutNeed(semi, pStride, pSlice, 0, 0, cW, cH);
      if (size < packed) { rlog("video: short picture %zu of %zu", size, std::min(padded, packed)); return false; }
      rlog("video: packed %dx%d picture (format said stride %d, rows %d)", cw, ch, stride, slice);
      stride = pStride; slice = pSlice; left = top = 0;
    }
    int cs = semi ? stride : (stride + 1) / 2, sc = (slice + 1) / 2;
    room(cw, ch);
    for (int y = 0; y < ch; y++) memcpy(px + (size_t)y * cw, b + (size_t)(y + top) * stride + left, cw);
    u8* u = px + (size_t)cw * ch; u8* v = u + (size_t)cW * cH; const u8* c = b + (size_t)stride * slice;
    if (semi) for (int y = 0; y < cH; y++) { const u8* s = c + (size_t)(y + top / 2) * cs + left; for (int x = 0; x < cW; x++) { *u++ = s[2 * x]; *v++ = s[2 * x + 1]; } }
    else for (int k = 0; k < 2; k++) for (int y = 0; y < cH; y++) memcpy((k ? v : u) + (size_t)y * cW, c + (size_t)k * cs * sc + (size_t)(y + top / 2) * cs + left / 2, cW);
    return true;
  }
  // Takes finished pictures out; waits for one at most this long
  bool drain(i64 us) {
    for (int turns = 0; turns < 64; turns++) {
      AMediaCodecBufferInfo i; ssize_t o = AMediaCodec_dequeueOutputBuffer(codec, &i, us);
      if (o == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) { format(); continue; }
      if (o == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) continue;
      if (o == AMEDIACODEC_INFO_TRY_AGAIN_LATER) return true;
      if (o < 0) { rlog("video: decoder error %zd", o); return false; }
      size_t cap = 0; u8* b = AMediaCodec_getOutputBuffer(codec, o, &cap);
      bool good = true;
      if (b && i.size > 0) { good = copy(b + i.offset, std::min((size_t)i.size, cap - (size_t)i.offset)); ready = good; us = 0; }
      AMediaCodec_releaseOutputBuffer(codec, o, false);
      if (!good) return false;
    }
    return true;
  }
  bool decode(const u8* d, size_t n) {
    if (!codec) { int W, H; if (!vp9Size(d, n, W, H) || !open(W, H)) return false; }
    ssize_t k = -1;
    for (int t = 0; t < 20 && k < 0; t++) { k = AMediaCodec_dequeueInputBuffer(codec, 10000); if (k < 0 && !drain(0)) return false; }
    if (k < 0) { rlog("video: the decoder takes no more data"); return false; }
    size_t cap = 0; u8* b = AMediaCodec_getInputBuffer(codec, k, &cap);
    if (!b || cap < n) { rlog("video: frame of %zu bytes does not fit %zu", n, cap); return false; }
    memcpy(b, d, n);
    if (AMediaCodec_queueInputBuffer(codec, k, 0, n, (u64)this->n * 33333, 0) != AMEDIA_OK) return false;
    if (!drain(!this->n ? 1000000 : late > 3 ? 4000 : 60000)) return false;  // a decoder that always runs behind is not waited for
    if (!ready) { late++; if (!this->n) { rlog("video: no first picture"); return false; } }
    return true;
  }
  void close() { if (codec) { AMediaCodec_stop(codec); AMediaCodec_delete(codec); codec = nullptr; } }
#else
  // PC test: RT_VIDEO names a file with ready made pictures, so that everything around the decoder can be tested
  bool decode(const u8* d, size_t n) {
    if (!raw) { int W, H; if (!getenv("RT_VIDEO") || !vp9Size(d, n, W, H) || !(raw = fopen(getenv("RT_VIDEO"), "rb"))) return false; room(W, H); rlog("video: %dx%d from a file", W, H); }
    ready = fread(px, 1, (size_t)w * h * 3 / 2, raw) == (size_t)w * h * 3 / 2;
    return ready;
  }
  void close() { if (raw) fclose(raw); raw = nullptr; }
#endif
};
static std::mutex g_vm;
static std::map<u64, Video*> g_videos;  // the game's decoder object -> ours
static Video* video(u64 priv, bool make) {
  std::lock_guard<std::mutex> l(g_vm);
  auto i = g_videos.find(priv); if (i != g_videos.end()) return i->second;
  return make ? g_videos[priv] = new Video : nullptr;
}
void reg_video() {
  def("rf4s_vp9_decode", +[](u64 priv, const u8* d, u32 n, u64 user, int deadline) -> int {
    Video* v = video(priv, true);
    if (!v->failed && d && n) {
      double t = secs(); if (!v->n) v->from = t;
      v->ready = false;
      if (v->decode(d, n)) {
        t = secs() - t; v->spent += t; v->worst = std::max(v->worst, t); v->n++;
        if (v->n % 300 == 0) { rlog("video: %d frames, %.1f ms each, longest %.1f ms, %d late, shown at %.1f per second", v->n, v->spent / 300 * 1000, v->worst * 1000, v->late, v->n / (secs() - v->from)); v->spent = v->worst = 0; }
        return 0;
      }
      v->failed = true; v->ready = false; v->close(); rlog("video: the game's own decoder takes over at frame %d", v->n);
    }
    return (int)guest_call(g_decode, {priv, (u64)d, n, user, (u64)(i64)deadline});
  });
  def("rf4s_vp9_frame", +[](u64 priv, u64* iter) -> u64 {
    Video* v = video(priv, false);
    if (!v || v->failed) return guest_call(g_getFrame, {priv, (u64)iter});
    if (!v->ready) return 0;
    v->ready = false; *iter = (u64)v->img;
    return (u64)v->img;
  });
  def("rf4s_vp9_destroy", +[](u64 priv) -> int {
    Video* v = nullptr;
    { std::lock_guard<std::mutex> l(g_vm); auto i = g_videos.find(priv); if (i != g_videos.end()) { v = i->second; g_videos.erase(i); } }
    if (v) { v->close(); gfree(v->px); gfree(v->img); delete v; }
    return (int)guest_call(g_destroy, {priv});
  });
}
// Puts our functions into the game's table; called when the game image is in memory
void video_hook(Recomp& r) {
  u64* t = (u64*)(Recomp::BASE + IFACE); u64 name = t[0] - Recomp::BASE;
  if (name >= r.image.size() || strncmp((char*)(Recomp::BASE + name), "WebM Project VP9 Decoder", 24)) { rlog("video: another version of the game, its own decoder stays"); return; }
  u64 d = 0, f = 0, x = 0;
  for (auto& i : r.imports) { if (i.name == "rf4s_vp9_decode") d = i.thunkRva; if (i.name == "rf4s_vp9_frame") f = i.thunkRva; if (i.name == "rf4s_vp9_destroy") x = i.thunkRva; }
  if (!d || !f || !x || getenv("RT_OLDVIDEO")) return;
  g_destroy = t[3]; g_decode = t[7]; g_getFrame = t[8];
  t[3] = Recomp::BASE + x; t[7] = Recomp::BASE + d; t[8] = Recomp::BASE + f;
}
