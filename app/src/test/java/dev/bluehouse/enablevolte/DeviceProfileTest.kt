package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfileTest {
    private fun facts(
        manufacturer: String = "",
        brand: String = "",
        device: String = "",
        model: String = "",
        hardware: String = "",
        socManufacturer: String = "",
        socModel: String = "",
    ) = DeviceFacts(manufacturer, brand, device, model, hardware, socManufacturer, socModel)

    @Test
    fun theXiaomi12IsRecognisedAsAQualcommXiaomi() {
        val profile = DeviceProfiles.detect(
            facts(
                manufacturer = "Xiaomi", brand = "Xiaomi", device = "cupid", model = "2201123G",
                hardware = "qcom", socManufacturer = "QTI", socModel = "SM8450",
            ),
        )
        assertEquals(DeviceFamily.XIAOMI, profile.family)
        assertEquals(ModemFamily.QUALCOMM, profile.modem)
        assertEquals("cupid", profile.codename)
        assertEquals("Xiaomi 12 (cupid)", profile.displayName)
        assertEquals("SM8450", profile.socLabel)
        assertTrue(profile.namedTarget)
        assertTrue(profile.isXiaomi)
        assertTrue(profile.isQualcomm)
        assertFalse(profile.isTensorPixel)
        assertFalse(profile.hasTensorModemTools)
    }

    @Test
    fun otherXiaomiBrandsAreXiaomiButNotNamedTargets() {
        val poco = DeviceProfiles.detect(
            facts(
                manufacturer = "Xiaomi",
                brand = "POCO",
                device = "marble",
                model = "23049PCD8G",
                hardware = "qcom",
                socManufacturer = "QTI",
            ),
        )
        assertEquals(DeviceFamily.XIAOMI, poco.family)
        assertFalse(poco.namedTarget)
        assertEquals("Xiaomi 23049PCD8G (marble)", poco.displayName)

        val redmiByBrandOnly = DeviceProfiles.detect(facts(manufacturer = "ODM", brand = "Redmi", device = "x"))
        assertEquals(DeviceFamily.XIAOMI, redmiByBrandOnly.family)
    }

    @Test
    fun aMediaTekXiaomiIsNotTreatedAsQualcomm() {
        val profile = DeviceProfiles.detect(
            facts(manufacturer = "Xiaomi", brand = "Xiaomi", device = "plato", hardware = "mt6895", socManufacturer = "Mediatek"),
        )
        assertEquals(DeviceFamily.XIAOMI, profile.family)
        assertEquals(ModemFamily.MEDIATEK, profile.modem)
        assertFalse(profile.isQualcomm)
    }

    @Test
    fun tensorPixelsKeepTheirModemToolsWhateverTheManufacturerSays() {
        val pixel = DeviceProfiles.detect(facts(manufacturer = "Google", brand = "google", device = "mustang", hardware = "mustang"))
        assertEquals(DeviceFamily.TENSOR_PIXEL, pixel.family)
        assertEquals(ModemFamily.SHANNON, pixel.modem)
        assertTrue(pixel.hasTensorModemTools)

        // Detection has always been by codename, so a custom ROM with a different manufacturer string still counts.
        val customRom = DeviceProfiles.detect(facts(manufacturer = "unknown", device = "cheetah"))
        assertTrue(customRom.isTensorPixel)
    }

    @Test
    fun otherPhonesGetNoSpecialTreatment() {
        val samsung = DeviceProfiles.detect(facts(manufacturer = "samsung", brand = "samsung", device = "dm1q", hardware = "qcom"))
        assertEquals(DeviceFamily.OTHER, samsung.family)
        assertEquals(ModemFamily.QUALCOMM, samsung.modem)
        assertFalse(samsung.hasTensorModemTools)
        assertFalse(samsung.namedTarget)
    }

    @Test
    fun onlyAModemKnownToBeAnotherVendorsRulesOutSamsungsOemRadioService() {
        val xiaomi = DeviceProfiles.detect(facts(manufacturer = "Xiaomi", device = "cupid", hardware = "qcom", socManufacturer = "QTI"))
        assertFalse(xiaomi.mayHaveSamsungOemRil)
        val mediatek = DeviceProfiles.detect(facts(manufacturer = "Xiaomi", device = "plato", hardware = "mt6895"))
        assertFalse(mediatek.mayHaveSamsungOemRil)
        val pixel = DeviceProfiles.detect(facts(manufacturer = "Google", device = "mustang"))
        assertTrue(pixel.mayHaveSamsungOemRil)
        // A Pixel newer than the app's codename list is not recognised, but must keep working as before.
        val newerPixel = DeviceProfiles.detect(
            facts(manufacturer = "Google", brand = "google", device = "unlisted", socManufacturer = "Google"),
        )
        assertFalse(newerPixel.isTensorPixel)
        assertTrue(newerPixel.mayHaveSamsungOemRil)
    }

    @Test
    fun codenamesAreNormalised() {
        val profile = DeviceProfiles.detect(facts(manufacturer = " XIAOMI ", device = "  CUPID "))
        assertEquals("cupid", profile.codename)
        assertEquals(DeviceFamily.XIAOMI, profile.family)
        assertTrue(profile.namedTarget)
    }

    @Test
    fun emptyFactsDoNotCrashOrClaimAnything() {
        val profile = DeviceProfiles.detect(facts())
        assertEquals(DeviceFamily.OTHER, profile.family)
        assertEquals(ModemFamily.UNKNOWN, profile.modem)
        assertEquals("this phone", profile.displayName)
        assertFalse(profile.namedTarget)
    }

    @Test
    fun everyTensorCodenameIsKnownToTheShizukuNote() {
        DeviceProfiles.TENSOR_DEVICES.forEach {
            assertFalse(it, FiveGFixPlanner.shizukuNote(it, "41302") == ShizukuFiveGNote.UNKNOWN_DEVICE)
        }
    }
}
