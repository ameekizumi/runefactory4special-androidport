// Runtime mods: a small script language the app interprets, so a mod can add behaviour to the running game without
// changing the app. With no mod carrying rf4s-runtime.txt nothing is loaded and the app does nothing extra.
//
//   # comment
//   on mapchange:            # when the player's map id (actor +0x54) changes: globals map (new), map_old
//   on tick: / on tick every N:
//   on recruit:              # a companion entered a slot: globals slot (0..3), char
//   on talk:                 # talking to an NPC: global talk (char id)
//   on input:                # a pad button was pressed: global input (new buttons), input_all (held)
//   on item:                 # reserved (not fired yet)
//   on day:                  # reserved (not fired yet)
//     ...statements...
//   end
//   func name(a, b): ... return expr ... end      # user function (parameters are plain variables)
//
// Statements: assignment, field/index assignment, if / else if / else / end, for v in list_or_array: end,
//   while, break, continue, return expr, calls.
// Values are integers (64-bit). Arrays: x = [1, 2, 3]; x[0]; x[0] = 5; len(x); push(x, v); pop(x).
// Fields on an actor pointer: .x .y .z .map .char .hp .hpmax .rp .rpmax   (writable: x y z map char hp rp)
// Builtins: player() party(i) tiles(n) dist2(a,b) abs min max guest(rva) btn()
//           peek8/16/32/64(addr) poke8/16/32(addr,val) log(...) toast(text) modvar(name[, value])
// (modvar keeps a number in <script>.vars across runs; toast shows a short Android toast on the game screen)
#include "rt.h"
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {

const u64 PLAYER_ARRAY = 0xe15078;   // g_playerActor[]: 0 player, 1..4 companions
const u64 INTERACTION_NPC = 0xe3cb30;  // g_currentInteractionNpc
const i64 LIST_BASE = -(1LL << 40);

u64 actorAt(int i) {
  if (i < 0 || i > 4) return 0;
  u64 p = *(u64*)(Recomp::BASE + PLAYER_ARRAY + 8 * (u64)i);
  return p && !(p & 3) && greadable(p) ? p : 0;
}
int rd32(u64 a) { return greadable(a) ? *(int*)a : 0; }
u16 rd16(u64 a) { return greadable(a) ? *(u16*)a : 0; }
u32 rd8(u64 a) { return greadable(a) ? *(u8*)a : 0; }
i64 rd64(u64 a) { return greadable(a) ? *(i64*)a : 0; }
void wr32(u64 a, i64 v) { if (greadable(a)) *(int*)a = (int)v; }
void wr16(u64 a, i64 v) { if (greadable(a)) *(u16*)a = (u16)v; }
void wr8(u64 a, i64 v) { if (greadable(a)) *(u8*)a = (u8)v; }

// ---------- tokens
enum Tk { T_END, T_NL, T_NUM, T_ID, T_STR, T_OP, T_MOD };
struct Tok { Tk t = T_END; i64 n = 0; std::string s; };
struct Parser {
  std::vector<Tok> tk; size_t p = 0; bool err = false; std::string mod;  // current #!mod name
  Tok& cur() { return tk[p < tk.size() ? p : tk.size() - 1]; }
  void adv() { if (p + 1 < tk.size()) p++; }
  bool isOp(const char* o) { return cur().t == T_OP && cur().s == o; }
  bool isId(const char* o) { return cur().t == T_ID && cur().s == o; }
  void skipNL() { while (cur().t == T_NL) adv(); }
  bool eatOp(const char* o) { if (isOp(o)) { adv(); return true; } return false; }
};

// ---------- AST
struct Expr {
  enum K { NUM, STR, VAR, FIELD, CALL, UN, BIN, LIST, INDEX } k = NUM;
  i64 num = 0; int var = -1; int all = 0; char op = 0;
  std::string name;
  Expr* a = nullptr; Expr* b = nullptr;
  std::vector<Expr*> args;
};
struct Stmt {
  enum K { ASSIGN, IF, FOR, WHILE, EXPR, BREAK, CONT, RET } k = EXPR;
  Expr* target = nullptr; Expr* value = nullptr; Expr* ret = nullptr;
  std::vector<Stmt*> body, els; std::vector<Expr*> list; int var = -1;
};
struct Handler { int kind = 0; int every = 1; u32 hookRva = 0; std::string mod; std::vector<Stmt*> body; };   // kind: 0 tick 1 mapchange 2 recruit 3 talk 4 input 5 event 6 load 7 code hook
struct ScriptHook { u32 rva = 0, skip = 0; };
struct Func { std::string name; std::string mod; std::vector<int> params; std::vector<Stmt*> body; };

std::vector<Handler> g_h;
std::vector<Func> g_fn;
std::vector<i64> g_vars;
std::vector<std::string> g_varnames;
std::vector<std::vector<i64>> g_lists;
std::string g_savesDir;                 // folder with one save file per mod (files/mod_saves)
std::string g_curMod;                   // mod that owns the running handler
std::vector<std::string> g_activeMods;  // mod ids seen in the runtime file (#!mod lines)
bool g_loadPending = false;             // a save slot file was opened for reading: fire 'on load' on the next tick
bool g_savePending = false;             // a save slot file was written and closed: fire 'on save' on the next tick
std::vector<ScriptHook> g_hooks;        // code hooks from the script's "hook <rva> [skip <rva>]" lines (registered before translate)
Ctx* g_hookCtx = nullptr;               // registers of the running code hook
bool g_hookSkip = false;                // script called skip(): jump to the hook's skip address
std::vector<std::pair<std::string, i64>> g_mv;
std::vector<std::pair<std::string, i64>> g_set;   // mod settings ("<key> <value>" from mod.json settings)
bool g_mvDirty = false;
bool g_loaded = false;
unsigned g_frames = 0;
u32 g_lastMap = (u32)-1; bool g_have_map = false;
u64 g_lastTalk = 0; u32 g_lastBtn = 0;
int g_errlog = 0;

int varOf(const std::string& n) {
  for (size_t i = 0; i < g_varnames.size(); i++) if (g_varnames[i] == n) return (int)i;
  g_varnames.push_back(n); g_vars.push_back(0);
  return (int)g_varnames.size() - 1;
}

int fieldId(const std::string& n) {
  if (n == "x") return 0; if (n == "y") return 1; if (n == "z") return 2; if (n == "map") return 3; if (n == "char") return 4;
  if (n == "hp") return 5; if (n == "hpmax") return 6; if (n == "rp") return 7; if (n == "rpmax") return 8;
  return -1;
}
bool isList(i64 v) { return v <= LIST_BASE && v > LIST_BASE - (i64)100000; }
std::vector<i64>& listOf(i64 v) {
  static std::vector<i64> empty;
  size_t i = (size_t)(LIST_BASE - v);
  return i < g_lists.size() ? g_lists[i] : empty;
}

// ---------- lexer
bool lex(const char* src, std::vector<Tok>& out, std::string& err) {
  const char* s = src;
  while (*s) {
    char c = *s;
    if (c == ' ' || c == '\t' || c == '\r') { s++; continue; }
    if (c == '\n') { out.push_back({T_NL, 0, ""}); s++; continue; }
    if (c == '#' && (s == src || s[-1] == '\n') && !strncmp(s, "#!mod ", 6)) {
      s += 6; const char* b = s; while (*s && *s != '\n' && *s != ' ' && *s != '\r') s++;
      if (s > b) out.push_back({T_MOD, 0, std::string(b, (size_t)(s - b))});
      while (*s && *s != '\n') s++;
      continue;
    }
    if (c == '#') { while (*s && *s != '\n') s++; continue; }
    if (c >= '0' && c <= '9') { char* e = nullptr; long long v = strtoll(s, &e, 0); out.push_back({T_NUM, (i64)v, ""}); s = e; continue; }
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_') {
      const char* b = s;
      while ((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || *s == '_') s++;
      out.push_back({T_ID, 0, std::string(b, (size_t)(s - b))}); continue;
    }
    if (c == '"') {
      s++; std::string t; bool ok = false;
      while (*s) { if (*s == '\\' && s[1]) { s++; t.push_back(*s++); continue; } if (*s == '"') { s++; ok = true; break; } t.push_back(*s++); }
      if (!ok) { err = "unterminated string"; return false; }
      out.push_back({T_STR, 0, t}); continue;
    }
    const char* two = nullptr;
    if (!strncmp(s, "==", 2)) two = "=="; else if (!strncmp(s, "!=", 2)) two = "!="; else if (!strncmp(s, "<=", 2)) two = "<=";
    else if (!strncmp(s, ">=", 2)) two = ">="; else if (!strncmp(s, "&&", 2)) two = "&&"; else if (!strncmp(s, "||", 2)) two = "||";
    if (two) { out.push_back({T_OP, 0, two}); s += 2; continue; }
    if (strchr("+-*/%<>!=(),:.[]&|", c)) { out.push_back({T_OP, 0, std::string(1, c)}); s++; continue; }
    err = std::string("unexpected character: ") + c; return false;
  }
  out.push_back({T_END, 0, ""});
  return true;
}

// ---------- parser
Expr* newExpr(Expr::K k) { Expr* e = new Expr(); e->k = k; return e; }
Stmt* newStmt(Stmt::K k) { Stmt* s = new Stmt(); s->k = k; return s; }
std::vector<Stmt*> parseBlock(Parser& P, const char* stop1, const char* stop2);
Expr* parseExpr(Parser& P);

Expr* parsePrimary(Parser& P) {
  Tok& t = P.cur();
  if (t.t == T_NUM) { Expr* e = newExpr(Expr::NUM); e->num = t.n; P.adv(); return e; }
  if (t.t == T_STR) { Expr* e = newExpr(Expr::STR); e->name = t.s; P.adv(); return e; }
  if (t.t == T_ID) {
    std::string n = t.s; P.adv();
    if (P.isOp("(")) {
      Expr* e = newExpr(Expr::CALL); e->name = n; P.adv();
      if (!P.isOp(")")) for (;;) { e->args.push_back(parseExpr(P)); if (P.eatOp(",")) continue; break; }
      if (!P.eatOp(")")) P.err = true;
      return e;
    }
    Expr* e = newExpr(Expr::VAR); e->var = varOf(n); e->name = n; return e;
  }
  if (P.isOp("[")) {
    Expr* e = newExpr(Expr::LIST); P.adv();
    if (!P.isOp("]")) for (;;) { e->args.push_back(parseExpr(P)); if (P.eatOp(",")) continue; break; }
    if (!P.eatOp("]")) P.err = true;
    return e;
  }
  if (P.eatOp("(")) { Expr* e = parseExpr(P); if (!P.eatOp(")")) P.err = true; return e; }
  P.err = true; return newExpr(Expr::NUM);
}

Expr* parsePostfix(Parser& P) {
  Expr* e = parsePrimary(P);
  for (;;) {
    if (P.isOp(".")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      int f = fieldId(P.cur().s); P.adv();
      if (f < 0) { P.err = true; break; }
      Expr* fld = newExpr(Expr::FIELD); fld->a = e; fld->num = f; e = fld;
    } else if (P.isOp("[")) {
      P.adv();
      Expr* idx = parseExpr(P);
      if (!P.eatOp("]")) P.err = true;
      Expr* ix = newExpr(Expr::INDEX); ix->a = e; ix->b = idx; e = ix;
    } else break;
  }
  return e;
}

Expr* parseUnary(Parser& P) {
  if (P.isOp("-") || P.isOp("!")) { char op = P.cur().s[0]; P.adv(); Expr* e = newExpr(Expr::UN); e->op = op; e->a = parseUnary(P); return e; }
  return parsePostfix(P);
}
Expr* parseMul(Parser& P) {
  Expr* e = parseUnary(P);
  while (P.isOp("*") || P.isOp("/") || P.isOp("%")) { char op = P.cur().s[0]; P.adv(); Expr* b = newExpr(Expr::BIN); b->op = op; b->a = e; b->b = parseUnary(P); e = b; }
  return e;
}
Expr* parseAdd(Parser& P) {
  Expr* e = parseMul(P);
  while (P.isOp("+") || P.isOp("-")) { char op = P.cur().s[0]; P.adv(); Expr* b = newExpr(Expr::BIN); b->op = op; b->a = e; b->b = parseMul(P); e = b; }
  while (P.isOp("&") || P.isOp("|")) {   // bitwise and/or (logical && and || are handled higher up)
    char op = P.cur().s[0] == '&' ? 'a' : 'o'; P.adv();
    Expr* b = newExpr(Expr::BIN); b->op = op; b->a = e; b->b = parseMul(P); e = b;
  }
  return e;
}
Expr* parseCmp(Parser& P) {
  Expr* e = parseAdd(P);
  while (P.cur().t == T_OP && (P.cur().s == "==" || P.cur().s == "!=" || P.cur().s == "<" || P.cur().s == "<=" || P.cur().s == ">" || P.cur().s == ">=")) {
    std::string o = P.cur().s; P.adv();
    Expr* b = newExpr(Expr::BIN);
    b->op = o[0] == '=' ? '=' : o[0] == '!' ? 'n' : o[0]; b->all = (int)(o.size() > 1);
    b->a = e; b->b = parseAdd(P); e = b;
  }
  return e;
}
Expr* parseAnd(Parser& P) {
  Expr* e = parseCmp(P);
  while (P.isOp("&&")) { P.adv(); Expr* b = newExpr(Expr::BIN); b->op = '&'; b->a = e; b->b = parseCmp(P); e = b; }
  return e;
}
Expr* parseExpr(Parser& P) {
  Expr* e = parseAnd(P);
  while (P.isOp("||")) { P.adv(); Expr* b = newExpr(Expr::BIN); b->op = '|'; b->a = e; b->b = parseAnd(P); e = b; }
  return e;
}

Stmt* parseIf(Parser& P) {   // the leading "if" is already consumed
  Stmt* s = newStmt(Stmt::IF);
  s->value = parseExpr(P);
  if (!P.eatOp(":")) { P.err = true; return s; }
  s->body = parseBlock(P, "else", "end");
  if (P.isId("else")) {
    P.adv();
    if (P.isId("if")) { P.adv(); s->els.push_back(parseIf(P)); return s; }
    if (!P.eatOp(":")) { P.err = true; return s; }
    s->els = parseBlock(P, "end", nullptr);
  }
  if (!P.isId("end")) { P.err = true; return s; }
  P.adv();
  return s;
}

std::vector<Stmt*> parseBlock(Parser& P, const char* stop1, const char* stop2) {
  std::vector<Stmt*> out;
  for (;;) {
    P.skipNL();
    if (P.cur().t == T_END) break;
    if (P.cur().t == T_MOD) { P.mod = P.cur().s; P.adv(); continue; }
    if (P.cur().t == T_ID && ((stop1 && P.cur().s == stop1) || (stop2 && P.cur().s == stop2))) break;
    if (P.isId("on")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      std::string hook = P.cur().s; P.adv();
      Handler h;
      if (hook == "tick") { h.kind = 0; h.every = 1; if (P.isId("every")) { P.adv(); if (P.cur().t == T_NUM) { h.every = (int)P.cur().n; P.adv(); } else P.err = true; } }
      else if (hook == "mapchange") h.kind = 1;
      else if (hook == "recruit") h.kind = 2;
      else if (hook == "talk") h.kind = 3;
      else if (hook == "input") h.kind = 4;
      else if (hook == "event") h.kind = 5;
      else if (hook == "load") h.kind = 6;
      else if (hook == "save") h.kind = 8;
      else { P.err = true; break; }
      h.mod = P.mod;
      if (!P.eatOp(":")) { P.err = true; break; }
      h.body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      g_h.push_back(h);
      continue;
    }
    if (P.isId("func")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      Func fn; fn.name = P.cur().s; fn.mod = P.mod; P.adv();
      if (!P.eatOp("(")) { P.err = true; break; }
      if (!P.isOp(")")) for (;;) { if (P.cur().t != T_ID) { P.err = true; break; } fn.params.push_back(varOf(P.cur().s)); P.adv(); if (P.eatOp(",")) continue; break; }
      if (!P.eatOp(")")) { P.err = true; break; }
      if (!P.eatOp(":")) { P.err = true; break; }
      fn.body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      g_fn.push_back(fn);
      continue;
    }
    if (P.isId("hook")) {
      P.adv();
      if (P.cur().t != T_NUM) { P.err = true; break; }
      Handler h; h.kind = 7; h.hookRva = (u32)P.cur().n; h.mod = P.mod; P.adv();
      if (P.isId("skip")) { P.adv(); if (P.cur().t != T_NUM) { P.err = true; break; } P.adv(); }
      if (!P.eatOp(":")) { P.err = true; break; }
      h.body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      g_h.push_back(h);
      continue;
    }
    if (P.isId("if")) { P.adv(); out.push_back(parseIf(P)); continue; }
    if (P.isId("for")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      Stmt* s = newStmt(Stmt::FOR);
      s->var = varOf(P.cur().s); P.adv();
      if (!P.isId("in")) { P.err = true; break; }
      P.adv();
      for (;;) { s->list.push_back(parseExpr(P)); if (P.eatOp(",")) continue; break; }
      if (!P.eatOp(":")) { P.err = true; break; }
      s->body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      out.push_back(s);
      continue;
    }
    if (P.isId("while")) {
      P.adv();
      Stmt* s = newStmt(Stmt::WHILE); s->value = parseExpr(P);
      if (!P.eatOp(":")) { P.err = true; break; }
      s->body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      out.push_back(s);
      continue;
    }
    if (P.isId("break")) { P.adv(); out.push_back(newStmt(Stmt::BREAK)); continue; }
    if (P.isId("continue")) { P.adv(); out.push_back(newStmt(Stmt::CONT)); continue; }
    if (P.isId("return")) {
      P.adv();
      Stmt* s = newStmt(Stmt::RET);
      if (P.cur().t != T_NL && P.cur().t != T_END && !P.isId("end") && !P.isId("else")) s->ret = parseExpr(P);
      out.push_back(s);
      continue;
    }
    Expr* e = parseExpr(P);
    if (P.eatOp("=")) { Expr* v = parseExpr(P); Stmt* s = newStmt(Stmt::ASSIGN); s->target = e; s->value = v; out.push_back(s); }
    else { Stmt* s = newStmt(Stmt::EXPR); s->target = e; out.push_back(s); }
    if (P.err) break;
    if (P.cur().t == T_NL) P.adv();
  }
  return out;
}

// ---------- evaluator
struct Run { long steps = 0; bool brk = false, cont = false, aborted = false, ret = false; i64 retVal = 0; };

i64 eval(Expr* e, Run& r);
void execBlock(const std::vector<Stmt*>& b, Run& r);

i64 callBuiltin(const std::string& n, std::vector<Expr*>& a, Run& r) {
  auto A = [&](size_t i) -> i64 { return i < a.size() ? eval(a[i], r) : 0; };
  auto S = [&](size_t i) -> std::string { return i < a.size() && a[i] && a[i]->k == Expr::STR ? a[i]->name : std::string(); };
  if (n == "player") return (i64)actorAt(0);
  if (n == "party") return (i64)actorAt((int)A(0));
  if (n == "tiles") return A(0) * 32768;
  if (n == "dist2") {
    u64 p = (u64)A(0), q = (u64)A(1);
    i64 dx = (i64)rd32(p + 0x58) - rd32(q + 0x58), dy = (i64)rd32(p + 0x5c) - rd32(q + 0x5c);
    return dx * dx + dy * dy;
  }
  if (n == "abs") { i64 v = A(0); return v < 0 ? -v : v; }
  if (n == "min") { i64 x = A(0), y = A(1); return x < y ? x : y; }
  if (n == "max") { i64 x = A(0), y = A(1); return x > y ? x : y; }
  if (n == "guest") return (i64)(Recomp::BASE + (u64)A(0));
  if (n == "btn") return (i64)pad_buttons();
  if (n == "peek32") return rd32((u64)A(0));
  if (n == "peek16") return rd16((u64)A(0));
  if (n == "peek8") return rd8((u64)A(0));
  if (n == "peek64") return rd64((u64)A(0));
  if (n == "poke64") { u64 a = (u64)A(0); if (greadable(a)) *(i64*)a = A(1); return 0; }
  if (n == "reg") { int i = (int)A(0); return g_hookCtx && i >= 0 && i < 16 ? (i64)g_hookCtx->gpr[i] : 0; }
  if (n == "setreg") { int i = (int)A(0); if (g_hookCtx && i >= 0 && i < 16) g_hookCtx->gpr[i] = (u64)A(1); return 0; }
  if (n == "skip") { g_hookSkip = true; return 0; }
  if (n == "poke32") { wr32((u64)A(0), A(1)); return 0; }
  if (n == "poke16") { wr16((u64)A(0), A(1)); return 0; }
  if (n == "poke8") { wr8((u64)A(0), A(1)); return 0; }
  if (n == "len") { i64 v = A(0); return isList(v) ? (i64)listOf(v).size() : 0; }
  if (n == "push") { i64 v = A(0); if (isList(v)) { listOf(v).push_back(A(1)); return (i64)listOf(v).size(); } return 0; }
  if (n == "pop") { i64 v = A(0); if (isList(v) && !listOf(v).empty()) { i64 x = listOf(v).back(); listOf(v).pop_back(); return x; } return 0; }
  if (n == "setting") {
    std::string k = S(0);
    for (auto& kv : g_set) if (kv.first == k) return kv.second;
    return a.size() >= 2 ? A(1) : 0;
  }
  if (n == "emit") {
    static int depth = 0;
    if (depth > 4) return 0;   // moderate recursion: an event handler that emits again is allowed a few levels
    i64 id = A(0), x = A(1), y = A(2);
    g_vars[(size_t)varOf("ev")] = id; g_vars[(size_t)varOf("ev_a")] = x; g_vars[(size_t)varOf("ev_b")] = y;
    Run r2; r2.steps = r.steps; depth++;
    for (auto& h : g_h) if (h.kind == 5) execBlock(h.body, r2);
    depth--;
    r.steps = r2.steps;
    if (r2.aborted) r.aborted = true;
    return 0;
  }
  if (n == "call") {
    u64 rva = (u64)A(0);
    int nargs = (int)a.size() - 1; if (nargs < 0) nargs = 0; if (nargs > 4) nargs = 4;
    u64 av[4] = {0, 0, 0, 0};
    for (int i = 0; i < nargs; i++) av[i] = (u64)A((size_t)i + 1);
    u64 va = Recomp::BASE + rva;
    switch (nargs) {
      case 0: return (i64)guest_call(va);
      case 1: return (i64)guest_call(va, {av[0]});
      case 2: return (i64)guest_call(va, {av[0], av[1]});
      case 3: return (i64)guest_call(va, {av[0], av[1], av[2]});
      default: return (i64)guest_call(va, {av[0], av[1], av[2], av[3]});
    }
  }
  if (n == "farmidx") {  // farm (barn) slot of a monster species id (first match), or 200 when none
    int mid = (int)A(0);
    for (int i = 0; i < 200; i++) if ((int)rd8(Recomp::BASE + 0xe98fc3u + (u64)i * 36) == mid) return i;
    return 200;
  }
  if (n == "farmspecies") {  // farm slot of a monster species id: prefer one still marked as party companion, else first
    int sp = (int)A(0), first = -1;
    for (int i = 0; i < 200; i++) {
      if ((int)rd8(Recomp::BASE + 0xe98fc4u + (u64)i * 36) != sp) continue;
      if (first < 0) first = i;
      u32 fl = (u32)rd32(Recomp::BASE + 0xe98fd0u + (u64)i * 36);
      if (fl & 0x120u) return i;
    }
    return first >= 0 ? first : 200;
  }
  if (n == "farmactor") {  // field actor pointer of the monster in barn slot fidx, or 0
    int fidx = (int)A(0); if (fidx < 0 || fidx > 199) return 0;
    i64 mg = rd64(Recomp::BASE + 0xe9abe0u);
    if (!mg || !greadable((u64)mg)) return 0;
    for (int i = 0; i < 11; i++) {
      i64 w = rd64((u64)mg + 0x100 + 8 * (u64)i);
      if (!w || !greadable((u64)w)) continue;
      if ((int)rd8((u64)w + 0x15) == fidx) { i64 a = rd64((u64)w); return a && greadable((u64)a) ? a : 0; }
    }
    return 0;
  }
  if (n == "modvar" || n == "modsave") {  // mod save data: the app keeps one file per mod (mod_saves/<mod>.sav)
    std::string key = S(0);
    if (key.empty()) return 0;
    std::string ns = g_curMod.empty() ? std::string("_") : g_curMod;
    key = ns + ":" + key;
    if (a.size() >= 2) {
      i64 v = A(1);
      bool found = false;
      for (auto& kv : g_mv) if (kv.first == key) { kv.second = v; found = true; break; }
      if (!found) g_mv.push_back({key, v});
      g_mvDirty = true;
      return v;
    }
    for (auto& kv : g_mv) if (kv.first == key) return kv.second;
    return 0;
  }
  if (n == "toast") {
    char buf[400]; size_t k = 0;
    for (size_t i = 0; i < a.size(); i++) {
      std::string part;
      if (a[i] && a[i]->k == Expr::STR) part = a[i]->name;
      else { char t[32]; snprintf(t, sizeof t, "%lld", (long long)eval(a[i], r)); part = t; }
      size_t l = part.size(); if (k + l >= sizeof buf) l = sizeof buf - k - 1;
      memcpy(buf + k, part.data(), l); k += l;
    }
    buf[k] = 0;
    host_toast(buf);
    return 0;
  }
  if (n == "log") {
    char buf[600]; size_t k = 0;
    for (auto* x : a) {
      if (x->k == Expr::STR) {
        size_t l = x->name.size(); if (k + l >= sizeof buf) l = sizeof buf - k - 1;
        memcpy(buf + k, x->name.data(), l); k += l;
      } else {
        char t[32]; int m = snprintf(t, sizeof t, " %lld", (long long)eval(x, r));
        if (m > 0 && k + (size_t)m < sizeof buf) { memcpy(buf + k, t, (size_t)m); k += (size_t)m; }
      }
    }
    buf[k < sizeof buf ? k : sizeof buf - 1] = 0;
    if (g_errlog < 1200) { rlog("rtmod: %s", buf); g_errlog++; }
    return 0;
  }
  return 0;
}

i64 eval(Expr* e, Run& r) {
  if (!e) return 0;
  switch (e->k) {
    case Expr::NUM: return e->num;
    case Expr::STR: return 0;
    case Expr::VAR: return g_vars[(size_t)e->var];
    case Expr::FIELD: {
      u64 a = (u64)eval(e->a, r);
      if (!a || !greadable(a)) return 0;
      switch ((int)e->num) {
        case 0: return rd32(a + 0x58);
        case 1: return rd32(a + 0x5c);
        case 2: return rd32(a + 0x60);
        case 3: return rd16(a + 0x54);
        case 4: return rd32(a + 0x08);
        default: {
          u64 s = (u64)rd64(a + 0x130);
          if (!s || !greadable(s)) return 0;
          switch ((int)e->num) { case 5: return rd32(s + 0); case 6: return rd32(s + 8); case 7: return rd32(s + 4) >> 12; default: return rd32(s + 12); }
        }
      }
    }
    case Expr::INDEX: {
      i64 v = eval(e->a, r);
      i64 i = eval(e->b, r);
      if (!isList(v)) return 0;
      auto& l = listOf(v);
      return (i >= 0 && i < (i64)l.size()) ? l[(size_t)i] : 0;
    }
    case Expr::LIST: {
      std::vector<i64> l; l.reserve(e->args.size());
      for (auto* x : e->args) l.push_back(eval(x, r));
      g_lists.push_back(std::move(l));
      return LIST_BASE - (i64)(g_lists.size() - 1);
    }
    case Expr::UN: { i64 v = eval(e->a, r); return e->op == '-' ? -v : (v == 0 ? 1 : 0); }
    case Expr::BIN: {
      if (e->op == '&') { i64 x = eval(e->a, r); return x ? eval(e->b, r) : 0; }
      if (e->op == '|') { i64 x = eval(e->a, r); return x ? x : eval(e->b, r); }
      i64 x = eval(e->a, r), y = eval(e->b, r);
      switch (e->op) {
        case '+': return x + y;
        case '-': return x - y;
        case '*': return x * y;
        case '/': return y ? x / y : 0;
        case '%': return y ? x % y : 0;
        case '<': return e->all ? x <= y : x < y;
        case '>': return e->all ? x >= y : x > y;
        case '=': return x == y;
        case 'n': return x != y;
        case 'a': return x & y;
        case 'o': return x | y;
        default: return 0;
      }
    }
    case Expr::CALL: {
      for (auto& fn : g_fn) {
        if (fn.name != e->name) continue;
        for (size_t i = 0; i < fn.params.size(); i++) g_vars[(size_t)fn.params[i]] = i < e->args.size() ? eval(e->args[i], r) : 0;
        Run fr; fr.steps = r.steps;
        execBlock(fn.body, fr);
        r.steps = fr.steps;
        if (fr.aborted) r.aborted = true;
        return fr.ret ? fr.retVal : 0;
      }
      return callBuiltin(e->name, e->args, r);
    }
  }
  return 0;
}

void assign(Expr* lhs, i64 v, Run& r) {
  if (!lhs) return;
  if (lhs->k == Expr::VAR) { g_vars[(size_t)lhs->var] = v; return; }
  if (lhs->k == Expr::INDEX) {
    i64 h = eval(lhs->a, r); i64 i = eval(lhs->b, r);
    if (!isList(h)) return;
    auto& l = listOf(h);
    if (i >= 0 && i < (i64)l.size()) l[(size_t)i] = v;
    return;
  }
  if (lhs->k == Expr::FIELD) {
    u64 a = (u64)eval(lhs->a, r);
    if (!a || !greadable(a)) return;
    switch ((int)lhs->num) {
      case 0: wr32(a + 0x58, v); break;
      case 1: wr32(a + 0x5c, v); break;
      case 2: wr32(a + 0x60, v); break;
      case 3: wr16(a + 0x54, v); break;
      case 4: wr32(a + 0x08, v); break;
      case 5: case 7: { u64 s = (u64)rd64(a + 0x130); if (s && greadable(s)) { if (lhs->num == 5) wr32(s + 0, v); else wr32(s + 4, v << 12); } break; }
      default: break;
    }
  }
}

void execBlock(const std::vector<Stmt*>& b, Run& r) {
  for (Stmt* s : b) {
    if (r.aborted || r.ret) return;
    if (++r.steps > 300000) { r.aborted = true; rlog("rtmod: script stopped (too many steps)"); return; }
    switch (s->k) {
      case Stmt::ASSIGN: assign(s->target, eval(s->value, r), r); break;
      case Stmt::EXPR: { Expr* e = s->target; if (e && e->k == Expr::CALL) eval(e, r); break; }
      case Stmt::IF:
        if (eval(s->value, r)) execBlock(s->body, r);
        else if (!s->els.empty()) execBlock(s->els, r);
        break;
      case Stmt::FOR: {
        std::vector<i64> vals;
        for (auto* e : s->list) {
          i64 v = eval(e, r);
          if (isList(v)) for (i64 x : std::vector<i64>(listOf(v))) vals.push_back(x);
          else vals.push_back(v);
        }
        for (i64 v : vals) {
          g_vars[(size_t)s->var] = v;
          execBlock(s->body, r);
          if (r.aborted || r.ret || r.brk) break;
          if (r.cont) r.cont = false;
        }
        r.brk = false; r.cont = false;
        break;
      }
      case Stmt::WHILE: {
        int guard = 0;
        while (eval(s->value, r)) {
          execBlock(s->body, r);
          if (r.aborted || r.ret || r.brk) break;
          if (r.cont) r.cont = false;
          if (++guard > 10000) { r.aborted = true; rlog("rtmod: script stopped (while loop too long)"); break; }
        }
        r.brk = false; r.cont = false;
        break;
      }
      case Stmt::BREAK: r.brk = true; return;
      case Stmt::CONT: r.cont = true; return;
      case Stmt::RET: r.ret = true; r.retVal = s->ret ? eval(s->ret, r) : 0; return;
    }
  }
}

void runHandlers(int kind) {
  std::string prev = g_curMod;
  for (auto& h : g_h) if (h.kind == kind) { g_curMod = h.mod; Run r; execBlock(h.body, r); }
  g_curMod = prev;
}

bool isActiveMod(const std::string& id) { for (auto& m : g_activeMods) if (m == id) return true; return false; }

// Mod save data: one file per active mod, "<key> <value>" lines. Only mods that are enabled (present in the runtime
// file with a #!mod line) are ever read or written, so a disabled mod keeps its data on disk untouched.
void saveVars() {
  if (!g_mvDirty || g_savesDir.empty()) return;
  for (auto& mod : g_activeMods) {
    std::string prefix = mod + ":";
    bool any = false;
    for (auto& kv : g_mv) if (kv.first.rfind(prefix, 0) == 0) { any = true; break; }
    std::string path = g_savesDir + "/" + mod + ".sav";
    if (!any) { remove(path.c_str()); continue; }
    std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) continue;
    fprintf(f, "#!mod %s\n", mod.c_str());  // owner: only this mod's script may load these values
    for (auto& kv : g_mv) if (kv.first.rfind(prefix, 0) == 0)
      fprintf(f, "%s %lld\n", kv.first.c_str() + prefix.size(), (long long)kv.second);
    fclose(f);
    rename(tmp.c_str(), path.c_str());
  }
  g_mvDirty = false;
}
}  // namespace

