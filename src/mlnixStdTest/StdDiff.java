import java.lang.foreign.*; import java.lang.invoke.*; import java.lang.reflect.*; import java.nio.charset.StandardCharsets; import java.nio.file.*; import java.util.*; import java.util.concurrent.*; import java.util.regex.*;

/** kir-to-std's top-level functions, built native, against K2's JVM methods of the same names: each called on the same inputs
 *  (edge values and a seeded spread per parameter type), the results compared, and what the arrays it was given hold after it,
 *  or the class of what it threw. A type is compared when it is a primitive, a String or an array of primitives, whose native
 *  form is lowered/kir/CcekRuntime.mlir's. args: <std.mlir> <dylib>
 *  (kirStdDiff in build.gradle.kts), and a function to begin after, when a native trap has ended a run at it. */
public class StdDiff {
  static final Map<String, Class<?>> J = new HashMap<>(Map.of("kotlin.Long", long.class, "kotlin.Int", int.class, "kotlin.Short", short.class, "kotlin.Byte", byte.class,
      "kotlin.Char", char.class, "kotlin.Double", double.class, "kotlin.Float", float.class, "kotlin.Boolean", boolean.class, "kotlin.String", String.class, "kotlin.String?", String.class));
  static final Map<Class<?>, Integer> ID = new HashMap<>(Map.of(String.class, 0x40000020));
  static { Object[] a = {"Boolean", boolean[].class, 0x40000310, "Byte", byte[].class, 0x40000320, "Char", char[].class, 0x40000331, "Short", short[].class, 0x40000341, "Int", int[].class, 0x40000352,
      "Long", long[].class, 0x40000363, "Float", float[].class, 0x40000372, "Double", double[].class, 0x40000383};
    for (int i = 0; i < a.length; i += 3) { J.put("kotlin." + a[i] + "Array", (Class<?>) a[i + 1]); ID.put((Class<?>) a[i + 1], (Integer) a[i + 2]); } }

