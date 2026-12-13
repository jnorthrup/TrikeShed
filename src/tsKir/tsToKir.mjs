// A TypeScript module's checked AST, read from tsgo through TypeScript 7's sync API, as kir: the IR the Kotlin importer
// (src/kirPlugin IrToKir) writes, for the same Son pipeline and JVM backend. Each top-level function is a static of the
// module's facade; TS number is kotlin.Double and boolean kotlin.Boolean. A construct outside this is refused, by kind.
// node tsToKir.mjs <tsconfig.json> <facade internal name, e.g. borg/trikeshed/ts/KernelsTs> <out.mlir>
import { API, SignatureKind } from "typescript/unstable/sync";
import { SyntaxKind, NodeFlags } from "typescript/unstable/ast";
import { writeFileSync } from "node:fs";

const [cfg, facade, outPath] = process.argv.slice(2);
const pkg = facade.substring(0, facade.lastIndexOf("/")).replaceAll("/", ".");
const api = new API({ cwd: process.cwd() });
const proj = api.updateSnapshot({ openProject: cfg }).getProjects()[0];
const checker = proj.checker;
const diags = proj.program.getSyntacticDiagnostics().concat(proj.program.getSemanticDiagnostics());
if (diags.length) { console.error(`tsgo: ${diags.length} diagnostics`); api.close(); process.exit(1); }

class Unimported extends Error {}
const T = (k) => `!kir.type<"${k}">`;
const C = (k) => `!kir.cell<"${k}">`;
const DOUBLE = "kotlin.Double", BOOL = "kotlin.Boolean", UNIT = "kotlin.Unit";

/** A checker type as the Kotlin type kir carries it as. */
function ktype(t) {
  const s = checker.typeToString(t);
  if (s === "number") return DOUBLE;
  if (s === "boolean" || s === "true" || s === "false") return BOOL;
  if (s === "void") return UNIT;
  throw new Unimported(`a value of type ${s}`);
}
const f64 = (x) => { const b = Buffer.alloc(8); b.writeDoubleBE(x); return "0x" + b.toString("hex").toUpperCase(); };

let next, out, scopes, typeOf;
const fresh = (k) => { const r = `%v${next++}`; typeOf[r] = k; return r; };
const emit = (ind, s) => out.push(ind + s);
const bind = (name, v) => scopes[scopes.length - 1].set(name, v);
function lookup(name) { for (let i = scopes.length - 1; i >= 0; i--) if (scopes[i].has(name)) return scopes[i].get(name); throw new Unimported(`an unbound name ${name}`); }

const ARITH = { [SyntaxKind.PlusToken]: ["plus", "PLUS"], [SyntaxKind.MinusToken]: ["minus", "MINUS"],
  [SyntaxKind.AsteriskToken]: ["times", "MUL"], [SyntaxKind.SlashToken]: ["div", "DIV"], [SyntaxKind.PercentToken]: ["rem", "PERC"] };
const COMPOUND = { [SyntaxKind.PlusEqualsToken]: SyntaxKind.PlusToken, [SyntaxKind.MinusEqualsToken]: SyntaxKind.MinusToken,
  [SyntaxKind.AsteriskEqualsToken]: SyntaxKind.AsteriskToken, [SyntaxKind.SlashEqualsToken]: SyntaxKind.SlashToken, [SyntaxKind.PercentEqualsToken]: SyntaxKind.PercentToken };
const CMP = { [SyntaxKind.LessThanToken]: ["less", "LT"], [SyntaxKind.GreaterThanToken]: ["greater", "GT"],
  [SyntaxKind.LessThanEqualsToken]: ["lessOrEqual", "LTEQ"], [SyntaxKind.GreaterThanEqualsToken]: ["greaterOrEqual", "GTEQ"] };