void rtmods_settings(const char* path) {
  g_set.clear();
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) return;
  char line[1024];
  while (fgets(line, sizeof line, f)) {
    char* p = line; while (*p == ' ' || *p == '\t') p++;
    if (!*p || *p == '#') continue;
    char key[64] = ""; long long v = 0;
    if (sscanf(p, "%63s %lld", key, &v) >= 1) g_set.push_back({key, (i64)v});
  }
  fclose(f);
  rlog("rtmods: %zu mod setting(s) from %s", g_set.size(), path);
}

void rtmods_modsaves(const char* dir) {
  g_savesDir = dir ? dir : "";
  if (!g_savesDir.empty()) rlog("rtmods: mod save folder %s", g_savesDir.c_str());
}

// Before the translation: reads the "hook <rva> [skip <rva>]:" lines of the runtime mod file and registers them as
// code hooks (ids 60..89). A script handler with the same "hook" line body then runs before that instruction with
// reg()/setreg()/skip() to read and change the game's registers.
void rtmods_preload(Recomp& r, const char* path) {
  g_hooks.clear();
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) return;
  char line[1024];
  while (fgets(line, sizeof line, f)) {
    char* p = line; while (*p == ' ' || *p == '\t') p++;
    if (strncmp(p, "hook", 4) || (p[4] != ' ' && p[4] != '\t')) continue;
    p += 4; while (*p == ' ' || *p == '\t') p++;
    char* e = nullptr;
    long long rva = strtoll(p, &e, 0);
    if (e == p) continue;
    p = e; long long skip = 0;
    char* sk = strstr(p, "skip");
    if (sk) { p = sk + 4; skip = strtoll(p, &e, 0); if (e == p) skip = 0; }
    if (rva <= 0 || g_hooks.size() >= 30) continue;
    size_t k = g_hooks.size();
    g_hooks.push_back({(u32)rva, (u32)skip});
    r.hooks.push_back({(u32)rva, (u32)skip, (u32)(60 + k)});
  }
  fclose(f);
  if (!g_hooks.empty()) rlog("rtmods: %zu script code hook(s) registered before translation", g_hooks.size());
}

