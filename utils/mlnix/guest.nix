# The Linux guest the host shell boots as, each step a derivation whose builder is the one tool that does it, in the
# manner of mlir-nix's utils/mach/default.nix: no shell, no make, no script.  The guest's pieces are build/guest/aarch64
# (git-ignored), put there by hand and built by nothing here: vmlinuz, Ubuntu's arm64 6.8.0-117-generic kernel (where it
# was fetched from is not recorded), and rootfs/, whose init is a copy of Gradle's linuxArm64 hostDebugExecutable
# (dynamically linked, with Ubuntu's glibc 2.39 beside it): the guest follows the Kotlin only when that copy is made again.
# With the store named by environment (tools/mlnix.cpp), from any directory:
#   NIX_STORE_DIR=~/.mlnix/store mlnix build <checkout>/utils/mlnix/guest.nix -A boot --no-out-link
#   ... -A boot --argstr line 'echo hello from the guest'
#   ... -A check --argstr line 'echo hello from the guest' --argstr expected $'hello from the guest\n'
{ guest ? toString ../../build/guest/aarch64   # vmlinuz and rootfs/: a string, so only what is named is copied
, line ? "keymux"                              # init's arguments: the kernel hands it the words after "--"
, expected ? null                              # the text init's lines are held to (check)
, mlirNix ? toString ../../../mlir-nix         # a built mlir-nix checkout: its mlnix is the check's builder
, qemu ? "/opt/homebrew/bin"
}:
let
  system = builtins.currentSystem;
  out = builtins.placeholder "out";
  step = name: builder: args: derivation { inherit name system builder args; };

  # the store's fetch of a local file, a fixed output: a different file is refused while the store lacks this one
  kernel = import <nix/fetchurl.nix> {
    url = "file://${guest}/vmlinuz";
    sha256 = "42f75e1bc88abc1da6b526bc23d37df13d5a53b7f27c13cf6b4f6ba6a877e6c9";
  };

  rootfs = builtins.path { path = guest + "/rootfs"; name = "guest-rootfs"; };

  # Every entry of rootfs as one mtree line: uid 0, gid 0, its mode (0755 but where named here), time 0, and a file's
  # bytes from the store copy.  A link's target is named here: no builtin reads a link.
  modes = { "./tmp" = "1777"; "./etc/hosts" = "0644"; "./etc/nsswitch.conf" = "0644"; };
  links = { "./keymux" = "init"; };
  entry = p: type: "${p} uid=0 gid=0 mode=${modes.${p} or "0755"} time=0 " + {
    directory = "type=dir";
    regular = "type=file contents=${rootfs}/${p}";
    symlink = "type=link link=${links.${p}}";
  }.${type};
  walk = dir: builtins.concatLists (builtins.attrValues (builtins.mapAttrs (name: type:
    let p = "${dir}/${name}"; in [ (entry p type) ] ++ (if type == "directory" then walk p else [ ]))
    (builtins.readDir "${rootfs}/${dir}")));
  spec = builtins.toFile "guest-rootfs.mtree"
    (builtins.concatStringsSep "\n" ([ "#mtree" (entry "." "directory") ] ++ walk ".") + "\n");

  # bsdtar twice: the entries as ustar, then that archive as newc and its gzip, the gzip header without a time.  Newc
  # written from the mtree carries the inode and device numbers of the store copy's files, so its bytes would differ
  # from store to store; ustar records neither, and newc written from it numbers the entries in order
  entries = step "guest-rootfs.tar" "/usr/bin/tar" [ "--format" "ustar" "-cf" out "@${spec}" ];
  initramfs = step "initramfs.cpio.gz" "/usr/bin/tar"
    [ "--format" "newc" "--gzip" "--options" "gzip:!timestamp" "-cf" out "@${entries}" ];

  # the emulator as the builder: the serial line is the output; init powers the machine off, so QEMU exits
  boot = step "guest-boot.txt" "${qemu}/qemu-system-aarch64" [
    "-accel" "hvf" "-M" "virt" "-cpu" "host" "-smp" "2" "-m" "512"
    "-display" "none" "-monitor" "none" "-no-reboot" "-serial" "file:${out}"
    "-kernel" "${kernel}" "-initrd" "${initramfs}"
    "-append" "console=ttyAMA0 panic=-1 rdinit=/init quiet -- ${line}"
  ];

  # mlnix as the builder.  Held: what init said, the kernel's "[ seconds] message" lines taken out (their times differ
  # each boot, and what quiet still prints is the host's), and the kernel's power-down as the last line, since a panic
  # (panic=-1, -no-reboot) ends QEMU too.
  check = step "guest-checked.txt" "${mlirNix}/build/bin/mlnix" [ "eval" "--readonly-mode" "-E" ''
    let
      text = builtins.replaceStrings [ "\r" ] [ "" ] (builtins.readFile ${boot});
      said = builtins.concatStringsSep "" (builtins.filter builtins.isString
        (builtins.split "\\[ *[0-9]+\\.[0-9]+] [^\n]*\n" text));
      last = "] reboot: Power down\n";
      n = builtins.stringLength last;
    in
    assert builtins.substring (builtins.stringLength text - n) n text == last;
    assert said == builtins.readFile ${builtins.toFile "guest-expected.txt" (if expected != null then expected
      else throw "guest.nix check: pass --argstr expected, the text init prints for line")};
    builtins.fsWrite { path = "${out}"; text = said; }
  '' ];
in
{ inherit kernel initramfs boot check; }
