package org.cprime.xlsviewer

import com.intellij.testFramework.fixtures.BasePlatformTestCase

class XlsViewerConfigurableTest : BasePlatformTestCase() {

    private var closeAction = CloseAction.SAVE

    override fun setUp() {
        super.setUp()
        closeAction = XlsViewerSettings.getInstance().state.closeAction
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.closeAction = closeAction
        } finally {
            super.tearDown()
        }
    }

    fun testResetShowsTheStoredValueAndApplyStoresTheSelection() {
        XlsViewerSettings.getInstance().state.closeAction = CloseAction.DISCARD
        val configurable = XlsViewerConfigurable()
        try {
            assertNotNull("the settings panel must be built", configurable.createComponent())
            configurable.reset()
            assertEquals(CloseAction.DISCARD, configurable.selectedForTests())
            assertFalse(configurable.isModified())

            configurable.selectForTests(CloseAction.SAVE)
            assertTrue("a changed selection must mark the page modified", configurable.isModified())
            configurable.apply()

            assertEquals(CloseAction.SAVE, XlsViewerSettings.getInstance().state.closeAction)
            assertFalse(configurable.isModified())
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testIdMatchesTheRegistration() {
        assertEquals("org.cprime.xlsviewer.settings", XlsViewerConfigurable().getId())
    }
}
