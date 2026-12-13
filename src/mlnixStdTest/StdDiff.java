import java.lang.foreign.*; import java.lang.invoke.*; import java.lang.reflect.*; import java.nio.file.*; import java.util.*; import java.util.regex.*;

/** kir-to-std's functions, built native, against K2's JVM methods of the same names: each called on the same inputs
 *  (edge values and a seeded spread per parameter type), the results compared. args: <std.mlir> <dylib> */
public class StdDiff {
  static final Map<String, Class<?>> J = Map.of("i64", long.class, "i32", int.class, "f64", double.class, "f32", float.class, "i1", boolean.class);
  public static void main(String[] a) throws Throwable {
    String src = Files.readString(Path.of(a[0]));
    SymbolLookup lib = SymbolLookup.libraryLookup(Path.of(a[1]), Arena.global()); Linker ln = Linker.nativeLinker();
    Matcher m = Pattern.compile("func\\.func @(\\w+)\\((.*?)\\) -> \\(?(\\w+)[^\\n]*kir\\.facade = \"([^\"]+)\", kir\\.name = \"([^\"]+)\"").matcher(src);
    Random r = new Random(11); long same = 0, wrong = 0, hung = 0; int fns = 0;
    while (m.find()) {
      String sym = m.group(1), facade = m.group(4).replace('/', '.'), kname = m.group(5);
      String[] kts = kname.substring(kname.indexOf('(') + 1, kname.length() - 1).split(",");
      Class<?>[] pt = new Class<?>[kts.length]; MemoryLayout[] pl = new MemoryLayout[kts.length];
      for (int i = 0; i < kts.length; i++) { pt[i] = jt(kts[i]); pl[i] = lay(kts[i]); }

      Method k2 = Class.forName(facade).getDeclaredMethod(kname.substring(kname.lastIndexOf('.', kname.indexOf('(')) + 1, kname.indexOf('(')), pt); k2.setAccessible(true);
      MethodHandle nat = ln.downcallHandle(lib.find(sym).orElseThrow(), FunctionDescriptor.of(lay(k2.getReturnType()), pl));
      fns++; long fs = 0, fw = 0, fh = 0;
      for (int c = 0; c < 4000; c++) {
        Object[] args = new Object[pt.length]; for (int i = 0; i < pt.length; i++) args[i] = fh >= 16 ? small(pt[i], r) : val(pt[i], r, c);
        Object want, got;
        // K2's on a daemon thread, bounded: a case it throws on or does not return from (a loop on overflow) is not compared
        var f = new java.util.concurrent.CompletableFuture<Object>(); final Object[] av = args;
        Thread t = new Thread(() -> { try { f.complete(k2.invoke(null, av)); } catch (Throwable e) { f.completeExceptionally(e); } }); t.setDaemon(true); t.start();
        long t0 = System.nanoTime();
        try { want = f.get(2, java.util.concurrent.TimeUnit.SECONDS); if (System.nanoTime() - t0 > 50_000_000L) fh = Math.max(fh, 16); } catch (Exception e) { if (e instanceof java.util.concurrent.TimeoutException) { hung++; fh++; } continue; }
        got = nat.invokeWithArguments(args);
        if (Objects.equals(want, got)) fs++; else { fw++; if (fw <= 2) System.out.println("DIFF " + sym + Arrays.toString(args) + ": K2 " + want + ", native " + got); }
      }
      System.out.println(sym + ": " + fs + " same, " + fw + " wrong"); same += fs; wrong += fw;
    }
    System.out.println("kir-to-std native vs K2: " + fns + " functions, " + same + " calls same, " + wrong + " wrong, " + hung + " inputs on which K2's does not return (not run native)");
    if (wrong > 0 || fns == 0) System.exit(1);
  }
  static Class<?> jt(String k) { return switch (k) { case "kotlin.Long" -> long.class; case "kotlin.Int" -> int.class; case "kotlin.Short" -> short.class;
    case "kotlin.Byte" -> byte.class; case "kotlin.Char" -> char.class; case "kotlin.Double" -> double.class; case "kotlin.Float" -> float.class;
    case "kotlin.Boolean" -> boolean.class; default -> throw new IllegalArgumentException(k); }; }
  static MemoryLayout lay(String k) { return lay(jt(k)); }
  static MemoryLayout lay(Class<?> c) { return c == long.class ? ValueLayout.JAVA_LONG : c == int.class ? ValueLayout.JAVA_INT : c == short.class ? ValueLayout.JAVA_SHORT
    : c == byte.class ? ValueLayout.JAVA_BYTE : c == char.class ? ValueLayout.JAVA_CHAR : c == double.class ? ValueLayout.JAVA_DOUBLE : c == float.class ? ValueLayout.JAVA_FLOAT : ValueLayout.JAVA_BOOLEAN; }
  static final long[] EDGE = {0, 1, -1, 2, 31, 32, 33, 63, 64, 65, 127, 128, 255, 256, 65535, 65536, Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, 1L << 40};
  /** past 16 inputs K2's does not return on, or one it takes over 50 ms on (a loop counting an argument down), the function's
   *  remaining cases come from [0, 2^20) */
  static Object small(Class<?> c, Random r) { int x = r.nextInt(1 << 20);
    return c == long.class ? (Object) (long) x : c == int.class ? (Object) x : c == short.class ? (Object) (short) x : c == byte.class ? (Object) (byte) x : c == char.class ? (Object) (char) x : c == boolean.class ? (Object) ((x & 1) == 1) : c == double.class ? (Object) (double) x : (Object) (float) x; }
  static Object val(Class<?> c, Random r, int i) {
    long x = i < EDGE.length * 3 ? EDGE[(i + (int) (c.hashCode() & 7)) % EDGE.length] : (i % 3 == 0 ? r.nextInt(70) - 3 : r.nextLong());
    if (c == long.class) return x; if (c == int.class) return (int) x; if (c == short.class) return (short) x; if (c == byte.class) return (byte) x;
    if (c == char.class) return (char) x; if (c == boolean.class) return (x & 1) == 1; if (c == double.class) return r.nextGaussian() * 1e3; return (float) (r.nextGaussian() * 1e3);
  }
}
