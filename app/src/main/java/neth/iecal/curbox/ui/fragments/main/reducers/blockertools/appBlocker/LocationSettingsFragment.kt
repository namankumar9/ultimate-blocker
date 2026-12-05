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
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.fragment.app.activityViewModels
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.AppBlocker
import neth.iecal.curbox.data.models.LocationBlockMode
import neth.iecal.curbox.data.models.SavedPlace
import neth.iecal.curbox.databinding.DialogSavedPlaceBinding
import neth.iecal.curbox.databinding.FragmentLocationSettingsBinding
import neth.iecal.curbox.databinding.ItemSavedPlaceBinding
import neth.iecal.curbox.utils.LocationMonitor
import neth.iecal.curbox.utils.parseCoordinates
import java.util.Locale
import java.util.UUID

/** Edits [AppBlockerSettingViewModel.currentLocationConfig]. Saving the group stores it. */
class LocationSettingsFragment : BottomSheetDialogFragment() {

    companion object {
        const val FRAGMENT_ID = "location_settings"
        const val RESULT_KEY = "result_location_config"
    }

    private var _binding: FragmentLocationSettingsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: AppBlockerSettingViewModel by activityViewModels()

    private var locationRequest: android.os.CancellationSignal? = null

    /** What to do once the permission flow ends with foreground access granted. */
    private var afterPermission: (() -> Unit)? = null

    private val foregroundPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) {
            requestBackgroundPermissionIfNeeded()
        } else {
            afterPermission = null
            Toast.makeText(requireContext(), R.string.location_permission_denied, Toast.LENGTH_SHORT).show()
        }
        updatePermissionCard()
    }

    private val backgroundPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        onPermissionFlowDone()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLocationSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val config = viewModel.currentLocationConfig

        binding.switchLocationEnabled.isChecked = config.isEnabled
        binding.locationOptions.visibility = if (config.isEnabled) View.VISIBLE else View.GONE
        binding.locationModeToggle.check(
            if (config.mode == LocationBlockMode.Inside) R.id.btn_mode_inside else R.id.btn_mode_outside
        )

        binding.switchLocationEnabled.setOnCheckedChangeListener { _, isChecked ->
            viewModel.currentLocationConfig = viewModel.currentLocationConfig.copy(isEnabled = isChecked)
            binding.locationOptions.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (isChecked && !hasAllPermissions()) startPermissionFlow(null)
        }
        binding.locationModeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btn_mode_outside) LocationBlockMode.Outside else LocationBlockMode.Inside
            viewModel.currentLocationConfig = viewModel.currentLocationConfig.copy(mode = mode)
        }
        binding.btnGrantPermission.setOnClickListener { startPermissionFlow(null) }
        binding.btnAddCurrentLocation.setOnClickListener {
            if (hasForegroundPermission()) addCurrentLocation()
            else startPermissionFlow(::addCurrentLocation)
        }
        binding.btnAddByCoordinates.setOnClickListener { showPlaceDialog(null) }

        renderPlaces()
        updatePermissionCard()
    }

    override fun onResume() {
        super.onResume()
        // The user may come back from system settings with a new permission.
        if (_binding != null) updatePermissionCard()
    }

    private fun renderPlaces() {
        val places = viewModel.currentLocationConfig.places
        binding.placesContainer.removeAllViews()
        binding.tvNoPlaces.visibility = if (places.isEmpty()) View.VISIBLE else View.GONE
        places.forEach { place ->
            val row = ItemSavedPlaceBinding.inflate(layoutInflater, binding.placesContainer, false)
            row.tvPlaceName.text = place.name
            row.tvPlaceDetails.text = getString(
                R.string.location_place_details,
                formatCoordinate(place.latitude),
                formatCoordinate(place.longitude),
                place.radiusMeters
            )
            row.btnDeletePlace.setOnClickListener {
                val config = viewModel.currentLocationConfig
                viewModel.currentLocationConfig = config.copy(places = config.places.filter { it.id != place.id })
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
        val dialogBinding = DialogSavedPlaceBinding.inflate(layoutInflater)
        dialogBinding.layoutCoordinates.visibility = if (known == null) View.VISIBLE else View.GONE
        fun showRadius() {
            dialogBinding.tvRadius.text = getString(R.string.location_radius, dialogBinding.sliderRadius.value.toInt())
        }
        showRadius()
        dialogBinding.sliderRadius.addOnChangeListener { _, _, _ -> showRadius() }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.location_add_place_title)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.location_add, null)
            .show()
        // Set here so a bad coordinate keeps the dialog open.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val coordinates = known ?: parseCoordinates(dialogBinding.etCoordinates.text.toString())
            if (coordinates == null) {
                dialogBinding.layoutCoordinates.error = getString(R.string.location_coordinates_invalid)
                return@setOnClickListener
            }
            val name = dialogBinding.etPlaceName.text.toString().trim()
                .ifEmpty { getString(R.string.location_place_default_name) }
            val place = SavedPlace(
                id = UUID.randomUUID().toString(),
                name = name,
                latitude = coordinates.first,
                longitude = coordinates.second,
                radiusMeters = dialogBinding.sliderRadius.value.toInt()
            )
            val config = viewModel.currentLocationConfig
            viewModel.currentLocationConfig = config.copy(places = config.places + place)
            if (_binding != null) renderPlaces()
            dialog.dismiss()
        }
    }

    @SuppressLint("MissingPermission")
    private fun addCurrentLocation() {
        val context = context ?: return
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
        val cancel = android.os.CancellationSignal()
        locationRequest = cancel
        try {
            LocationManagerCompat.getCurrentLocation(
                manager, provider, cancel, ContextCompat.getMainExecutor(context)
            ) { location: Location? ->
                locationRequest = null
                _binding?.btnAddCurrentLocation?.isEnabled = true
                if (_binding == null) return@getCurrentLocation
                val found = location ?: manager.allProviders
                    .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                    .maxByOrNull { it.time }
                if (found == null) {
                    Toast.makeText(requireContext(), R.string.location_not_found, Toast.LENGTH_LONG).show()
                } else {
                    showPlaceDialog(found.latitude to found.longitude)
                }
            }
        } catch (e: SecurityException) {
            binding.btnAddCurrentLocation.isEnabled = true
            updatePermissionCard()
        }
    }

    private fun hasForegroundPermission() = LocationMonitor.hasPermission(requireContext())

    private fun hasBackgroundPermission() =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasAllPermissions() = hasForegroundPermission() && hasBackgroundPermission()

    private fun updatePermissionCard() {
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
        if (hasBackgroundPermission()) {
            onPermissionFlowDone()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.location_permission_background_title)
            .setMessage(R.string.location_permission_background_message)
            .setPositiveButton(R.string.location_permission_grant) { _, _ ->
                backgroundPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onPermissionFlowDone() }
            .show()
    }

    private fun onPermissionFlowDone() {
        val context = context ?: return
        // The service may have skipped tracking while it had no permission.
        context.sendBroadcast(Intent(AppBlocker.INTENT_ACTION_REFRESH_LOCATION).setPackage(context.packageName))
        if (_binding != null) updatePermissionCard()
        val then = afterPermission
        afterPermission = null
        if (hasForegroundPermission()) then?.invoke()
    }

    override fun onDismiss(dialog: DialogInterface) {
        parentFragmentManager.setFragmentResult(RESULT_KEY, Bundle())
        super.onDismiss(dialog)
    }

    override fun onDestroyView() {
        locationRequest?.cancel()
        locationRequest = null
        super.onDestroyView()
        _binding = null
    }
}