function call(ind, callee, args, rk, origin) {
  const r = fresh(rk);
  emit(ind, `${r} = kir.call "${callee}"(${args.join(", ")}) : (${args.map((a) => T(typeOf[a])).join(", ")}) -> ${T(rk)}` + (origin ? ` {origin = "${origin}"}` : ""));
  return r;
}
const konst = (ind, k, lit) => { const r = fresh(k); emit(ind, `${r} = kir.const ${lit} -> ${T(k)}`); return r; };
const unit = (ind) => konst(ind, UNIT, "unit");
function read(ind, b) {
  if (!b.cell) return b.v;
  const r = fresh(b.k); emit(ind, `${r} = kir.cell_get ${b.v} : ${C(b.k)} -> ${T(b.k)}`); return r;
}
function write(ind, b, v) {
  if (!b.cell) throw new Unimported("an assignment to a const or parameter");
  emit(ind, `kir.cell_set ${b.v}, ${v} : ${C(b.k)}, ${T(b.k)}`);
}
/** kir.when of branches, each a condition and a value (thunks emitting at an indent); null as a condition is the else. */
function when(ind, rk, origin, branches) {
  const r = fresh(rk); const in1 = ind + "  ", in2 = ind + "    ";
  emit(ind, `${r} = kir.when {origin = "${origin}"} : ${T(rk)} {`);
  for (const [cond, val] of branches) {
    emit(in1, "kir.branch cond {"); const c = cond ? cond(in2) : konst(in2, BOOL, "true"); emit(in2, `kir.yield ${c} : ${T(BOOL)}`);
    emit(in1, "} then {"); const v = val(in2); if (v !== null) emit(in2, `kir.yield ${v} : ${T(rk)}`); emit(in1, "}");
  }
  emit(ind, "}");
  return r;
}
function arith(ind, op, a, b) {
  const [m, o] = ARITH[op];
  if (typeOf[a] !== DOUBLE || typeOf[b] !== DOUBLE) throw new Unimported("arithmetic on a non-number");
  return call(ind, `kotlin.Double.${m}(kotlin.Double)`, [a, b], DOUBLE, o);
}

