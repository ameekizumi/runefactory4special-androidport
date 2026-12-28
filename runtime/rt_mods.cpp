// Runtime mods: a small script language the app interprets, so a mod can add behaviour to the running game without
// changing the app. With no mod carrying rf4s-runtime.txt nothing is loaded and the app does nothing extra.
//
// A mod .zip may contain rf4s-runtime.txt (the app joins the enabled mods into one file, argument rtmods=<path>).
//
//   # comment
//   on mapchange:                 # runs once when the player's map id (actor +0x54) changes
//   on tick every 12:             # every 12 frames (every 1 = each frame); "on tick:" = each frame
//   on recruit:                   # when a companion is put into a slot; globals slot (0..3) and char (char id) are set
//     ...statements...
//   end
//
// Statements:  name = expr          x.y = expr  (field write)      if cond: ... else if ...: ... else: ... end
//              for v in e1, e2, ...: ... end      while cond: ... end      break    continue     call(...)
// Expressions: numbers (0x.. ok), "strings", variables, + - * / %, == != < <= > >=, && ||, !, unary -,
//              field access on an actor pointer value:  .x .y .z .map .char   (addresses actor+0x58/5c/60/54/8)
// Builtins:    player()  party(i)  tiles(n)  dist2(a,b)  abs(n)  min(a,b)  max(a,b)
//              peek8/16/32(addr) peek64(addr) poke8/16/32(addr, val) guest(rva)   log(a, b, "text", ...)
//              (pointer fields: party(i), player() return absolute guest addresses; guest(rva) = 0x140000000 + rva)
// Every event body has a step limit (300000 statements) so a wrong script cannot hang the game.
#include "rt.h"
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {

// ---------- values & memory helpers
const u64 PLAYER_ARRAY = 0xe15078;  // g_playerActor[]: 0 player, 1..4 companions
u64 actorAt(int i) {
  if (i < 0 || i > 4) return 0;
  u64 p = *(u64*)(Recomp::BASE + PLAYER_ARRAY + 8 * (u64)i);
  return p && !(p & 3) && greadable(p) ? p : 0;
}
int rd32(u64 a) { return greadable(a) ? *(int*)a : 0; }
u16 rd16(u64 a) { return greadable(a) ? *(u16*)a : 0; }
u32 rd8(u64 a) { return greadable(a) ? *(u8*)a : 0; }
void wr32(u64 a, i64 v) { if (greadable(a)) *(int*)a = (int)v; }
void wr16(u64 a, i64 v) { if (greadable(a)) *(u16*)a = (u16)v; }
void wr8(u64 a, i64 v) { if (greadable(a)) *(u8*)a = (u8)v; }

// ---------- tokens
enum Tk { T_END, T_NL, T_NUM, T_ID, T_STR, T_OP };
struct Tok { Tk t = T_END; i64 n = 0; std::string s; };

struct Parser {
  std::vector<Tok> tk;
  size_t p = 0;
  bool err = false;

  Tok& cur() { return tk[p < tk.size() ? p : tk.size() - 1]; }
  Tok& peek(size_t d = 1) { return tk[p + d < tk.size() ? p + d : tk.size() - 1]; }
  void adv() { if (p + 1 < tk.size()) p++; }
  bool isOp(const char* o) { return cur().t == T_OP && cur().s == o; }
  bool isId(const char* o) { return cur().t == T_ID && cur().s == o; }
  void skipNL() { while (cur().t == T_NL) adv(); }
  bool eatOp(const char* o) { if (isOp(o)) { adv(); return true; } return false; }
};

// ---------- AST
struct Expr {
  enum K { NUM, STR, VAR, FIELD, CALL, UN, BIN } k = NUM;
  i64 num = 0;       // NUM value, or field id for FIELD
  int var = -1;
  std::string name;  // STR text, CALL name
  char op = 0;
  int all = 0;   // for <= >= (!= uses op 'n')
  Expr* a = nullptr;
  Expr* b = nullptr;
  std::vector<Expr*> args;
};
struct Stmt {
  enum K { ASSIGN, IF, FOR, WHILE, EXPR, BREAK, CONT } k = EXPR;
  Expr* target = nullptr;  // lvalue (VAR or FIELD)
  Expr* value = nullptr;   // rhs / condition
  std::vector<Stmt*> body, els;
  int var = -1;            // loop variable
  std::vector<Expr*> list; // for: items
  std::vector<Expr*> args; // expression statement call args are in target
};
enum HK { H_TICK, H_MAPCHANGE, H_RECRUIT };
struct Handler { HK kind = H_TICK; int every = 1; std::vector<Stmt*> body; };

std::vector<Handler> g_h;
std::vector<i64> g_vars;
std::vector<std::string> g_varnames;
int g_var_slot = -1, g_var_char = -1;
bool g_loaded = false;
unsigned g_frames = 0;
u32 g_lastMap = (u32)-1;
bool g_have_map = false;
int g_errlog = 0;

int varOf(const std::string& n) {
  for (size_t i = 0; i < g_varnames.size(); i++) if (g_varnames[i] == n) return (int)i;
  g_varnames.push_back(n); g_vars.push_back(0);
  return (int)g_varnames.size() - 1;
}

// ---------- lexer
bool lex(const char* src, std::vector<Tok>& out, std::string& err) {
  const char* s = src;
  while (*s) {
    char c = *s;
    if (c == ' ' || c == '\t' || c == '\r') { s++; continue; }
    if (c == '\n') { out.push_back({T_NL, 0, ""}); s++; continue; }
    if (c == '#') { while (*s && *s != '\n') s++; continue; }
    if ((c >= '0' && c <= '9')) {
      char* e = nullptr;
      long long v = strtoll(s, &e, 0);
      out.push_back({T_NUM, (i64)v, ""}); s = e; continue;
    }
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
    if (strchr("+-*/%<>!=(),:.", c)) { out.push_back({T_OP, 0, std::string(1, c)}); s++; continue; }
    err = std::string("unexpected character: ") + c; return false;
  }
  out.push_back({T_END, 0, ""});
  return true;
}

// ---------- parser
Expr* newExpr(Expr::K k) { Expr* e = new Expr(); e->k = k; return e; }
Stmt* newStmt(Stmt::K k) { Stmt* s = new Stmt(); s->k = k; return s; }

int fieldId(const std::string& n) {
  if (n == "x") return 0; if (n == "y") return 1; if (n == "z") return 2; if (n == "map") return 3; if (n == "char") return 4;
  return -1;
}

Expr* parseExpr(Parser& P);

Expr* parsePrimary(Parser& P) {
  Tok& t = P.cur();
  if (t.t == T_NUM) { Expr* e = newExpr(Expr::NUM); e->num = t.n; P.adv(); return e; }
  if (t.t == T_STR) { Expr* e = newExpr(Expr::STR); e->name = t.s; P.adv(); return e; }
  if (t.t == T_ID) {
    std::string n = t.s; P.adv();
    if (P.isOp("(")) {
      Expr* e = newExpr(Expr::CALL); e->name = n;
      P.adv();
      if (!P.isOp(")")) {
        for (;;) {
          e->args.push_back(parseExpr(P));
          if (P.eatOp(",")) continue;
          break;
        }
      }
      if (!P.eatOp(")")) P.err = true;
      return e;
    }
    Expr* e = newExpr(Expr::VAR); e->var = varOf(n); e->name = n; return e;
  }
  if (P.eatOp("(")) { Expr* e = parseExpr(P); if (!P.eatOp(")")) P.err = true; return e; }
  P.err = true; return newExpr(Expr::NUM);
}

Expr* parsePostfix(Parser& P) {
  Expr* e = parsePrimary(P);
  while (P.isOp(".")) {
    P.adv();
    if (P.cur().t != T_ID) { P.err = true; break; }
    int f = fieldId(P.cur().s); P.adv();
    if (f < 0) { P.err = true; break; }
    Expr* fld = newExpr(Expr::FIELD); fld->a = e; fld->num = f; fld->name = "field"; e = fld;
  }
  return e;
}

Expr* parseUnary(Parser& P) {
  if (P.isOp("-") || P.isOp("!")) {
    char op = P.cur().s[0]; P.adv();
    Expr* e = newExpr(Expr::UN); e->op = op; e->a = parseUnary(P); return e;
  }
  return parsePostfix(P);
}

Expr* parseMul(Parser& P) {
  Expr* e = parseUnary(P);
  while (P.isOp("*") || P.isOp("/") || P.isOp("%")) {
    char op = P.cur().s[0]; P.adv();
    Expr* b = newExpr(Expr::BIN); b->op = op; b->a = e; b->b = parseUnary(P); e = b;
  }
  return e;
}
Expr* parseAdd(Parser& P) {
  Expr* e = parseMul(P);
  while (P.isOp("+") || P.isOp("-")) {
    char op = P.cur().s[0]; P.adv();
    Expr* b = newExpr(Expr::BIN); b->op = op; b->a = e; b->b = parseMul(P); e = b;
  }
  return e;
}
Expr* parseCmp(Parser& P) {
  Expr* e = parseAdd(P);
  while (P.cur().t == T_OP && (P.cur().s == "==" || P.cur().s == "!=" || P.cur().s == "<" || P.cur().s == "<=" || P.cur().s == ">" || P.cur().s == ">=")) {
    std::string o = P.cur().s; P.adv();
    Expr* b = newExpr(Expr::BIN); b->op = o[0] == '=' ? '=' : o[0] == '!' ? 'n' : o[0]; b->all = (int)(o.size() > 1);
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

std::vector<Stmt*> parseBlock(Parser& P, const char* stop1, const char* stop2);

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
    if (P.cur().t == T_ID && ((stop1 && P.cur().s == stop1) || (stop2 && P.cur().s == stop2))) break;
    // parse one statement
    if (P.isId("on")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      std::string hook = P.cur().s; P.adv();
      Handler h;
      if (hook == "tick") {
        h.kind = H_TICK; h.every = 1;
        if (P.isId("every")) { P.adv(); if (P.cur().t == T_NUM) { h.every = (int)P.cur().n; P.adv(); } else P.err = true; }
      } else if (hook == "mapchange") h.kind = H_MAPCHANGE;
      else if (hook == "recruit") h.kind = H_RECRUIT;
      else { P.err = true; break; }
      if (!P.eatOp(":")) { P.err = true; break; }
      h.body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      g_h.push_back(h);
      continue;
    }
    if (P.isId("if")) {
      P.adv();
      out.push_back(parseIf(P));
      continue;
    }
    if (P.isId("for")) {
      P.adv();
      if (P.cur().t != T_ID) { P.err = true; break; }
      Stmt* s = newStmt(Stmt::FOR);
      s->var = varOf(P.cur().s); P.adv();
      if (!P.isId("in")) { P.err = true; break; }
      P.adv();
      for (;;) {
        s->list.push_back(parseExpr(P));
        if (P.eatOp(",")) continue;
        break;
      }
      if (!P.eatOp(":")) { P.err = true; break; }
      s->body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      out.push_back(s);
      continue;
    }
    if (P.isId("while")) {
      P.adv();
      Stmt* s = newStmt(Stmt::WHILE);
      s->value = parseExpr(P);
      if (!P.eatOp(":")) { P.err = true; break; }
      s->body = parseBlock(P, "end", nullptr);
      if (!P.isId("end")) { P.err = true; break; }
      P.adv();
      out.push_back(s);
      continue;
    }
    if (P.isId("break")) { P.adv(); out.push_back(newStmt(Stmt::BREAK)); continue; }
    if (P.isId("continue")) { P.adv(); out.push_back(newStmt(Stmt::CONT)); continue; }
    // expression or assignment
    Expr* e = parseExpr(P);
    if (P.eatOp("=")) {
      Expr* v = parseExpr(P);
      Stmt* s = newStmt(Stmt::ASSIGN); s->target = e; s->value = v; out.push_back(s);
    } else {
      Stmt* s = newStmt(Stmt::EXPR); s->target = e; out.push_back(s);
    }
    if (P.err) break;
    // statement must end at newline or EOF or block keyword
    if (P.cur().t == T_NL) P.adv();
  }
  return out;
}

// ---------- evaluator
struct Run { long steps = 0; bool brk = false, cont = false; bool aborted = false; };

i64 eval(Expr* e, Run& r);

i64 callBuiltin(const std::string& n, std::vector<Expr*>& a, Run& r) {
  auto A = [&](size_t i) -> i64 { return i < a.size() ? eval(a[i], r) : 0; };
  if (n == "player") return (i64)actorAt(0);
  if (n == "party") return (i64)actorAt((int)A(0));
  if (n == "tiles") return A(0) * 32768;          // 1 tile = 8 script units = 8 << 12 world units
  if (n == "dist2") {
    u64 p = (u64)A(0), q = (u64)A(1);
    i64 dx = (i64)rd32(p + 0x58) - rd32(q + 0x58), dy = (i64)rd32(p + 0x5c) - rd32(q + 0x5c);
    return dx * dx + dy * dy;
  }
  if (n == "abs") { i64 v = A(0); return v < 0 ? -v : v; }
  if (n == "min") { i64 x = A(0), y = A(1); return x < y ? x : y; }
  if (n == "max") { i64 x = A(0), y = A(1); return x > y ? x : y; }
  if (n == "guest") return (i64)(Recomp::BASE + (u64)A(0));       // absolute guest address of an RF4S.exe RVA
  if (n == "peek32") return rd32((u64)A(0));
  if (n == "peek16") return rd16((u64)A(0));
  if (n == "peek64") { u64 a = (u64)A(0); return greadable(a) ? (i64)*(u64*)a : 0; }
  if (n == "peek8") return rd8((u64)A(0));
  if (n == "poke32") { wr32((u64)A(0), A(1)); return 0; }
  if (n == "poke16") { wr16((u64)A(0), A(1)); return 0; }
  if (n == "poke8") { wr8((u64)A(0), A(1)); return 0; }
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
    if (g_errlog < 200) { rlog("rtmod: %s", buf); g_errlog++; }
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
        default: return rd32(a + 0x08);
      }
    }
    case Expr::UN: {
      i64 v = eval(e->a, r);
      return e->op == '-' ? -v : (v == 0 ? 1 : 0);
    }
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
        case '=': return x == y;                      // ==
        case 'n': return x != y;                      // !=
        default: return 0;
      }
    }
    case Expr::CALL: {
      if (e->name == "log") return callBuiltin(e->name, e->args, r);
      // simple builtins: evaluate args into a small vector
      std::vector<Expr*> args;
      if (e->args.size() <= 4) { args = e->args; }
      return callBuiltin(e->name, args, r);
    }
  }
  return 0;
}

