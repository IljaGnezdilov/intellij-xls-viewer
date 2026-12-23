package org.cprime.xlsviewer.ui

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * `XlsUndoKeyDispatcherTest` calls `dispatch` directly, so a typo in the extension point or the
 * class name in `plugin.xml` would only show up at runtime as a missing dispatcher. This test
 * guards the declarative registration.
 */
class XlsUndoKeyDispatcherRegistrationTest : BasePlatformTestCase() {

    fun testDispatcherIsRegisteredThroughTheIdeEventQueueDispatcherExtensionPoint() {
        val dispatchers = ExtensionPointName.create<IdeEventQueue.EventDispatcher>(
            "com.intellij.ideEventQueueDispatcher",
        )
        val registered = dispatchers.extensionList.count { it is XlsUndoKeyDispatcher }
        assertEquals(
            "com.intellij.ideEventQueueDispatcher must expose XlsUndoKeyDispatcher exactly once",
            1,
            registered,
        )
    }
}
