# The standards boundary: what "OASIS-bounded" means, exactly

25 December 2026 · @JimN's brief
Read-only look at TrikeShed `6008d56ca9f8` and mlir-nix `f58ba1c50800`.

## The boundary

The harness's **target interface** — the rings, the gates, the storage objects, the topology and
the build attestation — is specified by OASIS Open documents. The target has no dependency on
POSIX (`open`, `fork`, `execve`, `socket`, `ioctl`, `mmap`) or on Linux UAPI headers
(`<linux/virtio_ring.h>`, `<linux/io_uring.h>`, `<linux/bpf.h>`).

The **build and host tools** are not the target: LLVM/MLIR compiles the IR, QEMU runs the image,
Nix builds the derivations, and a hosted `mlir-runner` run links libc. The existing booted arm is
freestanding (`clang -ffreestanding -fno-builtin -nostdlib -nostdinc` in
`mlir-nix/utils/mach/Makefile:39`); the hosted arm is libc's, as `test/mlir/mach.mlir:49-52`
runs it. Nothing in this boundary forbids the tools from using a host OS.

## Status of each standard (checked 25 December 2026)

| Plane | Standard, exactly as published | Status | Clauses the harness uses | What it does not take |
|---|---|---|---|---|
| Ring 0: transport and DMA | *Virtual I/O Device (VIRTIO) Version 1.2*, edited by Michael S. Tsirkin and Cornelia Huck | OASIS Committee Specification 01, 01 July 2022 (`[VIRTIO-v1.2]`) | 2.6 Virtqueues; 2.7 Split Virtqueues (the existing driver); 2.8 Packed Virtqueues (2.8.1 wrap counters, 2.8.10 event suppression, 2.8.10.1 size and alignment, 2.8.13 descriptor format, 2.8.14 event suppression format, 2.8.15-2.8.16 driver/device rules, 2.8.21 supplying buffers, 2.8.22 receiving used buffers); 2.9 Driver Notifications; 2.10 Shared Memory Regions; 3.1 Device Initialization; 4.2.2 MMIO Device Register Layout; 4.2.3 MMIO-specific Initialization; 5.1 Network Device | Linux's `virtio_ring.h` / `virtio_net.h` / `vringh` structs and helpers; QEMU's device model is the test environment only. The harness is a driver: it claims no device conformance. |
| Ring 1: policy | *eXtensible Access Control Markup Language (XACML) Version 3.0*, edited by Erik Rissanen | OASIS Standard, 22 January 2013 (`[XACML-V3.0]`) | 3.1 Data-flow model (PAP, PEP, PDP, context handler, PIP); 3.3 policy language model (Rule, Policy, PolicySet); 5.1 PolicySet, 5.14 Policy, 5.21 Rule, 5.29 AttributeDesignator, 5.31 AttributeValue, 5.33 Obligations, 5.35 Advice, 5.53 Decision; 7.2 Policy enforcement point; 7.17 Authorization decision; 7.18 Obligations and advice; 7.19 Exception handling; Appendix A data-types and functions | XPath (6), `AttributeSelector` (5.30), `PolicySetIdReference` (5.10) and `PolicyIdReference` (5.11) at run time, obligations as run-time effects, advice as run-time output. The bounded subset is a closed list in 04-ring1-xacml-gate.md. |
| Ring 1: flow control | *OASIS Advanced Message Queuing Protocol (AMQP) Version 1.0*, Part 2: Transport, §2.6.7 Flow Control | OASIS Standard, approved 30 October 2012 (Part 0 Overview dated 29 October 2012) | The four flow-control variables `delivery-count`, `link-credit`, `available`, `drain`; the delivery-limit identity `link-credit_snd := delivery-count_rcv + link-credit_rcv - delivery-count_snd`; the rule that a sender MUST NOT send when `link-credit <= 0`; the 32-bit RFC 1982 serial arithmetic of `delivery-count` | AMQP framing, type encodings, SASL/TLS, messaging sections, link attach/detach wire protocol. Only the credit arithmetic is taken; `deontic.gate` is where it is checked. |
| Ring 2: key lifecycle | *Key Management Interoperability Protocol Specification Version 2.1*, edited by Tony Cox and Charles White (and *KMIP Profiles Version 2.1*) | OASIS Standard, 14 December 2020 | Managed object identity, attributes, and lifecycle state (`Pre-Active`, `Active`, `Deactivated`, `Compromised`, `Destroyed`); operations named by their KMIP names when a key is created, obtained, activated, revoked and destroyed | TTLV encoding, TLS, the client/server protocol, the KMIP Profiles conformance clauses. The key material is never in the CAS; only a content-addressed reference and the lifecycle state are. |
| Ring 2: content objects | *Content Management Interoperability Services (CMIS) Version 1.1*, edited by Florian Müller, Ryan McVeigh and Jens Hübel | OASIS Standard, 23 May 2013 | The repository/object model: object id, object type, properties, content stream, version series, folder containment, document and folder objects | AtomPub, Web Services and browser JSON bindings; the query grammar; ACLs; the change log. A content-addressed object is a CAS leaf; its CMIS properties are a typed record over it. |
| Ring 3: topology | *TOSCA Simple Profile in YAML Version 1.3*, edited by Matt Rutkowski, Chris Lauwers, Claude Noshpitz and Calin Curescu | OASIS Standard, 26 February 2020 | `topology_template`, `node_templates`, node types, capabilities, requirements, relationship templates, and the `Standard` lifecycle interface (`create`, `configure`, `start`) as the shape of a subnet tree | TOSCA orchestration, implementation artifacts, custom functions at run time. A topology is checked at build time and becomes nested `deontic.with_layer` regions; it is not interpreted at run time. |
| Build and proof spine | *Digital Signature Service Core Protocols, Elements, and Bindings Version 2.0* (DSS-X TC) | OASIS Committee Specification 02, 11 December 2019 (DSS 1.0 was OASIS Standard, 11 April 2007) | The two protocols (signing: documents or document hashes in, signature out; verifying: documents and signature in, validity out) and the signature property elements; the harness records a witness bundle's hashes and signatures in that shape | The DSS XML/JSON wire bindings and transport. |

