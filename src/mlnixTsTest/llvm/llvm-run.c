// the clang-built kernels on cases from stdin (name, argument bits): each case with its result's bits, as llvm-cases.mjs prints Node's
#include <stdio.h>
#include <string.h>
#include <stdint.h>
#include <stdbool.h>
double fib(double); double clamp(double, double, double); double gcd(double, double); double collatzSteps(double); bool isPrime(double); double ipow(double, double);
static double d(const char *h) { uint64_t u; sscanf(h, "%llx", (unsigned long long *)&u); double x; memcpy(&x, &u, 8); return x; }
static void p(double x) { uint64_t u; memcpy(&u, &x, 8); printf(" %016llx\n", (unsigned long long)u); }
int main(void) {
  char f[32], l[256];
  while (fgets(l, sizeof l, stdin)) {
    char a[3][32] = {{0}}; int n = sscanf(l, "%31s %31s %31s %31s", f, a[0], a[1], a[2]) - 1;
    printf("%s", f); for (int i = 0; i < n; i++) printf(" %s", a[i]);
    if (!strcmp(f, "fib")) p(fib(d(a[0]))); else if (!strcmp(f, "collatzSteps")) p(collatzSteps(d(a[0])));
    else if (!strcmp(f, "gcd")) p(gcd(d(a[0]), d(a[1]))); else if (!strcmp(f, "ipow")) p(ipow(d(a[0]), d(a[1])));
    else if (!strcmp(f, "clamp")) p(clamp(d(a[0]), d(a[1]), d(a[2]))); else if (!strcmp(f, "isPrime")) printf(" %d\n", isPrime(d(a[0])) ? 1 : 0);
  }
}
