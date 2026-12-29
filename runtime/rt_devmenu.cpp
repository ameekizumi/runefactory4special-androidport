// Optional suppression of the game's developer leftovers in the script archive rf3.mc:
//  - the developers' test menus: choice lists whose items start with '*', turned into RET (0xFFFF);
//  - the developer map-enter scenes of the two dev banks (252 / 292: "Debug Start after OP ends" and the forced
//    SetPlayerMale 0): every entry point of those banks' type table is turned into RET.
// Settings: developer test menus (default off -> arg nodevmenu=1). The patch is written into the script image that the
// game already loaded into the guest heap (MYCF container), never on disk. When the script bytes differ (another game
// version, another script mod) fewer than half of the expected opcodes match and nothing is changed.
#include "rt.h"
#include <cstdio>
#include <cstring>

namespace {
struct DevMenuOff { unsigned off; unsigned short op; };
static const DevMenuOff PATCHED_SCRIPT[] = {
  {81129,0xfff4},{81623,0xfff4},{83515,0xfff4},{130562,0xfff4},{131024,0xfff4},{132860,0xfff4},{174911,0xfff4},{175305,0xfff4},
  {176611,0xfff4},{177405,0xfff4},{213695,0xfff4},{214157,0xfff4},{216025,0xfff4},{269310,0xfff4},{269772,0xfff4},{271624,0xfff4},
  {315358,0xfff4},{315788,0xfff4},{317234,0xfff4},{349821,0xfff4},{350283,0xfff4},{352143,0xfff4},{401044,0xfff4},{401506,0xfff4},
  {403342,0xfff4},{455700,0xfff4},{456194,0xfff4},{458234,0xfff4},{505740,0xfff4},{506170,0xfff4},{507624,0xfff4},{545706,0xfff4},
  {546168,0xfff4},{548028,0xfff4},{591557,0xfff4},{591955,0xfff4},{593409,0xfff4},{627341,0xfff4},{627807,0xfff4},{629667,0xfff4},
  {676228,0xfff4},{676658,0xfff4},{678104,0xfff4},{710611,0xfff4},{711077,0xfff4},{712889,0xfff4},{753338,0xfff4},{753736,0xfff4},
  {755182,0xfff4},{792684,0xfff4},{793146,0xfff4},{795014,0xfff4},{840989,0xfff4},{841379,0xfff4},{842833,0xfff4},{868411,0xfff4},
  {868801,0xfff4},{870263,0xfff4},{903263,0xfff4},{903725,0xfff4},{905553,0xfff4},{946921,0xfff4},{947315,0xfff4},{948761,0xfff4},
  {971979,0xfff4},{972333,0xfff4},{973811,0xfff4},{995060,0xfff4},{995410,0xfff4},{996888,0xfff4},{3394352,0xfff4},{3395154,0xfff4},
  {3395548,0xfff4},{3396114,0xfff4},{3397198,0xfff4},{3398150,0xfff4},{3398470,0xfff4},{3398828,0xfff5},{3398858,0xfff4},{3399460,0xfff4},
  {3399996,0xfff4},{3400766,0xfff4},{3400870,0xfff4},{3400984,0xfff4},{3401124,0xfff4},{3401252,0xfff4},{3401416,0xfff4},{3401752,0xfff4},
  {3401796,0xfff4},{3401828,0xfff4},{3401896,0xfff4},{3401964,0xfff4},{3402080,0xfff4},{3402224,0xfff4},{3402384,0xfff4},{3402576,0xfff4},
  {3388792,0xfff4},{3390886,0xfff4},{3394016,0xfff4},{3386906,0xfff4},{3386982,0xfff4},{3387556,0xfff4},{3387854,0xfff4},{3388246,0xfff4},
  {3388616,0xfff4},{3378600,0xfff4},{3384356,0xfff4},{3376980,0xfff4},{3402716,0xfff4},{3402840,0xfff4},{3403556,0xfff5},{3403586,0xfff5},
  {3403846,0xfff4},{3407494,0xfff4},{3561671,0xfff4},{3562473,0xfff4},{3562867,0xfff4},{3563433,0xfff4},{3564517,0xfff4},{3565469,0xfff4},
  {3565789,0xfff4},{3566147,0xfff5},{3566177,0xfff4},{3566779,0xfff4},{3567315,0xfff4},{3568085,0xfff4},{3568189,0xfff4},{3568303,0xfff4},
  {3568443,0xfff4},{3568571,0xfff4},{3568735,0xfff4},{3569071,0xfff4},{3569115,0xfff4},{3569147,0xfff4},{3569215,0xfff4},{3569283,0xfff4},
  {3569399,0xfff4},{3569543,0xfff4},{3569703,0xfff4},{3569895,0xfff4},{3556111,0xfff4},{3558205,0xfff4},{3561335,0xfff4},{3554225,0xfff4},
  {3554301,0xfff4},{3554875,0xfff4},{3555173,0xfff4},{3555565,0xfff4},{3555935,0xfff4},{3545919,0xfff4},{3551675,0xfff4},{3544299,0xfff4},
  {3570035,0xfff4},{3570159,0xfff4},{3570875,0xfff5},{3570905,0xfff5},{3571165,0xfff4},{3574813,0xfff4},{3542925,0xfff4},{3376896,0xfffe},
  {3376902,0xfffe},{3376908,0xfffe},{3376914,0xfffe},{3376920,0xfffe},{3376926,0xfffe},{3376932,0xfffe},{3376938,0xfffe},{3376944,0xfffe},
  {3376950,0xffff},{3376952,0xfffe},{3376958,0xfffe},{3376964,0xfffe},{3376970,0xfffe},{3407958,0xfffe},{3407964,0xfffe},{3408688,0xfffe},
  {3408642,0xfff1},{3404908,0x014f},{3544215,0xfffe},{3544221,0xfffe},{3544227,0xfffe},{3544233,0xfffe},{3544239,0xfffe},{3544245,0xfffe},
  {3544251,0xfffe},{3544257,0xfffe},{3544263,0xfffe},{3544269,0xffff},{3544271,0xfffe},{3544277,0xfffe},{3544283,0xfffe},{3544289,0xfffe},
  {3575235,0xfffe},{3572227,0x014f},
};
static const DevMenuOff ORIGINAL_SCRIPT[] = {
  {81029,0xfff4},{81523,0xfff4},{83415,0xfff4},{129988,0xfff4},{130450,0xfff4},{132286,0xfff4},{173737,0xfff4},{174131,0xfff4},
  {175437,0xfff4},{176231,0xfff4},{211921,0xfff4},{212383,0xfff4},{214251,0xfff4},{267056,0xfff4},{267518,0xfff4},{269370,0xfff4},
  {312624,0xfff4},{313054,0xfff4},{314500,0xfff4},{346703,0xfff4},{347165,0xfff4},{349025,0xfff4},{397446,0xfff4},{397908,0xfff4},
  {399744,0xfff4},{451622,0xfff4},{452116,0xfff4},{454156,0xfff4},{501182,0xfff4},{501612,0xfff4},{503066,0xfff4},{540764,0xfff4},
  {541226,0xfff4},{543086,0xfff4},{586135,0xfff4},{586533,0xfff4},{587987,0xfff4},{621535,0xfff4},{622001,0xfff4},{623861,0xfff4},
  {669942,0xfff4},{670372,0xfff4},{671818,0xfff4},{703941,0xfff4},{704407,0xfff4},{706219,0xfff4},{746188,0xfff4},{746586,0xfff4},
  {748032,0xfff4},{785150,0xfff4},{785612,0xfff4},{787480,0xfff4},{832975,0xfff4},{833365,0xfff4},{834819,0xfff4},{860013,0xfff4},
  {860403,0xfff4},{861865,0xfff4},{894481,0xfff4},{894943,0xfff4},{896771,0xfff4},{937659,0xfff4},{938053,0xfff4},{939499,0xfff4},
  {962333,0xfff4},{962687,0xfff4},{964165,0xfff4},{985018,0xfff4},{985368,0xfff4},{986846,0xfff4},{3373918,0xfff4},{3374720,0xfff4},
  {3375114,0xfff4},{3375680,0xfff4},{3376764,0xfff4},{3377656,0xfff4},{3377976,0xfff4},{3378334,0xfff5},{3378364,0xfff4},{3378966,0xfff4},
  {3379502,0xfff4},{3380272,0xfff4},{3380376,0xfff4},{3380490,0xfff4},{3380630,0xfff4},{3380758,0xfff4},{3380922,0xfff4},{3381258,0xfff4},
  {3381302,0xfff4},{3381334,0xfff4},{3381402,0xfff4},{3381470,0xfff4},{3381586,0xfff4},{3381730,0xfff4},{3381890,0xfff4},{3382082,0xfff4},
  {3368358,0xfff4},{3370452,0xfff4},{3373582,0xfff4},{3366472,0xfff4},{3366548,0xfff4},{3367122,0xfff4},{3367420,0xfff4},{3367812,0xfff4},
  {3368182,0xfff4},{3358166,0xfff4},{3363922,0xfff4},{3356546,0xfff4},{3382222,0xfff4},{3382346,0xfff4},{3383062,0xfff5},{3383092,0xfff5},
  {3383352,0xfff4},{3387000,0xfff4},{3541125,0xfff4},{3541927,0xfff4},{3542321,0xfff4},{3542887,0xfff4},{3543971,0xfff4},{3544863,0xfff4},
  {3545183,0xfff4},{3545541,0xfff5},{3545571,0xfff4},{3546173,0xfff4},{3546709,0xfff4},{3547479,0xfff4},{3547583,0xfff4},{3547697,0xfff4},
  {3547837,0xfff4},{3547965,0xfff4},{3548129,0xfff4},{3548465,0xfff4},{3548509,0xfff4},{3548541,0xfff4},{3548609,0xfff4},{3548677,0xfff4},
  {3548793,0xfff4},{3548937,0xfff4},{3549097,0xfff4},{3549289,0xfff4},{3535565,0xfff4},{3537659,0xfff4},{3540789,0xfff4},{3533679,0xfff4},
  {3533755,0xfff4},{3534329,0xfff4},{3534627,0xfff4},{3535019,0xfff4},{3535389,0xfff4},{3525373,0xfff4},{3531129,0xfff4},{3523753,0xfff4},
  {3549429,0xfff4},{3549553,0xfff4},{3550269,0xfff5},{3550299,0xfff5},{3550559,0xfff4},{3554207,0xfff4},{3522379,0xfff4},{3356462,0xfffe},
  {3356468,0xfffe},{3356474,0xfffe},{3356480,0xfffe},{3356486,0xfffe},{3356492,0xfffe},{3356498,0xfffe},{3356504,0xfffe},{3356510,0xfffe},
  {3356516,0xffff},{3356518,0xfffe},{3356524,0xfffe},{3356530,0xfffe},{3356536,0xfffe},{3387464,0xfffe},{3387470,0xfffe},{3388194,0xfffe},
  {3388148,0xfff1},{3384414,0x014f},{3523669,0xfffe},{3523675,0xfffe},{3523681,0xfffe},{3523687,0xfffe},{3523693,0xfffe},{3523699,0xfffe},
  {3523705,0xfffe},{3523711,0xfffe},{3523717,0xfffe},{3523723,0xffff},{3523725,0xfffe},{3523731,0xfffe},{3523737,0xfffe},{3523743,0xfffe},
  {3554629,0xfffe},{3551621,0x014f},
};
const unsigned PATCHED_N = sizeof PATCHED_SCRIPT / sizeof PATCHED_SCRIPT[0];
const unsigned ORIGINAL_N = sizeof ORIGINAL_SCRIPT / sizeof ORIGINAL_SCRIPT[0];
bool g_done = false;
int g_tries = 0;

int tryTable(u64 base, const DevMenuOff* t, unsigned n) {
  const unsigned char* b = (const unsigned char*)base;
  int match = 0;
  for (unsigned i = 0; i < n; i++) if (b[t[i].off] == (t[i].op & 0xff) && b[t[i].off + 1] == (t[i].op >> 8)) match++;
  if (match < (int)(n / 2)) return 0;   // not this script
  int done = 0;
  for (unsigned i = 0; i < n; i++) {
    unsigned char* p = (unsigned char*)(base + t[i].off);
    if (p[0] == (t[i].op & 0xff) && p[1] == (t[i].op >> 8)) { p[0] = 0xFF; p[1] = 0xFF; done++; }
  }
  return done;
}
}  // namespace

void devmenu_tick() {
  if (!cfg.suppressDevMenu || g_done) return;
  if (++g_tries > 9000) { g_done = true; return; }
  size_t used = gheapUsed();
  if (used < 65536) return;
  const u64 arena = 0x200000000ull;
  for (u64 p = arena; p + 64 <= arena + used; p += 16) {
    if (!greadable(p)) break;
    const unsigned char* h = (const unsigned char*)p;
    if (h[0] != 'M' || h[1] != 'Y' || h[2] != 'C' || h[3] != 'F') continue;
    int n = tryTable(p, PATCHED_SCRIPT, PATCHED_N);
    if (!n) n = tryTable(p, ORIGINAL_SCRIPT, ORIGINAL_N);
    if (n) { rlog("devmenu: hidden %d developer script point(s) (script at %llx)", n, (unsigned long long)p); g_done = true; return; }
  }
}