### Where the word "ratified" is exact

XACML 3.0, AMQP 1.0, KMIP 2.1, CMIS 1.1 and TOSCA 1.3 are OASIS Standards: ratified by the OASIS
membership. VIRTIO 1.2 is **Committee Specification 01** (01 July 2022), the VIRTIO TC's approved
specification; its later line is VIRTIO 1.3 (CSD01, 06 October 2023) and 1.4 (CS01, per the TC's
page as of this reading), none of which the existing driver cites. DSS 2.0 is **Committee
Specification 02** (11 December 2019); it supersedes the OASIS Standard DSS 1.0. Where this is
called "ratified" in the brief, read "published by the OASIS TC"; the exact status is the table's.

The existing VIRTIO driver already cites the same VIRTIO 1.2 clauses by name:
`mlir-nix/utils/mach/virtio-net.mlir:15` cites "virtio 1.2: 3.1.1, 4.2.4, 5.1.5", and line 39
cites 2.7.13.3.1 for the release/acquire of the ring index.

## Non-OASIS prior art (clean-room, cited and not named in code)

| Concept in the brief | Prior art, as the literature calls it | What the harness keeps | What the harness names it |
|---|---|---|---|
| Capability spaces, external memory objects | L4 and seL4 capability spaces (Liedtke; Klein et al., seL4, SOSP 2009); Mach's port rights and external memory objects (Accetta et al., 1986) | Authority travels as an unforgeable value; no ambient authority; a right is a typed capability | `!deontic.cap<T>`; a Mach-style port is already `!mach.receive` / `!mach.send` in `include/NixDialect/Mach.td` |
| Algebraic effects and handlers | Plotkin & Pretnar, *Handlers of Algebraic Effects*, ESOP 2009 | A handler is lexical: the effect is handled by the nearest enclosing handler, and no exception or trap is needed | `deontic.with_layer` (region) and `deontic.outcomeFold` |
| BPF bounded DAGs | McCanne & Jacobson, *The BSD Packet Filter*, USENIX Winter 1993 | A bounded, non-looping predicate over a frame becomes inline code | The bounded XACML rule DAG inside `deontic.gate`; no loops are admitted |
| Pony reference capabilities | Pony's `iso`, `trn`, `val`, `ref`, `box`, `tag` (Clebsch et al.) | A unique owner can hand out read-only `val` views; no data race without a GC | `!mvs.borrow<T>` and the `iso -> val` state of a leased ring window; `EscalateToPony` is the outcome name the brief gives for a hand-off to the refcap matrix, not an import of Pony |
| Perceus reference counting | Reinking, Xie, de Moura, Leijen, *Perceus: Garbage Free Reference Counting with Reuse*, PLDI 2021 | Reuse of dead values rather than a stop-the-world collector | `!mvs.borrow<T>`'s freshness/reuse obligations; TrikeShed's arena and lane lifetimes |
| Mutable value semantics | MVS, as implemented by the Val language (Racordon et al.) | Values are not shared mutably; a borrow is scoped and non-escaping | `!mvs.borrow<T>`, the `mvs` dialect |
| Sea of nodes | Click, *A Simple Graph-Based Intermediate Representation* (1995); mlir-nix `docs/SEA-OF-NODES.md`, `include/NixDialect/Son.td` | Devirtualization and inlining over a use-def graph with no fixed order | `son` is the existing dialect; `deontic.with_layer` is a region the sea of nodes can inline |
| Link-state shortest path | OSPF link-state SPF (RFC 2328) | Routing chooses a path over a graph known before dispatch | Ring 1's routing table in the gate's policy, evaluated at build time; no runtime shortest-path loop is specified in the bounded subset |
| Content-addressed derivation and Merkle CAS | Eelco Dolstra, *The Purely Functional Software Deployment Model* (PhD thesis, 2006); Nix content-addressed derivations; TrikeShed `cas/TreeCas.kt` | Identity is the hash of content; a tree of hashes is a Merkle fingerprint | "Rainbow-Box" and "Rainbow-Tree" in 07-proof-spine.md, with the explicit note that these are the brief's names and exist in neither repo |

