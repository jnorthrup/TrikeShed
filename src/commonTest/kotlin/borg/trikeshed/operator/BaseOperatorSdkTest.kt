package borg.trikeshed.operator

import borg.trikeshed.lib.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class BaseOperatorSdkTest {
    private val one: K8sEvent<String> = K8sEvent.Added("one")
    private val two: K8sEvent<String> = K8sEvent.Added("two")
    private class Seen : Reconciler<String> {
        val events = mutableListOf<K8sEvent<String>>()
        override suspend fun reconcile(event: K8sEvent<String>) { events.add(event) }
    }

    @Test fun startedOperatorReconcilesWhatIsDispatchedToIt() = runTest {
        val owner = Job()
        val sdk = BaseOperatorSdk<String>(CoroutineScope(coroutineContext + owner))
        val seen = Seen(); sdk.registerReconciler(seen)
        try {
            sdk.start(); runCurrent()
            sdk.dispatchEvent(one); runCurrent()
            assertEquals(_l[one], seen.events)
        } finally { owner.cancelAndJoin() }
    }

    @Test fun stoppedOperatorReconcilesNothingFurther() = runTest {
        val owner = Job()
        val sdk = BaseOperatorSdk<String>(CoroutineScope(coroutineContext + owner))
        val seen = Seen(); sdk.registerReconciler(seen)
        try {
            sdk.start(); runCurrent()
            sdk.dispatchEvent(one); runCurrent()
            sdk.stop(); runCurrent()
            sdk.dispatchEvent(two); runCurrent()
            assertEquals(_l[one], seen.events, "an event dispatched after stop() reached a reconciler")
        } finally { owner.cancelAndJoin() }
    }

    @Test fun aSecondStartMakesNoSecondCollector() = runTest {
        val owner = Job()
        val sdk = BaseOperatorSdk<String>(CoroutineScope(coroutineContext + owner))
        val seen = Seen(); sdk.registerReconciler(seen)
        try {
            sdk.start(); sdk.start(); runCurrent()
            sdk.dispatchEvent(one); runCurrent()
            assertEquals(_l[one], seen.events, "an event reached a reconciler once for each collector")
        } finally { owner.cancelAndJoin() }
    }

    @Test fun aStoppedOperatorStartsAgain() = runTest {
        val owner = Job()
        val sdk = BaseOperatorSdk<String>(CoroutineScope(coroutineContext + owner))
        val seen = Seen(); sdk.registerReconciler(seen)
        try {
            sdk.start(); runCurrent()
            sdk.stop(); runCurrent()
            sdk.start(); runCurrent()
            sdk.dispatchEvent(two); runCurrent()
            assertEquals(_l[two], seen.events)
        } finally { owner.cancelAndJoin() }
    }
}