function expr(ind, e) {
  switch (e.kind) {
    case SyntaxKind.NumericLiteral: return konst(ind, DOUBLE, `${f64(Number(e.text))} : f64`);
    case SyntaxKind.TrueKeyword: return konst(ind, BOOL, "true");
    case SyntaxKind.FalseKeyword: return konst(ind, BOOL, "false");
    case SyntaxKind.Identifier: return read(ind, lookup(e.text));
    case SyntaxKind.ParenthesizedExpression: return expr(ind, e.expression);
    case SyntaxKind.PrefixUnaryExpression:
      if (e.operator === SyntaxKind.MinusToken) return call(ind, "kotlin.Double.unaryMinus()", [expr(ind, e.operand)], DOUBLE, "UMINUS");
      if (e.operator === SyntaxKind.ExclamationToken) return call(ind, "kotlin.Boolean.not()", [expr(ind, e.operand)], BOOL, "EXCL");
      if (e.operator === SyntaxKind.PlusPlusToken || e.operator === SyntaxKind.MinusMinusToken) return step(ind, e.operand, e.operator, true);
      break;
    case SyntaxKind.PostfixUnaryExpression: return step(ind, e.operand, e.operator, false);
    case SyntaxKind.BinaryExpression: {
      const op = e.operatorToken.kind;
      if (op === SyntaxKind.EqualsToken || COMPOUND[op]) {
        if (e.left.kind !== SyntaxKind.Identifier) break;
        const b = lookup(e.left.text);
        const v = COMPOUND[op] ? arith(ind, COMPOUND[op], read(ind, b), expr(ind, e.right)) : expr(ind, e.right);
        write(ind, b, v); return v;
      }
      if (ARITH[op]) return arith(ind, op, expr(ind, e.left), expr(ind, e.right));
      if (CMP[op]) { const [m, o] = CMP[op]; const a = expr(ind, e.left), b = expr(ind, e.right);
        if (typeOf[a] !== DOUBLE || typeOf[b] !== DOUBLE) break;
        return call(ind, `kotlin.internal.ir.${m}(kotlin.Double,kotlin.Double)`, [a, b], BOOL, o); }
      if (op === SyntaxKind.EqualsEqualsEqualsToken || op === SyntaxKind.ExclamationEqualsEqualsToken) {
        const a = expr(ind, e.left), b = expr(ind, e.right);
        // === on numbers is IEEE equality (NaN unequal to itself, -0 equal to +0): Kotlin's ieee754equals
        const r = typeOf[a] === DOUBLE && typeOf[b] === DOUBLE ? call(ind, "kotlin.internal.ir.ieee754equals(kotlin.Double?,kotlin.Double?)", [a, b], BOOL, "EQEQ")
          : typeOf[a] === BOOL && typeOf[b] === BOOL ? call(ind, "kotlin.internal.ir.EQEQ(kotlin.Any?,kotlin.Any?)", [a, b], BOOL, "EQEQ") : null;
        if (r === null) break;
        return op === SyntaxKind.EqualsEqualsEqualsToken ? r : call(ind, "kotlin.Boolean.not()", [r], BOOL, "EXCLEQ");
      }
      if (op === SyntaxKind.AmpersandAmpersandToken || op === SyntaxKind.BarBarToken) {
        if (ktype(checker.getTypeAtLocation(e)) !== BOOL) break;
        const and = op === SyntaxKind.AmpersandAmpersandToken;
        return when(ind, BOOL, and ? "ANDAND" : "OROR", [
          [(i) => expr(i, e.left), and ? (i) => expr(i, e.right) : (i) => konst(i, BOOL, "true")],
          [null, and ? (i) => konst(i, BOOL, "false") : (i) => expr(i, e.right)]]);
      }
      break;
    }
    case SyntaxKind.ConditionalExpression:
      return when(ind, ktype(checker.getTypeAtLocation(e)), "IF", [[(i) => expr(i, e.condition), (i) => expr(i, e.whenTrue)], [null, (i) => expr(i, e.whenFalse)]]);
  }
  throw new Unimported(`an expression of kind ${SyntaxKind[e.kind]}`);
}
/** `x++`, `++x`, `x--`, `--x` on a number cell: the new value written, the old (postfix) or new (prefix) value read. */
function step(ind, operand, op, prefix) {
  if (operand.kind !== SyntaxKind.Identifier) throw new Unimported("an increment of a non-name");
  const b = lookup(operand.text); const old = read(ind, b);
  const nv = call(ind, `kotlin.Double.${op === SyntaxKind.PlusPlusToken ? "plus" : "minus"}(kotlin.Double)`, [old, konst(ind, DOUBLE, `${f64(1)} : f64`)], DOUBLE,
    (prefix ? "PREFIX_" : "POSTFIX_") + (op === SyntaxKind.PlusPlusToken ? "INCR" : "DECR"));
  write(ind, b, nv); return prefix ? nv : old;
}

