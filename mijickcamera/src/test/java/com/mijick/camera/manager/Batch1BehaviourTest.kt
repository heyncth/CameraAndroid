package com.mijick.camera.manager

import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Batch1BehaviourTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `configure applies initial attributes only once per manager`() {
        val manager = CameraManager()
        manager.configure(
            CameraManagerAttributes(
                outputType = CameraOutputType.VIDEO,
                flashMode = CameraFlashMode.ON,
            ),
        )
        manager.setFlashMode(CameraFlashMode.AUTO)
        // A recreated Activity passes a fresh config; live state must survive.
        manager.configure(
            CameraManagerAttributes(
                outputType = CameraOutputType.PHOTO,
                flashMode = CameraFlashMode.OFF,
            ),
        )
        val state = manager.attributes.value
        assertEquals(CameraOutputType.VIDEO, state.outputType)
        assertEquals(CameraFlashMode.AUTO, state.flashMode)
        manager.cancel()
    }
}
