import java.io.*;

/** The kir-built KernelsTs, compiled ahead of time by GraalVM native-image, on cases from stdin (name, argument bits):
 *  each case with its result's bits, as llvm-cases.mjs prints Node's. */
public class GraalRun {
  static double d(String h) { return Double.longBitsToDouble(Long.parseUnsignedLong(h, 16)); }
  static String b(double x) { return String.format("%016x", Double.doubleToRawLongBits(x)); }
  public static void main(String[] a) throws IOException {
    BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
    PrintWriter out = new PrintWriter(new BufferedWriter(new OutputStreamWriter(System.out)));
    for (String l; (l = in.readLine()) != null; ) {
      String[] t = l.trim().split(" "); String r;
      switch (t[0]) {
        case "fib" -> r = b(borg.trikeshed.ts.KernelsTs.fib(d(t[1])));
        case "collatzSteps" -> r = b(borg.trikeshed.ts.KernelsTs.collatzSteps(d(t[1])));
        case "gcd" -> r = b(borg.trikeshed.ts.KernelsTs.gcd(d(t[1]), d(t[2])));
        case "ipow" -> r = b(borg.trikeshed.ts.KernelsTs.ipow(d(t[1]), d(t[2])));
        case "clamp" -> r = b(borg.trikeshed.ts.KernelsTs.clamp(d(t[1]), d(t[2]), d(t[3])));
        case "isPrime" -> r = borg.trikeshed.ts.KernelsTs.isPrime(d(t[1])) ? "1" : "0";
        default -> throw new IllegalArgumentException(t[0]);
      }
      out.println(l.trim() + " " + r);
    }
    out.flush();
  }
}
