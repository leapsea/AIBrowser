package com.leapsea.aibrowser.l10n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class StringResourceCompletenessTest {
    @Test
    fun `english strings cover exactly the default string keys`() {
        val values = resourceFile("values")
        val valuesEn = resourceFile("values-en")

        val defaultKeys = stringKeys(values)
        val englishKeys = stringKeys(valuesEn)

        assertTrue("Default strings must not contain duplicate names", defaultKeys.size == stringCount(values))
        assertTrue("English strings must not contain duplicate names", englishKeys.size == stringCount(valuesEn))
        assertEquals("values-en must cover exactly the default string keys", defaultKeys, englishKeys)

        val defaultValues = stringValues(values)
        val englishValues = stringValues(valuesEn)
        defaultKeys.forEach { key ->
            assertEquals(
                "values-en format placeholders differ for $key",
                formatPlaceholders(defaultValues.getValue(key)),
                formatPlaceholders(englishValues.getValue(key)),
            )
        }
    }

    @Test
    fun `english resource text contains no accidental Chinese fallback copy`() {
        stringValues(resourceFile("values-en"))
            .filterKeys { it !in NATIVE_LANGUAGE_LABEL_KEYS }
            .forEach { (key, value) ->
                assertTrue(
                    "values-en contains Chinese fallback copy in $key",
                    !Regex("[\\p{IsHan}]").containsMatchIn(value),
                )
            }
    }

    private fun resourceFile(directory: String): File {
        val fromModule = File("src/main/res/$directory/strings.xml")
        val fromRepository = File("app/src/main/res/$directory/strings.xml")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find strings.xml for $directory from ${File(".").absolutePath}")
        }
    }

    private fun stringKeys(file: File): Set<String> = stringElements(file).mapTo(linkedSetOf()) {
        it.getAttribute("name")
    }

    private fun stringCount(file: File): Int = stringElements(file).size

    private fun stringValues(file: File): Map<String, String> = stringElements(file).associate {
        it.getAttribute("name") to it.textContent
    }

    private fun formatPlaceholders(value: String): List<String> = FORMAT_PLACEHOLDER.findAll(value)
        .map { it.value }
        .toList()

    private fun stringElements(file: File): List<Element> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("string")
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private companion object {
        val FORMAT_PLACEHOLDER = Regex("%(?:\\d+\\$)?[a-zA-Z]")
        val NATIVE_LANGUAGE_LABEL_KEYS = setOf("language_settings_simplified_chinese")
    }
}