void assign(Expr* lhs, i64 v, Run& r) {
  if (!lhs) return;
  if (lhs->k == Expr::VAR) { g_vars[(size_t)lhs->var] = v; return; }
  if (lhs->k == Expr::FIELD) {
    u64 a = (u64)eval(lhs->a, r);
    if (!a || !greadable(a)) return;
    switch ((int)lhs->num) {
      case 0: wr32(a + 0x58, v); break;
      case 1: wr32(a + 0x5c, v); break;
      case 2: wr32(a + 0x60, v); break;
      case 3: wr16(a + 0x54, v); break;
      default: wr32(a + 0x08, v); break;
    }
  }
}

void execBlock(const std::vector<Stmt*>& b, Run& r) {
  for (Stmt* s : b) {
    if (r.aborted) return;
    if (++r.steps > 300000) { r.aborted = true; rlog("rtmod: script stopped (too many steps)"); return; }
    switch (s->k) {
      case Stmt::ASSIGN: assign(s->target, eval(s->value, r), r); break;
      case Stmt::EXPR: {
        Expr* e = s->target;
        if (e && e->k == Expr::CALL) callBuiltin(e->name, e->args, r);
        break;
      }
      case Stmt::IF:
        if (eval(s->value, r)) execBlock(s->body, r);
        else if (!s->els.empty()) execBlock(s->els, r);   // else block, or a single nested if (else if)
        break;
      case Stmt::FOR: {
        std::vector<i64> vals; vals.reserve(s->list.size());
        for (auto* e : s->list) vals.push_back(eval(e, r));
        for (i64 v : vals) {
          g_vars[(size_t)s->var] = v;
          execBlock(s->body, r);
          if (r.aborted || r.brk) break;
          if (r.cont) { r.cont = false; }
        }
        r.brk = false; r.cont = false;
        break;
      }
      case Stmt::WHILE: {
        int guard = 0;
        while (eval(s->value, r)) {
          execBlock(s->body, r);
          if (r.aborted || r.brk) break;
          if (r.cont) r.cont = false;
          if (++guard > 10000) { r.aborted = true; rlog("rtmod: script stopped (while loop too long)"); break; }
        }
        r.brk = false; r.cont = false;
        break;
      }
      case Stmt::BREAK: r.brk = true; return;
      case Stmt::CONT: r.cont = true; return;
    }
  }
}

