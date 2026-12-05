package neth.iecal.curbox.utils

import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.LocationBlockMode
import neth.iecal.curbox.data.models.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationRulesTest {
    private val office = SavedPlace("office", "Office", 48.8584, 2.2945, 200)
    private val home = SavedPlace("home", "Home", 48.8738, 2.2950, 200)

    private fun location(mode: LocationBlockMode, vararg places: SavedPlace) =
        AppGroupLocationConfig(isEnabled = true, mode = mode, places = places.toList())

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
    fun insideBlocksOnlyAtPlace() {
        val config = location(LocationBlockMode.Inside, office)
        assertTrue(config.allowsBlockingAt(48.8585, 2.2946))
        assertFalse(config.allowsBlockingAt(home.latitude, home.longitude))
        assertFalse(config.allowsBlockingAt(null, null))
    }

    @Test
    fun outsideBlocksAwayFromPlaces() {
        val config = location(LocationBlockMode.Outside, home)
        assertFalse(config.allowsBlockingAt(home.latitude, home.longitude))
        assertTrue(config.allowsBlockingAt(office.latitude, office.longitude))
        assertTrue(config.allowsBlockingAt(null, null))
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
        assertFalse(isSameOrStricter(AppGroupLocationConfig(), location(LocationBlockMode.Inside, office)))
    }

    @Test
    fun removingLocationIsStricter() {
        assertTrue(isSameOrStricter(location(LocationBlockMode.Inside, office), AppGroupLocationConfig()))
        assertTrue(isSameOrStricter(
            location(LocationBlockMode.Inside, office),
            location(LocationBlockMode.Inside, office).copy(isEnabled = false)
        ))
    }

    @Test
    fun insideStricterWithMoreOrBiggerPlaces() {
        val old = location(LocationBlockMode.Inside, office)
        assertTrue(isSameOrStricter(old, location(LocationBlockMode.Inside, office, home)))
        assertTrue(isSameOrStricter(old, location(LocationBlockMode.Inside, office.copy(radiusMeters = 500))))
        assertFalse(isSameOrStricter(old, location(LocationBlockMode.Inside, office.copy(radiusMeters = 100))))
        assertFalse(isSameOrStricter(old, location(LocationBlockMode.Inside, home)))
    }

    @Test
    fun outsideStricterWithFewerOrSmallerPlaces() {
        val old = location(LocationBlockMode.Outside, home, office)
        assertTrue(isSameOrStricter(old, location(LocationBlockMode.Outside, home)))
        assertTrue(isSameOrStricter(old, location(LocationBlockMode.Outside, home.copy(radiusMeters = 100))))
        assertFalse(isSameOrStricter(
            location(LocationBlockMode.Outside, home),
            location(LocationBlockMode.Outside, home, office)
        ))
    }

    @Test
    fun changingModeIsWeaker() {
        assertFalse(isSameOrStricter(
            location(LocationBlockMode.Inside, office),
            location(LocationBlockMode.Outside, office)
        ))
    }
}
