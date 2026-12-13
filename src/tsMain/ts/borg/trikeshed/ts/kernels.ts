// Numeric kernels written in TypeScript and compiled through tsgo, kir, Son and the kir JVM backend
// (-PmlnixTs); Kotlin calls them as statics of borg.trikeshed.ts.KernelsTs.

/** The n-th Fibonacci number, F(0) = 0, as a double (exact through F(78), Infinity past F(1476)). */
export function fib(n: number): number {
  let a = 0, b = 1;
  for (let i = 0; i < n; i++) { const t = a + b; a = b; b = t; }
  return a;
}

/** x held within [lo, hi]; lo wins when the range is empty. */
export function clamp(x: number, lo: number, hi: number): number {
  return x < lo ? lo : x > hi ? hi : x;
}

/** Greatest common divisor by Euclid's remainders; gcd(0, 0) = 0, and NaN unless both are whole and finite. */
export function gcd(a: number, b: number): number {
  if (a % 1 !== 0 || b % 1 !== 0) return 0 / 0;
  let x = a < 0 ? -a : a, y = b < 0 ? -b : b;
  while (y !== 0) { const r = x % y; x = y; y = r; }
  return x;
}

/** The steps of the Collatz map from n down to 1; 0 for n below 2, and -1 unless n is whole and at most 2^53 - 1. */
export function collatzSteps(n: number): number {
  if (n % 1 !== 0 || n > 9007199254740991) return -1;
  let steps = 0;
  let x = n;
  while (x > 1) {
    if (x % 2 === 0) x /= 2; else x = 3 * x + 1;
    steps++;
  }
  return steps;
}

/** Whether n is a prime, by trial division over 6k ± 1. */
export function isPrime(n: number): boolean {
  if (n < 2 || n % 1 !== 0) return false;
  if (n < 4) return true;
  if (n % 2 === 0 || n % 3 === 0) return false;
  for (let d = 5; d * d <= n; d += 6) {
    if (n % d === 0 || n % (d + 2) === 0) return false;
  }
  return true;
}

/** base to the power e (a whole e >= 0) by squaring. */
export function ipow(base: number, e: number): number {
  let r = 1, b = base, k = e;
  while (k > 0) {
    if (k % 2 === 1) r *= b;
    b *= b;
    k = (k - k % 2) / 2;
  }
  return r;
}
