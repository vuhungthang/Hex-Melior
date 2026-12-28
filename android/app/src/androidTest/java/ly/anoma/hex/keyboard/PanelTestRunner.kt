package ly.anoma.hex.keyboard

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import org.junit.runner.JUnitCore

class PanelTestRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = run {
            PanelViewsInstrumentedTest.targetContext = targetContext
            HintShiftInstrumentedTest.targetContext = targetContext
            JUnitCore.runClasses(PanelViewsInstrumentedTest::class.java, HintShiftInstrumentedTest::class.java)
        }
        val status = Bundle()
        val message = if (result.wasSuccessful()) "OK (${result.runCount} tests)"
            else result.failures.joinToString("\n") { it.toString() + "\n" + it.trace }
        status.putString("stream", message)
        finish(if (result.wasSuccessful()) Activity.RESULT_OK else Activity.RESULT_CANCELED, status)
    }
}
