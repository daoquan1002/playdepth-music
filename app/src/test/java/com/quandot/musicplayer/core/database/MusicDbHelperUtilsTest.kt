package com.quandot.musicplayer.core.database

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicDbHelperUtilsTest {

    @Test
    fun escapeSqlLikePrefix_escapesBackslashPercentAndUnderscore() {
        assertEquals("webdav://acc\\_1/", escapeSqlLikePrefix("webdav://acc_1/"))
        assertEquals("webdav://acc\\%20/", escapeSqlLikePrefix("webdav://acc%20/"))
        assertEquals("a\\\\b\\_c\\%d", escapeSqlLikePrefix("a\\b_c%d"))
        assertEquals("webdav://simple/", escapeSqlLikePrefix("webdav://simple/"))
    }
}