/** A statement list in its own scope; true when it ends the function (a return, or an if whose both arms do). */
function block(ind, sts) {
  scopes.push(new Map());
  try { for (const s of sts) if (stmt(ind, s)) return true; return false; } finally { scopes.pop(); }
}
const body = (ind, s) => block(ind, s.kind === SyntaxKind.Block ? s.statements : [s]);
function declare(ind, list) {
  const isConst = (list.flags & NodeFlags.Const) !== 0;
  for (const d of list.declarations) {
    if (d.name.kind !== SyntaxKind.Identifier || !d.initializer) throw new Unimported("a declaration without a name or initializer");
    const v = expr(ind, d.initializer);
    if (isConst) { bind(d.name.text, { v, k: typeOf[v], cell: false }); continue; }
    const k = typeOf[v]; const c = `%v${next++}`;
    emit(ind, `${c} = kir.cell ${v} : ${T(k)} -> ${C(k)}`);
    bind(d.name.text, { v: c, k, cell: true });
  }
}
/** A loop: its condition, then its body and (a for's) incrementor; a return inside it is refused. */
function loop(ind, cond, s, incr) {
  const r = fresh(UNIT); const in1 = ind + "  ";
  emit(ind, `${r} = kir.while : ${T(UNIT)} cond {`);
  const c = cond ? expr(in1, cond) : konst(in1, BOOL, "true");
  emit(in1, `kir.yield ${c} : ${T(BOOL)}`);
  emit(ind, "} body {");
  if (body(in1, s)) throw new Unimported("a return inside a loop");
  if (incr) expr(in1, incr);
  unit(in1);
  emit(ind, "}");
}
function stmt(ind, s) {
  switch (s.kind) {
    case SyntaxKind.VariableStatement: declare(ind, s.declarationList); return false;
    case SyntaxKind.ExpressionStatement: expr(ind, s.expression); return false;
    case SyntaxKind.Block: return block(ind, s.statements);
    case SyntaxKind.ReturnStatement: { const v = s.expression ? expr(ind, s.expression) : unit(ind); emit(ind, `kir.return ${v} : ${T(typeOf[v])}`); return true; }
    case SyntaxKind.WhileStatement: loop(ind, s.expression, s.statement, null); return false;
    case SyntaxKind.ForStatement:
      scopes.push(new Map());
      try {
        if (s.initializer) { if (s.initializer.kind === SyntaxKind.VariableDeclarationList) declare(ind, s.initializer); else expr(ind, s.initializer); }
        loop(ind, s.condition, s.statement, s.incrementor);
      } finally { scopes.pop(); }
      return false;
    case SyntaxKind.IfStatement: {
      // an arm that returns ends in kir.return (no yield); the if ends the function when both arms do
      let ends = [false, false];
      const arm = (n, st) => (i) => { if (st && body(i, st)) { ends[n] = true; return null; } return unit(i); };
      when(ind, UNIT, "IF", [[(i) => expr(i, s.expression), arm(0, s.thenStatement)], [null, arm(1, s.elseStatement)]]);
      return ends[0] && ends[1];
    }
  }
  throw new Unimported(`a statement of kind ${SyntaxKind[s.kind]}`);
}

function func(f) {
  const sig = checker.getSignaturesOfType(checker.getTypeAtLocation(f.name), SignatureKind.Call)[0];
  const ps = sig.getParameters().map((p) => [p.name, ktype(checker.getTypeOfSymbol(p))]);
  const rk = ktype(checker.getReturnTypeOfSignature(sig));
  next = 0; out = []; scopes = [new Map()]; typeOf = {};
  const args = ps.map(([n, k]) => { const v = fresh(k); bind(n, { v, k, cell: false }); return v; });
  out.push(`  kir.func @"${pkg}.${f.name.text}(${ps.map(([, k]) => k).join(",")})" (${ps.map(([, k]) => T(k)).join(", ")}) -> ${T(rk)} attributes {facade = "${facade}"} {`);
  out.push(`  ^bb0(${args.map((a) => `${a}: ${T(typeOf[a])}`).join(", ")}):`);
  if (!block("    ", f.body.statements)) { if (rk !== UNIT) throw new Unimported("a function that can end without a return"); emit("    ", `kir.return ${unit("    ")} : ${T(UNIT)}`); }
  out.push("  }");
  return out.join("\n");
}

const funcs = [], refused = {};
for (const name of proj.rootFiles) for (const st of proj.program.getSourceFile(name).statements) {
  if (st.kind !== SyntaxKind.FunctionDeclaration) { refused[SyntaxKind[st.kind]] = (refused[SyntaxKind[st.kind]] ?? 0) + 1; continue; }
  try { funcs.push(func(st)); } catch (e) { if (!(e instanceof Unimported)) throw e; const k = `${st.name.text}: ${e.message}`; refused[k] = (refused[k] ?? 0) + 1; }
}
writeFileSync(outPath, "module {\n" + funcs.join("\n") + "\n}\n");
const n = Object.values(refused).reduce((a, b) => a + b, 0);
console.log(`ts: ${funcs.length} functions imported, ${n} declarations not: ${JSON.stringify(refused)}`);
api.close();
if (n) process.exit(1);
