package org.cprime.xlsviewer

import com.intellij.testFramework.fixtures.BasePlatformTestCase

class XlsViewerConfigurableTest : BasePlatformTestCase() {

    private var closeAction = CloseAction.SAVE
    private var rtfClipboard = false
    private var mergeToolEnabled = true

    override fun setUp() {
        super.setUp()
        closeAction = XlsViewerSettings.getInstance().state.closeAction
        rtfClipboard = XlsViewerSettings.getInstance().state.rtfClipboard
        mergeToolEnabled = XlsViewerSettings.getInstance().state.mergeToolEnabled
    }

    override fun tearDown() {
        try {
            XlsViewerSettings.getInstance().state.closeAction = closeAction
            XlsViewerSettings.getInstance().state.rtfClipboard = rtfClipboard
            XlsViewerSettings.getInstance().state.mergeToolEnabled = mergeToolEnabled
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

    fun testRtfClipboardCheckboxFollowsTheStoredValue() {
        XlsViewerSettings.getInstance().state.rtfClipboard = true
        val configurable = XlsViewerConfigurable()
        try {
            configurable.createComponent()
            configurable.reset()
            assertTrue(configurable.rtfForTests())
            assertFalse(configurable.isModified())

            configurable.setRtfForTests(false)
            assertTrue(configurable.isModified())
            configurable.apply()
            assertFalse(XlsViewerSettings.getInstance().state.rtfClipboard)
            assertFalse(configurable.isModified())
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testMergeToolCheckboxFollowsTheStoredValue() {
        XlsViewerSettings.getInstance().state.mergeToolEnabled = false
        val configurable = XlsViewerConfigurable()
        try {
            configurable.createComponent()
            configurable.reset()
            assertFalse(configurable.mergeToolForTests())
            assertFalse(configurable.isModified())

            configurable.setMergeToolForTests(true)
            assertTrue(configurable.isModified())
            configurable.apply()
            assertTrue(XlsViewerSettings.getInstance().state.mergeToolEnabled)
            assertFalse(configurable.isModified())
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testIdMatchesTheRegistration() {
        assertEquals("org.cprime.xlsviewer.settings", XlsViewerConfigurable().getId())
    }
}
