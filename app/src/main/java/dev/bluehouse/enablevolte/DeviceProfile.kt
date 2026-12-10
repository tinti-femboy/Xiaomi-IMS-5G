package dev.bluehouse.enablevolte

import android.os.Build
import java.util.Locale

/** Which modem a phone has, as far as its build properties say. */
enum class ModemFamily(val label: String) {
    /** Samsung Shannon: the modem in Google Tensor Pixels. */
    SHANNON("Samsung Shannon"),

    /** Qualcomm Snapdragon, for example the Snapdragon 8 Gen 1 in the Xiaomi 12. */
    QUALCOMM("Qualcomm"),
    MEDIATEK("MediaTek"),
    UNKNOWN("Unknown"),
}

enum class DeviceFamily(val label: String) {
    TENSOR_PIXEL("Google Pixel"),
    XIAOMI("Xiaomi"),
    OTHER("Other"),
}

/** The build properties that identify a phone, as a plain value so detection can be tested. */
data class DeviceFacts(
    val manufacturer: String,
    val brand: String,
    val device: String,
    val model: String,
    val hardware: String,
    val socManufacturer: String,
    val socModel: String,
) {
    companion object {
        fun fromBuild() = DeviceFacts(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            model = Build.MODEL.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            socManufacturer = Build.SOC_MANUFACTURER.orEmpty(),
            socModel = Build.SOC_MODEL.orEmpty(),
        )
    }
}

data class DeviceProfile(
    val family: DeviceFamily,
    val modem: ModemFamily,
    /** Lower-case `ro.product.device`, for example `cupid`. */
    val codename: String,
    val displayName: String,
    /** The SoC model when Android reports one (for example SM8450), else the hardware name. */
    val socLabel: String,
    /** A phone this app's non-Pixel 5G work was written for and checked against by name. */
    val namedTarget: Boolean,
) {
    val isTensorPixel: Boolean get() = family == DeviceFamily.TENSOR_PIXEL
    val isXiaomi: Boolean get() = family == DeviceFamily.XIAOMI
    val isQualcomm: Boolean get() = modem == ModemFamily.QUALCOMM

    /**
     * The Samsung OEM radio node, the cfg.db carrier database and the UE capability table that
     * this app can patch exist only on Tensor Pixels. Nothing here is attempted on other phones.
     */
    val hasTensorModemTools: Boolean get() = isTensorPixel

    /**
     * Whether Samsung's OEM radio service may be present. Only a modem known to be someone else's
     * rules it out; an unrecognised phone is treated as before, so a Pixel newer than this app's
     * list keeps working.
     */
    val mayHaveSamsungOemRil: Boolean get() = modem == ModemFamily.SHANNON || modem == ModemFamily.UNKNOWN
}

object DeviceProfiles {
    /** Google Tensor Pixels (6 to 10 families). The root service uses the same list as its patch allow-list. */
    val TENSOR_DEVICES: Set<String> = setOf(
        "oriole", "raven", "bluejay",
        "panther", "cheetah", "lynx", "tangorpro", "felix",
        "shiba", "husky", "akita",
        "tokay", "caiman", "komodo", "comet", "tegu",
        "frankel", "mustang", "blazer", "rango", "stallion",
    )

    private val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")

    /** Codenames this app was pointed at, with the name people know the phone by. */
    private val NAMED_TARGETS = mapOf(
        "cupid" to "Xiaomi 12",
    )

    fun detect(facts: DeviceFacts): DeviceProfile {
        val codename = facts.device.trim().lowercase(Locale.US)
        val manufacturer = facts.manufacturer.trim().lowercase(Locale.US)
        val brand = facts.brand.trim().lowercase(Locale.US)
        val family = when {
            codename in TENSOR_DEVICES -> DeviceFamily.TENSOR_PIXEL
            manufacturer in XIAOMI_BRANDS || brand in XIAOMI_BRANDS -> DeviceFamily.XIAOMI
            else -> DeviceFamily.OTHER
        }
        val soc = "${facts.socManufacturer} ${facts.hardware}".lowercase(Locale.US)
        val modem = when {
            family == DeviceFamily.TENSOR_PIXEL -> ModemFamily.SHANNON
            "qti" in soc || "qualcomm" in soc || facts.hardware.equals("qcom", ignoreCase = true) -> ModemFamily.QUALCOMM
            "mediatek" in soc || facts.hardware.lowercase(Locale.US).startsWith("mt") -> ModemFamily.MEDIATEK
            else -> ModemFamily.UNKNOWN
        }
        val marketingName = NAMED_TARGETS[codename]
        val name = marketingName
            ?: "${facts.manufacturer} ${facts.model}".trim().ifBlank { codename.ifBlank { "this phone" } }
        return DeviceProfile(
            family = family,
            modem = modem,
            codename = codename,
            displayName = if (codename.isBlank()) name else "$name ($codename)",
            socLabel = facts.socModel.ifBlank { facts.hardware },
            namedTarget = marketingName != null,
        )
    }

    /** The phone this app is running on. */
    val current: DeviceProfile by lazy { detect(DeviceFacts.fromBuild()) }
}