## Clean-room naming rule

1. No external project's type or function name appears in code: no `seL4_*`, no `mach_port_*`
   (Mach's dialect uses its own `mach.*` IR names as the existing dialect does), no `iso` / `trn` /
   `val` / `ref` / `box` / `tag` as identifiers, no `xacml_*` C symbols, no Linux `VIRTQ_*`
   identifiers in code. These names may appear in comments and in these documents as citations.
2. The code's nouns are the zero-cost taxonomy: `deontic.cap`, `deontic.outcome`,
   `deontic.gate`, `deontic.with_layer`, `deontic.failure`, `mvs.borrow`, `uring.lease`,
   `uring.acquire`, `uring.window`, `uring.release`, and the existing `trikeshed.*`, `mach.*`,
   `shell.*`, `son.*` names.
3. "Deontic" here is the XACML policy point, not the legal-modal reading of the word. TrikeShed's
   existing deontic code is legal-text extraction and is a different domain:
   `src/commonMain/kotlin/borg/trikeshed/narsese/NormClauses.kt` (`NormClause`, line 21),
   `utils/enproof/enproof/deontic.py` (`DOCTRINE`, line 34), and
   `docs/cgifclif/tiers/deontic-root.clif` (the ISO/IEC 15414 tokens `burden`, `permit`,
   `embargo`, and Hohfeld's correlatives). Nothing in this specification calls it.

## What the harness does not claim

- No OASIS conformance certification. The standards are the source of the terms and laws the IR
  and its verifiers implement; no conformance test suite of any OASIS TC has been run.
- No device conformance. The harness is a VIRTIO driver (and only the fields of the driver-side
  protocol listed in 03-ring0-virtio.md).
- No POSIX or Linux UAPI compatibility at the target interface. A hosted run of the same module
  under `mlir-runner` uses libc as its host, as `test/mlir/mach.mlir` does today; that is the test
  harness's host, not the target's interface.
- No proof of the hardware's weak-memory behaviour. The acquisition and release of the ring cursor
  are specified; the hardware's implementation of them is the platform's, as the brief's
  "one-time proofs of hardware weak-memory atomics" says. The compiler-side witness is the
  ordering in the IR (see 03-ring0-virtio.md §4 and 07-proof-spine.md).