void rtmods_flags(u32* on) {
  for (size_t i = 0; i < g_hooks.size() && 60 + i < 90; i++) on[60 + i] = 1;
}

void rtmods_codehook(Ctx* c, u32 k) {
  if (!g_loaded || k >= g_hooks.size()) return;
  u32 rva = g_hooks[k].rva;
  Ctx* prevCtx = g_hookCtx; bool prevSkip = g_hookSkip;
  g_hookCtx = c; g_hookSkip = false;
  std::string prev = g_curMod;
  for (auto& h : g_h) if (h.kind == 7 && h.hookRva == rva) { g_curMod = h.mod; Run r; execBlock(h.body, r); }
  g_curMod = prev;
  if (g_hookSkip) c->skip = 1;
  g_hookCtx = prevCtx; g_hookSkip = prevSkip;
}

void rtmods_load(const char* path) {
  g_h.clear(); g_fn.clear(); g_vars.clear(); g_varnames.clear(); g_lists.clear(); g_mv.clear(); g_activeMods.clear();
  g_loaded = false; g_errlog = 0; g_mvDirty = false; g_curMod.clear(); g_loadPending = false;
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) { rlog("rtmods: cannot open %s", path); return; }
  std::string src; char chunk[4096];
  for (size_t n; (n = fread(chunk, 1, sizeof chunk, f)) > 0;) src.append(chunk, n);
  fclose(f);
  Parser P; std::string err;
  if (!lex(src.c_str(), P.tk, err)) { rlog("rtmods: %s", err.c_str()); return; }
  std::vector<Stmt*> init = parseBlock(P, nullptr, nullptr);
  if (P.err) { rlog("rtmods: script error near token '%s' (skipped)", (P.cur().t == T_ID || P.cur().t == T_OP) ? P.cur().s.c_str() : "?"); g_h.clear(); g_fn.clear(); return; }
  g_loaded = true; g_frames = 0; g_have_map = false; g_lastTalk = 0; g_lastBtn = 0;
  // active mods: every mod named after a #!mod line of the runtime file (only enabled mods are merged into it)
  for (auto& tk : P.tk) if (tk.t == T_MOD && !isActiveMod(tk.s)) g_activeMods.push_back(tk.s);
  // load the save data of the enabled mods only
  if (!g_savesDir.empty()) {
    size_t loaded = 0;
    for (auto& mod : g_activeMods) {
      std::string sp = g_savesDir + "/" + mod + ".sav";
      FILE* v = fopen(sp.c_str(), "r");
      if (!v) continue;
      bool mine = true;
      char line[512];
      while (fgets(line, sizeof line, v)) {
        char* q = line; while (*q == ' ' || *q == '\t') q++;
        if (*q == '#') {
          // header written by the mod save system: #!mod <owner>. A file owned by another mod is never loaded.
          if (!strncmp(q, "#!mod ", 6)) {
            std::string owner = q + 6; while (!owner.empty() && (owner.back() == '\n' || owner.back() == '\r' || owner.back() == ' ')) owner.pop_back();
            if (!owner.empty() && owner != mod) { mine = false; rlog("rtmods: %s belongs to mod %s, not %s (skipped)", sp.c_str(), owner.c_str(), mod.c_str()); break; }
          }
          continue;
        }
        char k[128]; long long x;
        if (sscanf(q, "%127s %lld", k, &x) == 2) { g_mv.push_back({mod + ":" + k, (i64)x}); loaded++; }
      }
      fclose(v);
      if (!mine) continue;
    }
    rlog("rtmods: %zu saved value(s) loaded for %zu active mod(s)", loaded, g_activeMods.size());
  }
  // bind event globals so scripts can name them even when empty
  varOf("map"); varOf("map_old"); varOf("slot"); varOf("char"); varOf("talk"); varOf("input"); varOf("input_all");
  varOf("ev"); varOf("ev_a"); varOf("ev_b");
  rlog("rtmods: %zu handler(s), %zu func(s), %zu variable(s) from %s", g_h.size(), g_fn.size(), g_varnames.size(), path);
  { Run r; g_curMod.clear(); execBlock(init, r); }   // top level statements run once at start (an init block)
}

