package borg.trikeshed.cli.htx

import borg.trikeshed.lib.*

/** Where a Kubo command runs: over `/api/v0`, only in the `ipfs` binary against its own repo, or a group of subcommands. */
enum class KuboRun { RPC, LOCAL, GROUP }

/** An option's Go type in go-ipfs-cmds: a bool takes no value; `strings`/`array` repeat. */
enum class KuboType { BOOL, STRING, INT, UINT, FLOAT, STRINGS }

data class KuboOption(val names: List<String>, val type: KuboType) {
    val name: String get() = names.first()
}

/** A positional argument: a string, or a file (path, directory with `-r`, or stdin). */
data class KuboArgument(val name: String, val file: Boolean, val required: Boolean, val variadic: Boolean, val stdin: Boolean, val recursive: Boolean)

data class KuboCommand(val path: List<String>, val run: KuboRun, val text: Boolean, val arguments: List<KuboArgument>, val options: List<KuboOption>) {
    val endpoint: String get() = "/api/v0/" + path.joinToString("/")
}

fun kuboOptions(spec: String): List<KuboOption> = spec.split(';').filter { it.isNotEmpty() }.map { entry ->
    val type = when (entry.substringAfter(':')) {
        "bool" -> KuboType.BOOL; "int" -> KuboType.INT; "uint" -> KuboType.UINT; "float" -> KuboType.FLOAT
        "strings", "array" -> KuboType.STRINGS
        else -> KuboType.STRING
    }
    KuboOption(entry.substringBefore(':').split(','), type)
}

fun kuboCommand(spec: String): KuboCommand {
    val (path, run, text, args, opts) = spec.split('|')
    return KuboCommand(
        path.split(' '),
        when (run) { "rpc" -> KuboRun.RPC; "local" -> KuboRun.LOCAL; else -> KuboRun.GROUP },
        text == "true",
        args.split(';').filter { it.isNotEmpty() }.map { a ->
            val (name, kind, flags) = a.split(':')
            KuboArgument(name, kind == "f", 'r' in flags, 'v' in flags, 'i' in flags, 'R' in flags)
        },
        kuboOptions(opts),
    )
}

/** The root `ipfs` options every command inherits. */
val kuboGlobalOptions: List<KuboOption> by lazy { kuboOptions(kuboGlobalSpec) }

val kuboCommands: Map<String, KuboCommand> by lazy { kuboCommandSpecs.view.map(::kuboCommand).associateBy { it.path.joinToString(" ") } }

/** go-ipfs-cmds' option resolution: the root's options, then each ancestor's, then the command's own. */
fun kuboOptionsFor(path: List<String>): List<KuboOption> =
    kuboGlobalOptions + (1..path.size).flatMap { kuboCommands[path.take(it).joinToString(" ")]?.options ?: emptyList() }

/** The subcommand names directly under [path] (the root when empty). */
fun kuboChildren(path: List<String>): List<String> =
    kuboCommands.keys.map { it.split(' ') }.filter { it.size == path.size + 1 && it.take(path.size) == path }.map { it.last() }

/** `ipfs`'s root options as `names:type;...`, from Kubo 0.44.0-dev's command tree. */
val kuboGlobalSpec: String = "repo-dir:string;config-file:string;config,c:string;debug,D:bool;help:bool;h:bool;local,L:bool;offline:bool;api:string;api-auth:string;cid-base:string;upgrade-cidv0-in-output:bool;encoding,enc:string;stream-channels:bool;timeout:string"

