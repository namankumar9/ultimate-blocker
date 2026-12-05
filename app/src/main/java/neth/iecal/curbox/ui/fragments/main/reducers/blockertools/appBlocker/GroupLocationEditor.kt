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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.data.models.AppGroupLocationConfig
import neth.iecal.curbox.data.models.SavedPlace
import neth.iecal.curbox.databinding.DialogSavedPlaceBinding
import neth.iecal.curbox.databinding.ItemSavedPlaceBinding
import neth.iecal.curbox.databinding.SectionGroupLocationBinding
import neth.iecal.curbox.utils.LocationMonitor
import neth.iecal.curbox.utils.parseCoordinates
import java.util.Locale
import java.util.UUID

/**
 * Runs the "Only active at these places" section of the app group screen. The config lives in
 * the view model through [getConfig] and [setConfig]; saving the group stores it.
 *
 * Create it as a field of [fragment] so its permission launchers register before the fragment starts.
 */
class GroupLocationEditor(
    private val fragment: Fragment,
    private val getConfig: () -> AppGroupLocationConfig,
    private val setConfig: (AppGroupLocationConfig) -> Unit,
) {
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
        binding.btnGrantPermission.setOnClickListener { startPermissionFlow(null) }
        binding.btnAddCurrentLocation.setOnClickListener {
            if (hasForegroundPermission()) addCurrentLocation()
            else startPermissionFlow(::addCurrentLocation)
        }
        binding.btnAddByCoordinates.setOnClickListener { showPlaceDialog(null) }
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
        renderPlaces()
        updatePermissionCard()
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
                place.radiusMeters
            )
            row.btnDeletePlace.setOnClickListener {
                val config = getConfig()
                setConfig(config.copy(places = config.places.filter { it.id != place.id }))
                renderPlaces()
            }
            binding.placesContainer.addView(row.root)
        }
    }

    private fun formatCoordinate(value: Double) = String.format(Locale.US, "%.5f", value)

    /**
     * Asks for the place's name and size. [known] holds coordinates found from the phone;
     * without them the user types the coordinates in.
     */
    private fun showPlaceDialog(known: Pair<Double, Double>?) {
        val context = fragment.context ?: return
        val dialogBinding = DialogSavedPlaceBinding.inflate(fragment.layoutInflater)
        dialogBinding.layoutCoordinates.visibility = if (known == null) View.VISIBLE else View.GONE
        fun showRadius() {
            dialogBinding.tvRadius.text =
                fragment.getString(R.string.location_radius, dialogBinding.sliderRadius.value.toInt())
        }
        showRadius()
        dialogBinding.sliderRadius.addOnChangeListener { _, _, _ -> showRadius() }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.location_add_place_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.location_add, null)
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
                id = UUID.randomUUID().toString(),
                name = name,
                latitude = coordinates.first,
                longitude = coordinates.second,
                radiusMeters = dialogBinding.sliderRadius.value.toInt()
            )
            val config = getConfig()
            setConfig(config.copy(places = config.places + place))
            renderPlaces()
            dialog.dismiss()
        }
    }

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
