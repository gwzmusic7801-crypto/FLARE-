package com.example

import com.example.network.PrService
import com.example.network.extractInstagramUsername
import com.example.network.instagramFollows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun `filters instagram follow services and extracts usernames`() {
        val services = listOf(
            PrService("1", "instagram", "follow", "https://www.instagram.com/Creator.One/", 0.5, emptyMap()),
            PrService("2", "Instagram", "FOLLOW", "@second_user", 0.5, emptyMap()),
            PrService("3", "tiktok", "follow", "@ignored_tt", 0.5, emptyMap()),
            PrService("4", "instagram", "like", "https://www.instagram.com/p/ABC/", 0.2, emptyMap()),
            PrService("5", "instagram", "follow", "https://www.instagram.com/reel/XYZ/", 0.5, emptyMap()),
            PrService("6", "instagram", "follow", "valid.user_3", 0.5, emptyMap()),
        )

        val filtered = services.instagramFollows()
        assertEquals(4, filtered.size)

        val usernames = filtered.mapNotNull { it.extractInstagramUsername() }
        assertEquals(listOf("creator.one", "second_user", "valid.user_3"), usernames)
        assertNull(services[4].extractInstagramUsername())
    }
}
