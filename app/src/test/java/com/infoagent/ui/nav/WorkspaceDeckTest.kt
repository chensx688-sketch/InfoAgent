package com.infoagent.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceDeckTest {
    @Test fun fractionalPageTranslationNeverExposesAColumnBetweenPanes() {
        val knownGap = 1.01250005f
        for (width in listOf(1, 360, 411, 720, 1080, 1220, 1440)) {
            for (position in listOf(knownGap) + (0..1600).map { it / 800f }) {
                for (index in 0..1) {
                    assertEquals("width=$width position=$position index=$index", width,
                        workspaceOffsetPx(index + 1, position, width) - workspaceOffsetPx(index, position, width))
                }
            }
        }
    }

    @Test fun pointerMovesEveryNativePanelByOneContinuousCoordinate() {
        assertEquals(-400, workspaceOffsetPx(0, 0.4f, 1000))
        assertEquals(600, workspaceOffsetPx(1, 0.4f, 1000))
        assertEquals(-400, workspaceOffsetPx(1, 1.4f, 1000))
        assertEquals(600, workspaceOffsetPx(2, 1.4f, 1000))
        assertEquals(0, workspaceOffsetPx(1, 1f, 1000))
    }

    @Test fun previewIsBoundedAndInvalidValuesRestoreCommittedPosition() {
        assertEquals(1f, workspacePosition(null, 1, 3), 0f)
        assertEquals(1f, workspacePosition(Float.NaN, 1, 3), 0f)
        assertEquals(0f, workspacePosition(-4f, 1, 3), 0f)
        assertEquals(2f, workspacePosition(4f, 1, 3), 0f)
    }

    @Test fun deepBriefAndSettingsNeverBecomePlainRootTabs() {
        assertEquals(2, workspaceTabIndex("agent"))
        assertEquals(0, workspaceTabIndex("today"))
        assertNull(workspaceTabIndex("agent?sliceId=84&date=2026-12-15"))
        assertNull(workspaceTabIndex("settings/capture"))
        assertNull(workspaceTabIndex("memos"))
    }
}