/** Every command of `ipfs` (Kubo 0.44.0-dev), as `path|rpc or local|text encoder|arguments|options`. */
val kuboCommandSpecs: Series<String> = s_[
    "add|rpc|false|path:f:rviR|recursive,r:bool;dereference-args:bool;stdin-name:string;hidden,H:bool;ignore:array;ignore-rules-path:string;empty-dirs,E:bool;dereference-symlinks:bool;quiet,q:bool;quieter,Q:bool;silent:bool;progress,p:bool;only-hash,n:bool;wrap-with-directory,w:bool;pin:bool;pin-name:string;to-files:string;cid-version:int;hash:string;raw-leaves:bool;chunker,s:string;trickle,t:bool;max-file-links:int;max-directory-links:int;max-hamt-fanout:int;inline:bool;inline-limit:int;nocopy:bool;fscache:bool;preserve-mode:bool;preserve-mtime:bool;mode:uint;mtime:int;mtime-nsecs:uint;fast-provide-root:bool;fast-provide-dag:bool;fast-provide-wait:bool",
    "bitswap|group|false||",
    "bitswap ledger|rpc|true|peer:s:r|",
    "bitswap reprovide|rpc|false||",
    "bitswap stat|rpc|true||verbose,v:bool;human:bool",
    "bitswap wantlist|rpc|true||peer,p:string",
    "block|group|false||",
    "block get|rpc|false|cid:s:ri|",
    "block put|rpc|true|data:f:rvi|cid-codec:string;mhtype:string;mhlen:int;pin:bool;allow-big-block:bool;format,f:string",
    "block rm|rpc|false|cid:s:rv|force,f:bool;quiet,q:bool",
    "block stat|rpc|true|cid:s:ri|",
    "bootstrap|rpc|true||",
    "bootstrap add|rpc|true|peer:s:vi|",
    "bootstrap list|rpc|true||expand-auto:bool",
    "bootstrap rm|rpc|true|peer:s:vi|all:bool",
    "bootstrap rm all|rpc|true||",
    "cat|rpc|false|ipfs-path:s:rvi|offset,o:int;length,l:int;progress,p:bool",
    "cid|group|false||",
    "cid base32|rpc|false|cid:s:rvi|",
    "cid bases|rpc|true||prefix:bool;numeric:bool",
    "cid codecs|rpc|true||numeric,n:bool;supported,s:bool",
    "cid format|rpc|false|cid:s:rvi|f:string;v:string;mc:string;b:string",
    "cid hashes|rpc|true||numeric,n:bool;supported,s:bool",
    "cid inspect|rpc|true|cid:s:ri|",
    "commands|rpc|true||flags,f:bool",
    "commands completion|group|false||",
    "commands completion bash|local|false||",
    "commands completion fish|local|false||",
    "commands completion zsh|local|false||",
    "config|rpc|true|key:s:r;value:s:|bool:bool;json:bool;expand-auto:bool",
    "config edit|local|false||",
    "config profile|group|false||",
    "config profile apply|rpc|true|profile:s:r|dry-run:bool",
    "config replace|rpc|false|file:f:r|",
    "config show|rpc|true||",
    "daemon|local|false||init:bool;init-config:string;init-profile:string;routing:string;mount:bool;mount-ipfs:string;mount-ipns:string;mount-mfs:string;unrestricted-api:bool;disable-transport-encryption:bool;enable-gc:bool;manage-fdlimit:bool;migrate:bool;enable-pubsub-experiment:bool;enable-namesys-pubsub:bool;enable-mplex-experiment:bool;agent-version-suffix:string",
    "dag|group|false||",
    "dag export|rpc|false|root:s:ri|progress,p:bool;local-only:bool",
    "dag get|rpc|false|ref:s:ri|output-codec:string",
    "dag import|rpc|true|path:f:rvi|pin-roots:bool;local-only:bool;silent:bool;stats:bool;fast-provide-root:bool;fast-provide-dag:bool;fast-provide-wait:bool;allow-big-block:bool",
    "dag put|rpc|true|object data:f:rvi|store-codec:string;input-codec:string;pin:bool;hash:string;allow-big-block:bool",
    "dag resolve|rpc|true|ref:s:ri|",
    "dag stat|rpc|true|root:s:rvi|progress,p:bool",
    "dht|group|false||",
    "dht findpeer|rpc|false||",
    "dht findprovs|rpc|false||",
    "dht get|rpc|false||",
    "dht provide|rpc|false||",
    "dht put|rpc|false||",
    "dht query|rpc|true|peerID:s:rv|verbose,v:bool",
    "diag|group|false||",
    "diag cmds|rpc|true||verbose,v:bool",
    "diag cmds clear|rpc|false||",
    "diag cmds set-time|rpc|false|time:s:r|",
    "diag datastore|group|false||",
    "diag datastore count|local|true|prefix:s:r|",
    "diag datastore get|local|true|key:s:r|hex:bool",
    "diag datastore put|local|false|key:s:r;value:s:r|",
    "diag healthy|rpc|false||",
    "diag profile|rpc|true||output,o:string;collectors:array;profile-time:string;mutex-profile-fraction:int;block-profile-rate:string",
    "diag sys|rpc|false||",
    "files|group|false||flush,f:bool",
    "files chcid|rpc|false|path:s:r|cid-version,cid-ver:int;hash:string",
    "files chmod|rpc|false|mode:s:r;path:s:r|",
    "files chroot|local|true|cid:s:|confirm:bool",
    "files cp|rpc|false|source:s:r;dest:s:r|force:bool;parents,p:bool",
    "files flush|rpc|false|path:s:|",
    "files ls|rpc|true|path:s:|long,l:bool;U:bool",
    "files mkdir|rpc|false|path:s:r|parents,p:bool;cid-version,cid-ver:int;hash:string",
    "files mv|rpc|false|source:s:r;dest:s:r|",
    "files read|rpc|false|path:s:r|offset,o:int;count,n:int",
    "files rm|rpc|false|path:s:rv|recursive,r:bool;force:bool",
    "files stat|rpc|true|path:s:r|format:string;hash:bool;size:bool;with-local:bool",
    "files touch|rpc|false|path:s:r|mtime:int;mtime-nsecs:uint",
    "files write|rpc|false|path:s:r;data:f:ri|offset,o:int;create,e:bool;parents,p:bool;truncate,t:bool;count,n:int;raw-leaves:bool;cid-version,cid-ver:int;hash:string",
    "filestore|group|false||",
    "filestore dups|rpc|true||",
    "filestore ls|rpc|false|obj:s:v|file-order:bool",
    "filestore verify|rpc|false|obj:s:v|file-order:bool;remove-bad-blocks:bool",
    "get|rpc|false|ipfs-path:s:ri|output,o:string;archive,a:bool;compress,C:bool;compression-level,l:int;progress,p:bool",
    "id|rpc|true|peerid:s:|format,f:string;peerid-base:string",
    "init|local|false|default-config:f:i|algorithm,a:string;bits,b:int;empty-repo,e:bool;profile,p:string",
    "key|group|false||",
    "key export|local|false|name:s:ri|output,o:string;format,f:string",
    "key gen|rpc|true|name:s:r|type,t:string;size,s:int;ipns-base:string",
    "key import|rpc|true|name:s:r;key:f:r|ipns-base:string;format,f:string;allow-any-key-type:bool",
    "key list|rpc|true||l:bool;ipns-base:string",
    "key ls|rpc|true||l:bool;ipns-base:string",
    "key rename|rpc|true|name:s:r;newName:s:r|force,f:bool;ipns-base:string",
    "key rm|rpc|true|name:s:rvi|l:bool;ipns-base:string",
    "key rotate|local|false||oldkey,o:string;type,t:string;size,s:int",
    "key sign|rpc|false|data:f:ri|key,k:string;ipns-base:string",
    "key verify|rpc|false|data:f:ri|key,k:string;signature,s:string;ipns-base:string",
    "log|group|false||",
    "log level|rpc|true|subsystem:s:;level:s:|",
    "log ls|rpc|true||",
    "log tail|rpc|false||log-level:string",
    "ls|rpc|true|ipfs-path:s:rvi|headers,v:bool;resolve-type:bool;size:bool;stream,s:bool;long,l:bool;human,H:bool;sort-size,S:bool",
    "mount|rpc|true||ipfs-path,f:string;ipns-path,n:string;mfs-path,m:string",
    "multibase|group|false||",
    "multibase decode|rpc|false|encoded_file:f:ri|",
    "multibase encode|rpc|false|file:f:ri|b:string",
    "multibase list|rpc|true||prefix:bool;numeric:bool",
    "multibase transcode|rpc|false|encoded_file:f:ri|b:string",
    "name|group|false||",
    "name get|rpc|false|name:s:r|",
    "name inspect|rpc|true|record:f:ri|verify:string;dump:bool",
    "name publish|rpc|true|ipfs-path:s:ri|key,k:string;resolve:bool;lifetime,t:string;ttl:string;quieter,Q:bool;v1compat:bool;allow-offline:bool;allow-delegated:bool;sequence:uint;ipns-base:string",
    "name pubsub|group|false||",
    "name pubsub cancel|rpc|true|name:s:r|",
    "name pubsub state|rpc|true||",
    "name pubsub subs|rpc|true||ipns-base:string",
    "name put|rpc|true|name:s:r;record:f:ri|force,f:bool;allow-offline:bool;allow-delegated:bool;quiet,q:bool",
    "name resolve|rpc|true|name:s:|recursive,r:bool;nocache,n:bool;dht-record-count,dhtrc:uint;dht-timeout,dhtt:string;stream,s:bool",
    "object|group|false||",
    "object data|rpc|false||",
    "object diff|rpc|true|obj_a:s:r;obj_b:s:r|verbose,v:bool",
    "object get|rpc|false||",
    "object links|rpc|false||",
    "object new|rpc|false||",
    "object patch|group|false||allow-big-block:bool",
    "object patch add-link|rpc|true|root:s:r;name:s:r;ref:s:r|create,p:bool;allow-non-unixfs,:bool",
    "object patch append-data|rpc|false||",
    "object patch rm-link|rpc|true|root:s:r;name:s:r|allow-non-unixfs,:bool",
    "object patch set-data|rpc|false||",
    "object put|rpc|false||",
    "object stat|rpc|false||",
    "p2p|group|false||",
    "p2p close|rpc|true||all,a:bool;protocol,p:string;listen-address,l:string;target-address,t:string",
    "p2p forward|rpc|true|protocol:s:r;listen-address:s:r;target-address:s:r|allow-custom-protocol:bool;foreground,f:bool",
    "p2p listen|rpc|true|protocol:s:r;target-address:s:r|allow-custom-protocol:bool;report-peer-id,r:bool;foreground,f:bool",
    "p2p ls|rpc|true||headers,v:bool",
    "p2p stream|group|false||",
    "p2p stream close|rpc|false|id:s:|all,a:bool",
    "p2p stream ls|rpc|true||headers,v:bool",
    "pin|group|false||",
    "pin add|rpc|true|ipfs-path:s:rvi|recursive,r:bool;name,n:string;progress:bool;fast-provide-root:bool;fast-provide-dag:bool;fast-provide-wait:bool",
    "pin ls|rpc|true|ipfs-path:s:v|type,t:string;quiet,q:bool;name,n:string;stream,s:bool;names:bool",
    "pin remote|group|false||",
    "pin remote add|rpc|true|ipfs-path:s:r|service:string;name:string;background:bool",
    "pin remote ls|rpc|true||service:string;name:string;cid:array;status:array",
    "pin remote rm|rpc|false||service:string;name:string;cid:array;status:array;force:bool",
    "pin remote service|group|false||",
    "pin remote service add|rpc|false|service:s:r;endpoint:s:r;key:s:r|",
    "pin remote service ls|rpc|true||stat:bool",
    "pin remote service rm|rpc|false|service:s:r|",
    "pin rm|rpc|true|ipfs-path:s:rvi|recursive,r:bool",
    "pin update|rpc|true|from-path:s:r;to-path:s:r|unpin:bool;fast-provide-root:bool;fast-provide-dag:bool;fast-provide-wait:bool",
    "pin verify|rpc|true||verbose:bool;quiet,q:bool",
    "ping|rpc|true|peer ID:s:rvi|count,n:int",
    "provide|group|false||",
    "provide clear|rpc|true||quiet,q:bool",
    "provide once|rpc|true|cid:s:rvi|recursive,r:bool",
    "provide stat|rpc|true||lan:bool;all,a:bool;compact:bool;connectivity:bool;network:bool;schedule:bool;timings:bool;workers:bool;operations:bool;queues:bool",
    "pubsub|group|false||",
    "pubsub ls|rpc|true||",
    "pubsub peers|rpc|true|topic:s:|",
    "pubsub pub|rpc|false|topic:s:r;data:f:ri|",
    "pubsub reset|rpc|true||peer,p:string",
    "pubsub sub|rpc|true|topic:s:r|",
    "refs|rpc|true|ipfs-path:s:rvi|format:string;edges,e:bool;unique,u:bool;recursive,r:bool;max-depth:int",
    "refs local|rpc|true||",
    "repo|group|false||",
    "repo gc|rpc|true||stream-errors:bool;quiet,q:bool;silent:bool",
    "repo ls|rpc|true||",
    "repo migrate|local|false||to:int;allow-downgrade:bool",
    "repo stat|rpc|true||size-only,s:bool;human,H:bool",
    "repo verify|rpc|true||drop:bool;heal:bool;heal-timeout:string",
    "repo version|rpc|true||quiet,q:bool",
    "resolve|rpc|true|name:s:ri|recursive,r:bool;dht-record-count,dhtrc:int;dht-timeout,dhtt:string",
    "routing|group|false||",
    "routing findpeer|rpc|true|peerID:s:rv|verbose,v:bool",
    "routing findprovs|rpc|true|key:s:rv|verbose,v:bool;num-providers,n:int",
    "routing get|rpc|true|key:s:rv|",
    "routing provide|rpc|true|key:s:rvi|verbose,v:bool;recursive,r:bool",
    "routing put|rpc|true|key:s:r;value-file:f:ri|allow-offline:bool",
    "routing reprovide|rpc|false||",
    "shutdown|rpc|false||",
    "stats|group|false||",
    "stats bitswap|rpc|true||verbose,v:bool;human:bool",
    "stats bw|rpc|false||peer,p:string;proto,t:string;poll:bool;interval,i:string",
    "stats dht|rpc|true|dht:s:v|",
    "stats provide|rpc|true||lan:bool;all,a:bool;compact:bool;connectivity:bool;network:bool;schedule:bool;timings:bool;workers:bool;operations:bool;queues:bool",
    "stats repo|rpc|true||size-only,s:bool;human,H:bool",
    "stats reprovide|rpc|true||lan:bool;all,a:bool;compact:bool;connectivity:bool;network:bool;schedule:bool;timings:bool;workers:bool;operations:bool;queues:bool",
    "swarm|group|false||",
    "swarm addrs|rpc|true||",
    "swarm addrs autonat|rpc|true||",
    "swarm addrs listen|rpc|true||",
    "swarm addrs local|rpc|true||id:bool",
    "swarm connect|rpc|true|address:s:rvi|",
    "swarm disconnect|rpc|true|address:s:rvi|",
    "swarm filters|rpc|true||",
    "swarm filters add|rpc|true|address:s:rvi|",
    "swarm filters rm|rpc|true|address:s:rvi|",
    "swarm peering|group|false||",
    "swarm peering add|rpc|true|address:s:rv|",
    "swarm peering ls|rpc|true||",
    "swarm peering rm|rpc|true|ID:s:rv|",
    "swarm peers|rpc|true||verbose,v:bool;streams:bool;latency:bool;direction:bool;identify:bool",
    "swarm resources|rpc|true||",
    "update|group|false||",
    "update check|local|true||pre:bool",
    "update clean|local|true||",
    "update install|local|true|version:s:|pre:bool;allow-downgrade:bool",
    "update revert|local|true||",
    "update versions|local|true||count,n:int;pre:bool",
    "version|rpc|true||number,n:bool;commit:bool;repo:bool;all:bool",
    "version check|rpc|false||min-percent,t:int",
    "version deps|rpc|true||"
]
