package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationRulesTest {
    private val office = SavedPlace("office", "Office", 48.8584, 2.2945, 200)
    private val home = SavedPlace("home", "Home", 48.8738, 2.2950, 200)

    private fun location(vararg places: SavedPlace) =
        AppGroupLocationConfig(isEnabled = true, places = places.toList())

    private fun outside(vararg places: SavedPlace) = location(*places).copy(blockOutside = true)

    private fun group(location: AppGroupLocationConfig) = AppGroup(
        id = "g",
        selectedPackages = listOf("a.app"),
        config = AppGroupConfig(),
        isActive = true,
        locationConfig = location,
    )

    private fun isSameOrStricter(old: AppGroupLocationConfig, new: AppGroupLocationConfig) =
        RestrictionComparator.appGroups(listOf(group(old)), listOf(group(new)))

    @Test
    fun distanceMatchesKnownValue() {
        // The two points are about 1.7 km apart.
        val d = distanceMeters(office.latitude, office.longitude, home.latitude, home.longitude)
        assertEquals(1_715.0, d, 20.0)
    }

    @Test
    fun blocksOnlyAtPlace() {
        val config = location(office)
        assertTrue(config.allowsBlockingAt(48.8585, 2.2946))
        assertFalse(config.allowsBlockingAt(home.latitude, home.longitude))
        assertFalse(config.allowsBlockingAt(null, null))
    }


    @Test
    fun configWithoutPlacesNeverHoldsBack() {
        assertTrue(AppGroupLocationConfig().allowsBlockingAt(null, null))
        assertTrue(AppGroupLocationConfig(isEnabled = true).allowsBlockingAt(0.0, 0.0))
    }

    @Test
    fun parsesCoordinates() {
        assertEquals(48.8584 to 2.2945, parseCoordinates("48.8584, 2.2945"))
        assertEquals(-33.9 to 151.2, parseCoordinates("(-33.9,151.2)"))
        assertNull(parseCoordinates("91, 0"))
        assertNull(parseCoordinates("hello"))
    }

    @Test
    fun addingLocationIsWeaker() {
        assertFalse(isSameOrStricter(AppGroupLocationConfig(), location(office)))
    }

    @Test
    fun removingLocationIsStricter() {
        assertTrue(isSameOrStricter(location(office), AppGroupLocationConfig()))
        assertTrue(isSameOrStricter(
            location(office),
            location(office).copy(isEnabled = false)
        ))
    }

    @Test
    fun stricterWithMoreOrBiggerPlaces() {
        val old = location(office)
        assertTrue(isSameOrStricter(old, location(office, home)))
        assertTrue(isSameOrStricter(old, location(office.copy(radiusMeters = 500))))
        assertFalse(isSameOrStricter(old, location(office.copy(radiusMeters = 100))))
        assertFalse(isSameOrStricter(old, location(home)))
    }

    @Test
    fun blocksAtAnyOfSeveralPlaces() {
        val config = location(office, home)
        assertTrue(config.allowsBlockingAt(office.latitude, office.longitude))
        assertTrue(config.allowsBlockingAt(home.latitude, home.longitude))
        assertFalse(config.allowsBlockingAt(48.80, 2.20))
    }

    @Test
    fun removingOneOfSeveralPlacesIsWeaker() {
        assertFalse(isSameOrStricter(location(office, home), location(office)))
    }

    @Test
    fun outsideBlocksEverywhereExceptPlaces() {
        val config = outside(home)
        assertFalse(config.allowsBlockingAt(home.latitude, home.longitude))
        assertTrue(config.allowsBlockingAt(office.latitude, office.longitude))
    }

    @Test
    fun outsideBlocksWhenPositionUnknown() {
        assertTrue(outside(home).allowsBlockingAt(null, null))
    }

    @Test
    fun outsideWithoutPlacesBlocksEverywhere() {
        assertTrue(AppGroupLocationConfig(isEnabled = true, blockOutside = true)
            .allowsBlockingAt(home.latitude, home.longitude))
    }

    @Test
    fun outsideStricterWithFewerOrSmallerPlaces() {
        val old = outside(office, home)
        assertTrue(isSameOrStricter(old, outside(office)))
        assertTrue(isSameOrStricter(old, outside(office.copy(radiusMeters = 100), home)))
        assertTrue(isSameOrStricter(old, AppGroupLocationConfig()))
        assertFalse(isSameOrStricter(outside(office), outside(office, home)))
        assertFalse(isSameOrStricter(outside(office), outside(office.copy(radiusMeters = 500))))
    }

    @Test
    fun switchingModeWaits() {
        assertFalse(isSameOrStricter(location(office), outside(office)))
        assertFalse(isSameOrStricter(outside(office), location(office)))
    }

    @Test
    fun oldSettingsWithoutModeBlockOnlyAtPlaces() {
        val json = """{"isEnabled":true,"places":[{"id":"h","latitude":48.8738,"longitude":2.295,"radiusMeters":200}]}"""
        val config = com.google.gson.Gson().fromJson(json, AppGroupLocationConfig::class.java)
        assertFalse(config.blockOutside)
        assertTrue(config.allowsBlockingAt(home.latitude, home.longitude))
    }
}
