// One controller for the game: a virtual pad that carries the sum of every real gamepad and the on-screen buttons.
// The game therefore never sees pads come and go, and the Xbox / Nintendo choice is applied in one place.
#include "rt.h"
#include <SDL.h>
#include <algorithm>
#include <atomic>
#include <map>
std::atomic<u32> g_touchButtons{0};    // bit n = SDL_CONTROLLER_BUTTON n
static std::atomic<u32> g_padButtons{0};  // combined state of touch buttons and real gamepads (for runtime mods)
u32 pad_buttons() { return g_padButtons.load(); }
std::atomic<int> g_touchAxis[6];       // left x, left y, right x, right y, triggers (0..32767)
static SDL_Joystick* g_pad;
static SDL_JoystickID g_padId = -1;
static std::map<SDL_JoystickID, SDL_GameController*> g_real;
bool pads_ready() { return g_pad != nullptr; }
int pads_real() { return (int)g_real.size(); }
static bool g_padNintendo;
static u32 g_lastButtons; static int g_lastAxis[6];
// The game picks the button pictures by the controller's name, so each layout is its own controller.
static void attach() {
  g_padNintendo = cfg.nintendoLayout;
  SDL_VirtualJoystickDesc d{};
  d.version = SDL_VIRTUAL_JOYSTICK_DESC_VERSION; d.type = SDL_JOYSTICK_TYPE_GAMECONTROLLER; d.naxes = 6; d.nbuttons = 15;
  d.vendor_id = 0x045e; d.product_id = g_padNintendo ? 0x02ff : 0x028e; d.name = g_padNintendo ? "Nintendo Switch Pro Controller" : "Xbox 360 Controller";
  int ix = SDL_JoystickAttachVirtualEx(&d);
  if (ix < 0 || !(g_pad = SDL_JoystickOpen(ix))) { rlog("virtual pad failed: %s", SDL_GetError()); return; }
  g_padId = SDL_JoystickInstanceID(g_pad);
  g_lastButtons = 0; for (int& v : g_lastAxis) v = 99999;
  rlog("virtual pad ready: %s", SDL_GameControllerNameForIndex(ix));
}
void pads_init() {
  if (g_pad || !SDL_WasInit(SDL_INIT_GAMECONTROLLER)) return;
  SDL_SetHint(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS, "1");
  attach();
}
static SDL_JoystickID g_oldPad = -1;  // its "removed" event still has to reach the game
static void relayout() {
  for (int i = 0; i < SDL_NumJoysticks(); i++) if (SDL_JoystickGetDeviceInstanceID(i) == g_padId) { g_oldPad = g_padId; SDL_JoystickClose(g_pad); g_pad = nullptr; SDL_JoystickDetachVirtual(i); break; }
  attach();
}
// false: the event is about a real device and stays hidden from the game
bool pads_event(const SDL_Event& e) {
  if (!g_pad) return true;
  switch (e.type) {
    case SDL_CONTROLLERDEVICEADDED: case SDL_JOYDEVICEADDED: {
      SDL_JoystickID id = SDL_JoystickGetDeviceInstanceID(e.cdevice.which);
      if (id == g_padId) return true;
      if (e.type == SDL_CONTROLLERDEVICEADDED && !g_real.count(id)) if (SDL_GameController* c = SDL_GameControllerOpen(e.cdevice.which)) { g_real[id] = c; rlog("gamepad connected: %s", SDL_GameControllerName(c)); }
      return false;
    }
    case SDL_CONTROLLERDEVICEREMOVED: case SDL_JOYDEVICEREMOVED:
      if (e.type == SDL_CONTROLLERDEVICEREMOVED) if (auto i = g_real.find(e.cdevice.which); i != g_real.end()) { SDL_GameControllerClose(i->second); g_real.erase(i); rlog("gamepad disconnected"); }
      return e.cdevice.which == g_padId || e.cdevice.which == g_oldPad;
    case SDL_CONTROLLERAXISMOTION: case SDL_CONTROLLERBUTTONDOWN: case SDL_CONTROLLERBUTTONUP: case SDL_CONTROLLERDEVICEREMAPPED:
    case SDL_JOYAXISMOTION: case SDL_JOYBUTTONDOWN: case SDL_JOYBUTTONUP: case SDL_JOYHATMOTION: case SDL_JOYBALLMOTION:
      return e.cdevice.which == g_padId;  // "which" is at the same place in all of these
    case SDL_CONTROLLERTOUCHPADDOWN: case SDL_CONTROLLERTOUCHPADMOTION: case SDL_CONTROLLERTOUCHPADUP: case SDL_CONTROLLERSENSORUPDATE: case SDL_JOYBATTERYUPDATED: return false;
  }
  return true;
}
void pads_update() {
  if (!g_pad) return;
  if (cfg.nintendoLayout != g_padNintendo) { relayout(); if (!g_pad) return; }
  // With a Nintendo controller the game itself swaps A/B and X/Y, so real pads go through by position.
  // The on-screen buttons are named by their label and have to be turned into positions.
  u32 b = g_touchButtons; int a[6];
  if (g_padNintendo) b = (b & ~15u) | (b & 5) << 1 | (b & 10) >> 1;
  for (int i = 0; i < 6; i++) a[i] = g_touchAxis[i];
  for (auto& [id, c] : g_real) {
    for (int i = 0; i < 15; i++) if (SDL_GameControllerGetButton(c, (SDL_GameControllerButton)i)) b |= 1u << i;
    for (int i = 0; i < 6; i++) { int v = SDL_GameControllerGetAxis(c, (SDL_GameControllerAxis)i); if (std::abs(v) > std::abs(a[i])) a[i] = v; }
  }
  b &= ~(1u << SDL_CONTROLLER_BUTTON_GUIDE);
  g_padButtons = b;
  u32& lb = g_lastButtons; int* la = g_lastAxis;
  for (int i = 0; i < 15; i++) if ((b ^ lb) >> i & 1) SDL_JoystickSetVirtualButton(g_pad, i, b >> i & 1);
  lb = b;
  for (int i = 0; i < 6; i++) { int v = i < 4 ? a[i] : std::clamp(a[i], 0, 32767) * 2 - 32768; v = std::clamp(v, -32768, 32767); if (v != la[i]) SDL_JoystickSetVirtualAxis(g_pad, i, (Sint16)v); la[i] = v; }
}