void rtmods_tick() {
  if (!g_loaded) return;
  u64 p = actorAt(0);
  if (!p) return;
  if (g_loadPending) { g_loadPending = false; rlog("rtmods: save slot opened -> on load"); runHandlers(6); }  // save file was opened for reading: restored world
  if (g_savePending) { g_savePending = false; rlog("rtmods: save slot written -> on save"); runHandlers(8); }
  g_frames++;
  u32 map = rd16(p + 0x54);
  if (!g_have_map || map != g_lastMap) {
    u32 old = g_lastMap; g_lastMap = map; g_have_map = true;
    g_vars[(size_t)varOf("map")] = map; g_vars[(size_t)varOf("map_old")] = old;
    runHandlers(1);
  }
  for (auto& h : g_h) if (h.kind == 0) {
    int every = h.every < 1 ? 1 : h.every;
    if (g_frames % (unsigned)every == 0) { g_curMod = h.mod; Run r; execBlock(h.body, r); }
  }
  g_curMod.clear();
  // on talk: g_currentInteractionNpc pointer changes (talk starts / ends)
  u64 talk = rd64(Recomp::BASE + INTERACTION_NPC);
  if (talk != g_lastTalk) {
    g_lastTalk = talk;
    if (talk && greadable(talk)) {
      g_vars[(size_t)varOf("talk")] = rd32(talk + 8);
      runHandlers(3);
    }
  }
  // on input: a pad button went down
  u32 b = pad_buttons();
  u32 press = b & ~g_lastBtn;
  g_lastBtn = b;
  if (press) {
    g_vars[(size_t)varOf("input")] = press; g_vars[(size_t)varOf("input_all")] = b;
    runHandlers(4);
  }
  saveVars();
}

int rtmods_setting(const char* key, int def) {
  if (!key) return def;
  for (auto& kv : g_set) if (kv.first == key) return (int)kv.second;
  return def;
}

void rtmods_event_recruit(int slot, int ch) {
  if (!g_loaded) return;
  g_vars[(size_t)varOf("slot")] = slot; g_vars[(size_t)varOf("char")] = ch;
  runHandlers(2);
}

void rtmods_event_load() { g_loadPending = true; }
void rtmods_event_save() { g_savePending = true; }
