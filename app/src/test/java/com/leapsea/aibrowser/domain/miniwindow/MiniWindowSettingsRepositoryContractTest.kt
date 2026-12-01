package com.leapsea.aibrowser.domain.miniwindow

import org.junit.Assert.assertEquals
import org.junit.Test

class MiniWindowSettingsRepositoryContractTest {
    @Test
    fun `active listener receives persisted setting and removed listener stops receiving updates`() {
        val repository = FakeMiniWindowSettingsRepository()
        val observed = mutableListOf<MiniWindowSettings>()
        val listener = MiniWindowSettingsRepository.Listener { observed += it }

        repository.addListener(listener)
        repository.save(MiniWindowSettings(keepScreenOnInPictureInPicture = true))
        repository.removeListener(listener)
        repository.save(MiniWindowSettings(keepScreenOnInPictureInPicture = false))

        assertEquals(listOf(MiniWindowSettings(true)), observed)
        assertEquals(MiniWindowSettings(false), repository.load())
    }

    private class FakeMiniWindowSettingsRepository : MiniWindowSettingsRepository {
        private var settings = MiniWindowSettings()
        private val listeners = linkedSetOf<MiniWindowSettingsRepository.Listener>()

        override fun load(): MiniWindowSettings = settings

        override fun save(settings: MiniWindowSettings) {
            this.settings = settings
            listeners.forEach { it.onSettingsChanged(settings) }
        }

        override fun addListener(listener: MiniWindowSettingsRepository.Listener) {
            listeners += listener
        }

        override fun removeListener(listener: MiniWindowSettingsRepository.Listener) {
            listeners -= listener
        }
    }
}
