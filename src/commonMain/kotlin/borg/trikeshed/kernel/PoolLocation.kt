package borg.trikeshed.kernel

import borg.trikeshed.userspace.volume.Volume

/**
 * A member whose bytes live under [root]. The location is indirection, not identity: a pool moves by giving its
 * members another root, and nothing else about the pool changes.
 */
class LocatedVolume(val root: String, val volume: Volume) : Volume by volume

/**
 * Free space of each member's filesystem through [usable] (JVM: `java.io.File(root).usableSpace`); a member with
 * no location reports its whole capacity, so a pool of bare volumes still plans.
 */
fun filesystemFreeSpace(usable: (String) -> Long): FreeSpace = FreeSpace { member ->
    (member as? LocatedVolume)?.let { usable(it.root) } ?: (member.capacity * member.blockSize)
}
