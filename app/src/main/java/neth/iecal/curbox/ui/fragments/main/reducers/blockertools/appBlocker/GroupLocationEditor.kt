package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.SavedPlace
import neth.iecal.curbox.databinding.DialogSavedPlaceBinding
import neth.iecal.curbox.databinding.ItemSavedPlaceBinding
import neth.iecal.curbox.databinding.SectionGroupLocationBinding
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.LocationMonitor
import neth.iecal.curbox.utils.parseCoordinates
import java.text.DecimalFormat
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Runs the "Depends on where I am" section of the app group screen. The config lives in
 * the view model through [getConfig] and [setConfig]; saving the group stores it.
 *
 * Create it as a field of [fragment] so its permission launchers register before the fragment starts.
 */
class GroupLocationEditor(
    private val fragment: Fragment,
    private val getConfig: () -> AppGroupLocationConfig,
    private val setConfig: (AppGroupLocationConfig) -> Unit,
) {
    private companion object {
        const val DEFAULT_RADIUS_METERS = 200

        /** The slider's stops. They grow with the size, so small places stay easy to pick. */
        val RADIUS_CHOICES = listOf(
            100, 150, 200, 250, 300, 400, 500, 750, 1_000, 1_500, 2_000, 3_000, 5_000, 7_500,
            10_000, 15_000, 20_000, 30_000, 40_000, 50_000
        )
    }

    private var binding: SectionGroupLocationBinding? = null
    private var locationRequest: CancellationSignal? = null

    /** What to do once the permission flow ends with foreground access granted. */
    private var afterPermission: (() -> Unit)? = null

    private val foregroundPermissionLauncher = fragment.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) {
            requestBackgroundPermissionIfNeeded()
        } else {
            afterPermission = null
            fragment.context?.let {
                Toast.makeText(it, R.string.location_permission_denied, Toast.LENGTH_SHORT).show()
            }
        }
        updatePermissionCard()
    }

    private val backgroundPermissionLauncher = fragment.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        onPermissionFlowDone()
    }

    fun bind(binding: SectionGroupLocationBinding) {
        this.binding = binding
        binding.checkOnlyHere.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked == getConfig().isEnabled) return@setOnCheckedChangeListener
            setConfig(getConfig().copy(isEnabled = isChecked))
            render()
            if (isChecked && !hasAllPermissions()) startPermissionFlow(null)
        }
        binding.locationModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val blockOutside = checkedId == R.id.btn_location_outside
            if (blockOutside == getConfig().blockOutside) return@addOnButtonCheckedListener
            setConfig(getConfig().copy(blockOutside = blockOutside))
            renderMode()
        }
        binding.btnGrantPermission.setOnClickListener { startPermissionFlow(null) }
        binding.btnAddCurrentLocation.setOnClickListener {
            if (hasForegroundPermission()) addCurrentLocation()
            else startPermissionFlow(::addCurrentLocation)
        }
        binding.btnAddByCoordinates.setOnClickListener { showPlaceDialog(null) }
        binding.btnPickSavedPlace.setOnClickListener { pickSavedPlace() }
        render()
    }

    fun unbind() {
        locationRequest?.cancel()
        locationRequest = null
        binding = null
    }

    /** Shows the current config. Call again after the config is replaced, for example on load. */
    fun render() {
        val binding = binding ?: return
        val config = getConfig()
        binding.checkOnlyHere.isChecked = config.isEnabled
        binding.locationOptions.visibility = if (config.isEnabled) View.VISIBLE else View.GONE
        renderMode()
        renderPlaces()
        updatePermissionCard()
    }

    private fun renderMode() {
        val binding = binding ?: return
        val blockOutside = getConfig().blockOutside
        binding.locationModeToggle.check(if (blockOutside) R.id.btn_location_outside else R.id.btn_location_inside)
        binding.tvLocationHint.setText(
            if (blockOutside) R.string.location_outside_hint else R.string.location_only_here_hint
        )
    }

    private fun renderPlaces() {
        val binding = binding ?: return
        val places = getConfig().places
        binding.placesContainer.removeAllViews()
        binding.tvNoPlaces.visibility = if (places.isEmpty()) View.VISIBLE else View.GONE
        places.forEach { place ->
            val row = ItemSavedPlaceBinding.inflate(fragment.layoutInflater, binding.placesContainer, false)
            row.tvPlaceName.text = place.name
            row.tvPlaceDetails.text = fragment.getString(
                R.string.location_place_details,
                formatCoordinate(place.latitude),
                formatCoordinate(place.longitude),
                formatRadius(place.radiusMeters)
            )
            row.btnEditPlace.setOnClickListener {
                showPlaceDialog(place.latitude to place.longitude, place)
            }
            row.btnDeletePlace.setOnClickListener {
                val config = getConfig()
                setConfig(config.copy(places = config.places.filter { it.id != place.id }))
                renderPlaces()
            }
            binding.placesContainer.addView(row.root)
        }
    }

    private fun formatRadius(meters: Int): String =
        if (meters < 1000) fragment.getString(R.string.location_meters, meters)
        else fragment.getString(R.string.location_kilometers, DecimalFormat("0.##").format(meters / 1000.0))

    private fun formatCoordinate(value: Double) = String.format(Locale.US, "%.5f", value)

    /**
     * Asks for the place's name and size. [known] holds coordinates found from the phone;
     * without them the user types the coordinates in. [editing] is the place to change, if any.
     */
    private fun showPlaceDialog(known: Pair<Double, Double>?, editing: SavedPlace? = null) {
        val context = fragment.context ?: return
        val dialogBinding = DialogSavedPlaceBinding.inflate(fragment.layoutInflater)
        dialogBinding.layoutCoordinates.visibility = if (known == null) View.VISIBLE else View.GONE
        val slider = dialogBinding.sliderRadius
        slider.valueFrom = 0f
        slider.valueTo = RADIUS_CHOICES.lastIndex.toFloat()
        slider.stepSize = 1f
        // An older place may have a size between two stops. It keeps it until the slider moves.
        var radius = editing?.radiusMeters ?: DEFAULT_RADIUS_METERS
        slider.value = RADIUS_CHOICES.indices.minByOrNull { abs(RADIUS_CHOICES[it] - radius) }!!.toFloat()
        slider.setLabelFormatter { formatRadius(RADIUS_CHOICES[it.roundToInt()]) }
        fun showRadius() {
            dialogBinding.tvRadius.text =
                fragment.getString(R.string.location_radius, formatRadius(radius))
        }
        showRadius()
        slider.addOnChangeListener { _, value, _ ->
            radius = RADIUS_CHOICES[value.roundToInt()]
            showRadius()
        }
        editing?.let { dialogBinding.etPlaceName.setText(it.name) }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (editing == null) R.string.location_add_place_title else R.string.location_edit_place)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (editing == null) R.string.location_add else R.string.save, null)
            .show()
        // Set here so a bad coordinate keeps the dialog open.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val coordinates = known ?: parseCoordinates(dialogBinding.etCoordinates.text.toString())
            if (coordinates == null) {
                dialogBinding.layoutCoordinates.error = fragment.getString(R.string.location_coordinates_invalid)
                return@setOnClickListener
            }
            val name = dialogBinding.etPlaceName.text.toString().trim()
                .ifEmpty { fragment.getString(R.string.location_place_default_name) }
            val place = SavedPlace(
                id = editing?.id ?: UUID.randomUUID().toString(),
                name = name,
                latitude = coordinates.first,
                longitude = coordinates.second,
                radiusMeters = radius
            )
            val config = getConfig()
            val places = if (editing == null) config.places + place
            else config.places.map { if (it.id == editing.id) place else it }
            setConfig(config.copy(places = places))
            renderPlaces()
            savePlace(place, editing)
            dialog.dismiss()
        }
    }

    private val dataStore by lazy { DataStoreManager(fragment.requireContext()) }

    /**
     * Keeps a place for picking in other groups, unless the same place is saved. An edited place
     * takes the spot of its old version, [replaced]. Other groups keep their own copies.
     */
    private fun savePlace(place: SavedPlace, replaced: SavedPlace? = null) {
        fragment.lifecycleScope.launch {
            dataStore.updateSavedPlaces { all ->
                val saved = if (replaced == null) all else all.filterNot { it.samePlace(replaced) }
                if (saved.any { it.samePlace(place) }) saved else saved + place
            }
        }
    }

    /**
     * Offers the saved places, plus places other groups use that were added before places were
     * saved, leaving out the ones this group already has. Picked places are copied into the group.
     */
    private fun pickSavedPlace() {
        val context = fragment.context ?: return
        fragment.lifecycleScope.launch {
            val settings = dataStore.settingsForEditing.first()
            val saved = settings.savedPlaces
            val fromGroups = settings.blockedAppGroups.flatMap { it.locationConfig.places }
            val candidates = (saved + fromGroups)
                .fold(listOf<SavedPlace>()) { acc, p -> if (acc.any { it.samePlace(p) }) acc else acc + p }
                .filter { p -> getConfig().places.none { it.samePlace(p) } }
            val builder = MaterialAlertDialogBuilder(context).setTitle(R.string.location_pick_saved_title)
            if (candidates.isEmpty()) {
                builder.setMessage(
                    if (saved.isEmpty() && fromGroups.isEmpty()) R.string.location_pick_saved_none
                    else R.string.location_pick_saved_all_used
                ).setPositiveButton(android.R.string.ok, null)
            } else {
                val checked = BooleanArray(candidates.size)
                val labels = candidates.map {
                    fragment.getString(R.string.location_saved_place_label, it.name, formatRadius(it.radiusMeters))
                }.toTypedArray()
                builder.setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.location_add) { _, _ ->
                        val picked = candidates.filterIndexed { i, _ -> checked[i] }
                            .map { it.copy(id = UUID.randomUUID().toString()) }
                        if (picked.isEmpty()) return@setPositiveButton
                        val config = getConfig()
                        setConfig(config.copy(places = config.places + picked))
                        renderPlaces()
                        // Places from before saving existed join the saved list once picked.
                        picked.forEach { savePlace(it) }
                    }
            }
            if (saved.isNotEmpty()) builder.setNeutralButton(R.string.location_saved_forget) { _, _ -> forgetSavedPlaces(saved) }
            builder.show()
        }
    }

    /** Removes places from the saved list only. Groups keep their own copies. */
    private fun forgetSavedPlaces(saved: List<SavedPlace>) {
        val context = fragment.context ?: return
        val checked = BooleanArray(saved.size)
        val labels = saved.map {
            fragment.getString(R.string.location_saved_place_label, it.name, formatRadius(it.radiusMeters))
        }.toTypedArray()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.location_saved_forget_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.location_saved_forget) { _, _ ->
                val forget = saved.filterIndexed { i, _ -> checked[i] }.map { it.id }.toHashSet()
                fragment.lifecycleScope.launch {
                    dataStore.updateSavedPlaces { list -> list.filterNot { it.id in forget } }
                }
            }
            .show()
    }

    private fun SavedPlace.samePlace(other: SavedPlace) =
        latitude == other.latitude && longitude == other.longitude && radiusMeters == other.radiusMeters

    @SuppressLint("MissingPermission")
    private fun addCurrentLocation() {
        val context = fragment.context ?: return
        val binding = binding ?: return
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager? ?: return
        if (!LocationManagerCompat.isLocationEnabled(manager)) {
            Toast.makeText(context, R.string.location_turned_off, Toast.LENGTH_LONG).show()
            return
        }
        val provider = listOfNotNull(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER
        ).firstOrNull { manager.isProviderEnabled(it) }
        if (provider == null) {
            Toast.makeText(context, R.string.location_turned_off, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, R.string.location_finding, Toast.LENGTH_SHORT).show()
        binding.btnAddCurrentLocation.isEnabled = false
        val cancel = CancellationSignal()
        locationRequest = cancel
        try {
            LocationManagerCompat.getCurrentLocation(
                manager, provider, cancel, ContextCompat.getMainExecutor(context)
            ) { location: Location? ->
                locationRequest = null
                val current = this.binding ?: return@getCurrentLocation
                current.btnAddCurrentLocation.isEnabled = true
                val found = location ?: manager.allProviders
                    .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                    .maxByOrNull { it.time }
                if (found == null) {
                    Toast.makeText(context, R.string.location_not_found, Toast.LENGTH_LONG).show()
                } else {
                    showPlaceDialog(found.latitude to found.longitude)
                }
            }
        } catch (e: SecurityException) {
            binding.btnAddCurrentLocation.isEnabled = true
            updatePermissionCard()
        }
    }

    private fun hasForegroundPermission() =
        fragment.context?.let { LocationMonitor.hasPermission(it) } == true

    private fun hasBackgroundPermission(): Boolean {
        val context = fragment.context ?: return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasAllPermissions() = hasForegroundPermission() && hasBackgroundPermission()

    /** Also call from the fragment's onResume: the user may come back from system settings. */
    fun updatePermissionCard() {
        val binding = binding ?: return
        binding.cardPermission.visibility = if (hasAllPermissions()) View.GONE else View.VISIBLE
    }

    private fun startPermissionFlow(then: (() -> Unit)?) {
        afterPermission = then
        if (hasForegroundPermission()) {
            requestBackgroundPermissionIfNeeded()
        } else {
            foregroundPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    // Android asks for background access separately, after foreground access is granted.
    private fun requestBackgroundPermissionIfNeeded() {
        val context = fragment.context ?: return
        if (hasBackgroundPermission()) {
            onPermissionFlowDone()
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.location_permission_background_title)
            .setMessage(R.string.location_permission_background_message)
            .setPositiveButton(R.string.location_permission_grant) { _, _ ->
                backgroundPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onPermissionFlowDone() }
            .show()
    }

    private fun onPermissionFlowDone() {
        val context = fragment.context ?: return
        // The service may have skipped tracking while it had no permission.
        context.sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_LOCATION).setPackage(context.packageName))
        updatePermissionCard()
        val then = afterPermission
        afterPermission = null
        if (hasForegroundPermission()) then?.invoke()
    }
}