void runHandlers(HK kind) {
  for (auto& h : g_h) {
    if (h.kind != kind) continue;
    Run r;
    execBlock(h.body, r);
  }
}

}  // namespace

void rtmods_load(const char* path) {
  g_h.clear(); g_vars.clear(); g_varnames.clear();
  g_loaded = false; g_errlog = 0;
  if (!path || !*path) return;
  FILE* f = fopen(path, "r");
  if (!f) { rlog("rtmods: cannot open %s", path); return; }
  std::string src;
  char chunk[4096];
  for (size_t n; (n = fread(chunk, 1, sizeof chunk, f)) > 0;) src.append(chunk, n);
  fclose(f);
  Parser P;
  std::string err;
  if (!lex(src.c_str(), P.tk, err)) { rlog("rtmods: %s", err.c_str()); return; }
  parseBlock(P, nullptr, nullptr);
  if (P.err) { rlog("rtmods: script error near token '%s' (skipped)", P.cur().t == T_ID || P.cur().t == T_OP ? P.cur().s.c_str() : "?"); g_h.clear(); return; }
  g_var_slot = varOf("slot"); g_var_char = varOf("char");
  g_loaded = true; g_frames = 0; g_have_map = false;
  rlog("rtmods: %zu handler(s), %zu variable(s) from %s", g_h.size(), g_varnames.size(), path);
}

void rtmods_tick() {
  if (!g_loaded || g_h.empty()) return;
  u64 p = actorAt(0);
  if (!p) return;
  g_frames++;
  u32 map = rd16(p + 0x54);
  if (!g_have_map || map != g_lastMap) {
    g_have_map = true; g_lastMap = map;
    runHandlers(H_MAPCHANGE);
  }
  for (auto& h : g_h) {
    if (h.kind != H_TICK) continue;
    int every = h.every < 1 ? 1 : h.every;
    if (g_frames % (unsigned)every == 0) { Run r; execBlock(h.body, r); }
  }
}

void rtmods_event_recruit(int slot, int ch) {
  if (!g_loaded) return;
  if (g_var_slot >= 0) g_vars[(size_t)g_var_slot] = slot;
  if (g_var_char >= 0) g_vars[(size_t)g_var_char] = ch;
  runHandlers(H_RECRUIT);
}
