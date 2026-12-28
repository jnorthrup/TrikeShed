// The harness's question after each native call (StdDiff.java): the class name of the exception that is pending, a String, which
// it takes; null when there is none.  build.gradle.kts's kirStdLib puts this in the module that kir-to-std wrote.
  func.func @kir_thrown() -> !llvm.ptr {
    %pending = llvm.mlir.addressof @__kir_exception : !llvm.ptr
    %e = llvm.load %pending : !llvm.ptr -> !llvm.ptr
    %none = llvm.mlir.zero : !llvm.ptr
    %is = llvm.icmp "eq" %e, %none : !llvm.ptr
    cf.cond_br %is, ^done(%none : !llvm.ptr), ^take
  ^take:
    llvm.store %none, %pending : !llvm.ptr, !llvm.ptr
    %np = llvm.getelementptr %e[8] : (!llvm.ptr) -> !llvm.ptr, i8
    %name = llvm.load %np : !llvm.ptr -> !llvm.ptr
    cf.br ^done(%name : !llvm.ptr)
  ^done(%r: !llvm.ptr):
    return %r : !llvm.ptr
  }