  public static void main(String[] a) throws Throwable {
    String src = Files.readString(Path.of(a[0])); String after = a.length > 2 ? a[2] : null;
    SymbolLookup lib = SymbolLookup.libraryLookup(Path.of(a[1]), Arena.global()); Linker ln = Linker.nativeLinker();
    MethodHandle thrown = ln.downcallHandle(lib.find("kir_thrown").orElseThrow(), FunctionDescriptor.of(ValueLayout.ADDRESS));
    Matcher m = Pattern.compile("func\\.func @(\\w+)\\([^\\n]*?(?:\\) -> (\\S+)|\\)) (?:\\{[^}]*\\}\\) )?attributes \\{kir\\.facade = \"([^\"]+)\", kir\\.name = \"([^\"]+)\"").matcher(src);
    long same = 0, wrong = 0, threw = 0, hung = 0; int fns = 0, bad = 0, not = 0;
    while (m.find()) {
      String sym = m.group(1), kname = m.group(4);
      if (after != null) { if (sym.equals(after)) after = null; continue; }
      String[] kts = kname.endsWith("()") ? new String[0] : kname.substring(kname.indexOf('(') + 1, kname.length() - 1).split(",(?![^<]*>)");
      if (kts.length == 0 || !Arrays.stream(kts).allMatch(J::containsKey)) { not++; continue; }
      Class<?>[] pt = Arrays.stream(kts).map(J::get).toArray(Class[]::new);
      Method k2;
      try { k2 = Class.forName(m.group(3).replace('/', '.'), false, StdDiff.class.getClassLoader()).getDeclaredMethod(jvmName(kname), pt); } catch (ReflectiveOperationException | LinkageError e) { not++; continue; }
      Class<?> rt = k2.getReturnType();
      if (rt != void.class && !J.containsValue(rt)) { not++; continue; }
      k2.setAccessible(true); boolean held = rt.isPrimitive() && rt != void.class && "!llvm.ptr".equals(m.group(2));
      MemoryLayout[] pl = Arrays.stream(pt).map(StdDiff::lay).toArray(MemoryLayout[]::new);
      MethodHandle nat = ln.downcallHandle(lib.find(sym).orElseThrow(), rt == void.class ? FunctionDescriptor.ofVoid(pl) : FunctionDescriptor.of(held ? ValueLayout.ADDRESS : lay(rt), pl));
      System.out.println("BEGIN " + sym + " " + kname); System.out.flush();
      Random r = new Random(11); long fs = 0, fw = 0, ft = 0, fh = 0; boolean refs = rt.isArray() || !Arrays.stream(pt).allMatch(Class::isPrimitive);
      for (int c = 0; c < (refs ? 1000 : 4000); c++) {
        Object[] args = new Object[pt.length]; for (int i = 0; i < pt.length; i++) args[i] = pt[i].isPrimitive() ? (fh >= 16 || (refs && c % 2 == 0) ? small(pt[i], r, refs ? 24 : 1 << 20) : val(pt[i], r, c, refs)) : ref(pt[i], kts[i].endsWith("?"), r);
        Object[] given = Arrays.stream(args).map(StdDiff::copy).toArray();
        // K2's on a daemon thread, bounded: a case it does not return from (a loop on overflow), or that a stack or a heap ends, is not compared
        var f = new CompletableFuture<Object>(); Thread t = new Thread(null, () -> { try { f.complete(k2.invoke(null, args)); } catch (InvocationTargetException e) { f.completeExceptionally(e.getCause()); } catch (Throwable e) { f.completeExceptionally(e); } }, "k2", 1 << 26);
        t.setDaemon(true); t.start(); long t0 = System.nanoTime(); Object want = null; String wantThrown = null;
        try { want = f.get(2, TimeUnit.SECONDS); if (System.nanoTime() - t0 > 50_000_000L) fh = Math.max(fh, 16); }
        catch (TimeoutException e) { hung++; fh++; continue; } catch (ExecutionException e) { if (e.getCause() instanceof VirtualMachineError) continue; wantThrown = e.getCause().getClass().getName(); }
        try (Arena arena = Arena.ofConfined()) {
          Object[] in = Arrays.stream(given).map(x -> toNative(x, arena)).toArray();
          Object got = nat.invokeWithArguments(in); String gotThrown = (String) fromNative((MemorySegment) thrown.invoke(), String.class);
          if (rt == String.class || rt.isArray()) got = gotThrown == null ? fromNative((MemorySegment) got, rt) : null;
          if (held && gotThrown == null) got = lay(rt).varHandle().get(((MemorySegment) got).reinterpret(24), 16L); // a value class: K2 gives its value, native the object that holds it
          boolean ok = Objects.equals(wantThrown, gotThrown) && (wantThrown != null || eq(want, got));
          for (int i = 0; ok && wantThrown == null && i < in.length; i++) if (pt[i].isArray()) ok = eq(args[i], fromNative((MemorySegment) in[i], pt[i]));
          if (ok) { fs++; if (wantThrown != null) ft++; }
          else if (fw++ < 2) System.out.println("DIFF " + sym + show(given) + ": K2 " + (wantThrown != null ? wantThrown : show(want) + (rt == void.class ? show(args) : "")) + ", native " + (gotThrown != null ? gotThrown : show(got)));
        }
      }
      System.out.println("END " + sym + ": " + fs + " same (" + ft + " thrown), " + fw + " wrong"); fns++; if (fw > 0) bad++; same += fs; wrong += fw; threw += ft;
    }
    System.out.println("TOTAL " + fns + " functions, " + same + " calls same (" + threw + " of them the same exception), " + wrong + " wrong in " + bad + " functions, " + hung + " inputs K2's does not return on; " + not + " functions of types not compared");
    System.out.flush(); Runtime.getRuntime().halt(wrong > 0 || fns == 0 ? 1 : 0); // a K2 call that did not return is still running
  }
  /** the method K2 makes of a function's or a property accessor's name */
  static String jvmName(String k) { String n = k.substring(0, k.indexOf('(')); n = n.substring(n.lastIndexOf('.') + 1); if (!n.startsWith("<")) return n;
    String p = n.substring(5, n.length() - 1); return p.matches("is[^a-z].*") ? p : n.substring(1, 4) + Character.toUpperCase(p.charAt(0)) + p.substring(1); }
  static MemoryLayout lay(Class<?> c) { return !c.isPrimitive() ? ValueLayout.ADDRESS : c == long.class ? ValueLayout.JAVA_LONG : c == int.class ? ValueLayout.JAVA_INT : c == short.class ? ValueLayout.JAVA_SHORT
    : c == byte.class ? ValueLayout.JAVA_BYTE : c == char.class ? ValueLayout.JAVA_CHAR : c == double.class ? ValueLayout.JAVA_DOUBLE : c == float.class ? ValueLayout.JAVA_FLOAT : ValueLayout.JAVA_BOOLEAN; }
  static Object toNative(Object x, Arena arena) {
    if (x == null) return MemorySegment.NULL; if (!ID.containsKey(x.getClass())) return x;
    byte[] s = x instanceof String t ? t.getBytes(StandardCharsets.UTF_8) : null; int n = s != null ? s.length : Array.getLength(x);
    MemorySegment p = arena.allocate(8 + (s != null ? n + 1 : n * lay(x.getClass().getComponentType()).byteSize()), 8); p.set(ValueLayout.JAVA_INT, 0, ID.get(x.getClass())); p.set(ValueLayout.JAVA_INT, 4, n);
    if (s != null) MemorySegment.copy(s, 0, p, ValueLayout.JAVA_BYTE, 8, n);
    else if (x instanceof boolean[] z) for (int i = 0; i < n; i++) p.set(ValueLayout.JAVA_BOOLEAN, 8 + i, z[i]);
    else MemorySegment.copy(x, 0, p, (ValueLayout) lay(x.getClass().getComponentType()), 8, n);
    return p; }
  static Object fromNative(MemorySegment p, Class<?> c) {
    if (p.equals(MemorySegment.NULL)) return null; p = p.reinterpret(8); int n = p.get(ValueLayout.JAVA_INT, 4);
    if (p.get(ValueLayout.JAVA_INT, 0) != ID.get(c)) return "an object of class id " + Integer.toHexString(p.get(ValueLayout.JAVA_INT, 0));
    if (c == String.class) return new String(p.reinterpret(8L + n).asSlice(8).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
    ValueLayout l = (ValueLayout) lay(c.getComponentType()); p = p.reinterpret(8 + n * l.byteSize()); Object x = Array.newInstance(c.getComponentType(), n);
    if (x instanceof boolean[] z) for (int i = 0; i < n; i++) z[i] = p.get(ValueLayout.JAVA_BOOLEAN, 8 + i); else MemorySegment.copy(p, l, 8, x, 0, n);
    return x; }
  static boolean eq(Object x, Object y) { return Objects.deepEquals(x, y); }
  static Object copy(Object x) { if (x == null || !x.getClass().isArray()) return x; int n = Array.getLength(x); Object y = Array.newInstance(x.getClass().getComponentType(), n); System.arraycopy(x, 0, y, 0, n); return y; }
  static String show(Object x) { String s = Arrays.deepToString(x instanceof Object[] o ? o : new Object[]{x}); s = s.replaceAll("[^ -~]", "."); return s.length() > 160 ? s.substring(0, 160) + "..." : s; }
  static final long[] EDGE = {0, 1, -1, 2, 31, 32, 33, 63, 64, 65, 127, 128, 255, 256, 65535, 65536, Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, 1L << 40};
  /** past 16 inputs K2's does not return on, or one it takes over 50 ms on (a loop counting an argument down), the function's
   *  remaining cases are small, and half of them are beside a String or an array, whose indices they may be */
  static Object small(Class<?> c, Random r, int under) { int x = r.nextInt(under); return box(c, x, x); }
  static Object val(Class<?> c, Random r, int i, boolean sized) {
    long x = i < EDGE.length * 3 ? EDGE[(i + (int) (c.getName().length() & 7)) % EDGE.length] : (i % 3 == 0 ? r.nextInt(70) - 3 : sized && c != long.class ? r.nextInt(200000) - 100000 : r.nextLong()); return box(c, x, r.nextGaussian() * 1e3); }
  static Object box(Class<?> c, long x, double d) { return c == long.class ? (Object) x : c == int.class ? (Object) (int) x : c == short.class ? (Object) (short) x : c == byte.class ? (Object) (byte) x
    : c == char.class ? (Object) (char) (x & 127) : c == boolean.class ? (Object) ((x & 1) == 1) : c == double.class ? (Object) d : (Object) (float) d; }
  static final String[] TEXT = {"", " ", "0", "-1", "42", "true", "abc", "  x ", "1.5e3", "a,b,,c", "k=v", "/a/b/../c", "{\"a\": [1, 2]}", "0x1F", "line\nline\r\n", "\t", "Kotlin", "2026-12-28T00:00:00Z", "-9223372036854775808", "99999999999999999999"};
  static final String CH = "abcxyzABCXYZ0123456789 \t\n.,:;-+*/=<>()[]{}\"'\\_%#@!?&|";
  static Object ref(Class<?> c, boolean nullable, Random r) {
    if (nullable && r.nextInt(8) == 0) return null; int n = r.nextInt(4) == 0 ? r.nextInt(3) : r.nextInt(40);
    if (c == String.class) { if (r.nextInt(4) == 0) return TEXT[r.nextInt(TEXT.length)]; var s = new StringBuilder(); for (int i = 0; i < n; i++) s.append(CH.charAt(r.nextInt(r.nextBoolean() ? 22 : CH.length()))); return s.toString(); }
    Class<?> e = c.getComponentType(); Object x = Array.newInstance(e, n); boolean lo = r.nextBoolean(); for (int i = 0; i < n; i++) Array.set(x, i, lo ? small(e, r, 9) : val(e, r, 1000 + r.nextInt(9), false)); return x; }
}
