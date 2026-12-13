// cases for the kernels as IEEE bits: specials (bounded where a kernel loops on its argument) and a seeded spread;
// with an argument, also Node's result per case
import { pathToFileURL } from "node:url";
const bits = (x) => { const b = Buffer.alloc(8); b.writeDoubleBE(x); return b.toString("hex"); };
const sp = [0, -0, 1, -1, 2, 0.5, 1.5, 7, 13, 97, 7919, 7917, 1e9, 2147483647, NaN, Infinity, -Infinity, Number.MIN_VALUE, Number.MAX_VALUE, 1e-300, 9007199254740991];
let s = 7; const rnd = () => { s = (s + 0x6D2B79F5) | 0; let t = Math.imul(s ^ (s >>> 15), 1 | s); t ^= t + Math.imul(t ^ (t >>> 7), 61 | t); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
const cases = [];
for (const x of sp) { if (x !== x || Math.abs(x) <= 1e5) cases.push(["fib", [x]]); if (!(x > 1e12)) cases.push(["isPrime", [x]]); cases.push(["collatzSteps", [x]]);
  for (const y of sp) { cases.push(["gcd", [x, y]]); cases.push(["ipow", [x, Math.abs(y) < 64 ? y : 3]]); for (const z of [0, 1, -1, NaN]) cases.push(["clamp", [x, y, z]]); } }
for (let i = 0; i < 300; i++) { const a = Math.floor(rnd() * 1e6), b = Math.floor(rnd() * 1e6), g = (rnd() - 0.5) * 100;
  cases.push(["fib", [Math.floor(rnd() * 1500)]], ["isPrime", [a]], ["collatzSteps", [a]], ["gcd", [a, b]], ["ipow", [g, Math.floor(rnd() * 40)]], ["clamp", [g, rnd() * 10 - 5, rnd() * 10]]); }
const m = process.argv[2] ? await import(pathToFileURL(process.argv[2]).href) : null;
for (const [f, a] of cases) { const r = m ? m[f](...a) : null; console.log(f, a.map(bits).join(" ") + (m ? " " + (typeof r === "boolean" ? (r ? "1" : "0") : bits(r)) : "")); }
